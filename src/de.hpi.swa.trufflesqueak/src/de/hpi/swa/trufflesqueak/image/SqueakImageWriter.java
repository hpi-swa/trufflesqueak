/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.image;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.concurrent.Future;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

/**
 * Writes a Spur image in two phases: tracing reserves an oop for each object that is reachable from
 * the special objects, then the objects are written in the order of their oops. Almost all of the
 * time of both phases is spent on looking up the oops of referenced objects (see {@link OopMap}).
 * These lookups are independent of each other when writing, so ranges of objects are written
 * into buffers by worker writers in parallel; the main writer owns the file.
 */
public final class SqueakImageWriter {
    private static final int BUFFER_SIZE = 1 << 20;
    /** Larger byte arrays are written directly instead of being copied into the buffer. */
    private static final int DIRECT_WRITE_THRESHOLD = 1 << 16;
    /** Minimum number of bytes that a worker writes at a time. */
    private static final int WORKER_RANGE_SIZE = 1 << 20;
    /** Larger objects are not copied into the buffer of a worker, but written by the main writer. */
    private static final int LARGE_OBJECT_SIZE = 1 << 20;
    /*
     * Large arrays of references are split into chunks. A single large array is always part of the
     * old generation, so each reference store needs the expensive part of the GC's write barrier
     * (G1: a memory barrier on AArch64, which also has to wait for the preceding stores that missed
     * the cache). Chunks are small enough to be allocated in the young generation.
     */
    private static final int CHUNK_SHIFT = 14;
    private static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;

    private final SqueakImageContext image;
    /** The main writer, or {@code null} if this is the main writer. */
    private final SqueakImageWriter main;
    private final SeekableByteChannel channel;
    private byte[] buffer;
    private int bufferPosition;
    /** Number of bytes that were handed to the channel. */
    private long flushedBytes;

    private final OopMap oopMap;
    private final NativeObject freeList;
    /** All reserved objects in the order in which they were reserved and will be written. */
    private AbstractSqueakObjectWithHash[][] tracedObjects;
    /** Where each traced object starts, in words from the base address. */
    private int[] tracedStarts;
    private int numTracedObjects;
    /*
     * Indices of the reserved objects that still have to be traced. A stack: the object that was
     * reserved last is traced next, while it is still in the CPU caches from reserving it (a queue
     * traces it when the whole frontier before it is done, which takes a third more time). The
     * resulting order in the image also keeps objects close to the objects that they refer to,
     * which makes loading the image faster.
     */
    private int[] pendingObjects = new int[1 << 12];
    private int numPendingObjects;
    /** freeList and hiddenRoots come first and are written individually. */
    private static final int NUM_HIDDEN_OBJECTS = 2;
    private final ArrayList<AbstractSqueakObjectWithHash> additionalBoxedObjects;

    private long nextChunk;
    private long nextChunkAfterTracing;

    private long nilOop;
    private long falseOop;
    private long trueOop;
    private long specialObjectOop;
    private long freeListOop;
    private long hiddenRootsOop;

    private SqueakImageWriter(final SqueakImageContext image) throws IOException {
        this.image = image;
        main = null;
        buffer = new byte[BUFFER_SIZE];
        /* Some headroom, so that the tables do not have to grow if a few objects were added. */
        final int expectedObjects = ObjectGraphUtils.getLastSeenObjects() + (ObjectGraphUtils.getLastSeenObjects() >> 4) + 1024;
        oopMap = new OopMap(image.flags.getOldBaseAddress(), expectedObjects);
        tracedObjects = new AbstractSqueakObjectWithHash[(expectedObjects >>> CHUNK_SHIFT) + 1][];
        tracedStarts = new int[expectedObjects];
        additionalBoxedObjects = new ArrayList<>();
        freeList = NativeObject.newNativeLongs(image.nilClass /* ignored */, SqueakImageConstants.NUM_FREE_LISTS);
        final TruffleFile truffleFile = image.env.getPublicTruffleFile(image.getImagePath());
        channel = truffleFile.newByteChannel(EnumSet.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING));
    }

    /** Creates a worker that writes ranges of traced objects into its buffer. */
    private SqueakImageWriter(final SqueakImageWriter main) {
        assert main.main == null;
        this.main = main;
        image = main.image;
        channel = null;
        buffer = new byte[WORKER_RANGE_SIZE + LARGE_OBJECT_SIZE];
        oopMap = main.oopMap;
        freeList = null;
        additionalBoxedObjects = null;
        nilOop = main.nilOop;
        falseOop = main.falseOop;
        trueOop = main.trueOop;
    }

    /*
     * Image writing is a rare operation and should therefore be excluded from Truffle compilation.
     */
    /** Answers whether the image has been written successfully. */
    @TruffleBoundary
    public static boolean write(final SqueakImageContext image, final ContextObject thisContext) {
        try {
            new SqueakImageWriter(image).run(thisContext);
            return true;
        } catch (final IOException | UncheckedIOException | SecurityException e) {
            LogUtils.IMAGE.log(Level.WARNING, "Failed to write image", e);
            return false;
        }
    }

    public SqueakImageContext getImage() {
        return image;
    }

    private void run(final ContextObject thisContext) throws IOException {
        final long start = System.nanoTime();
        final long traced;
        nextChunk = image.flags.getOldBaseAddress();
        final PointersObject activeProcess = image.getActiveProcessSlow();
        try (channel) {
            try {
                /* Mark thisContext as suspended during tracing and writing. */
                AbstractPointersObjectWriteNode.executeUncached(activeProcess, PROCESS.SUSPENDED_CONTEXT, thisContext);
                traceObjects();
                traced = System.nanoTime();
                writeImageHeader();
                writeBody();
            } finally {
                /* Unmark thisContext as suspended. */
                AbstractPointersObjectWriteNode.executeUncached(activeProcess, PROCESS.SUSPENDED_CONTEXT, NilObject.SINGLETON);
            }
            flush();
            finalizeImageHeader();
        }
        ObjectGraphUtils.setLastSeenObjects(numTracedObjects);
        if (LogUtils.IMAGE.isLoggable(Level.FINE)) {
            final long end = System.nanoTime();
            final double fileSize = Math.ceil((double) position() / 1024 / 1024 * 100) / 100;
            LogUtils.IMAGE.fine("Image saved in " + (end - start) / 1_000_000 + "ms (" + fileSize + "MiB, " + (numTracedObjects + 3 + additionalBoxedObjects.size()) + " objects; trace: " +
                            (traced - start) / 1_000_000 + "ms, write: " + (end - traced) / 1_000_000 + "ms).");
        }
    }

    private long position() {
        return flushedBytes + bufferPosition;
    }

    private void writeImageHeader() {
        assert position() == 0 && image.imageFormat != 0;
        /* Write basic header. */
        writeInt(image.imageFormat);
        writeInt(SqueakImageConstants.IMAGE_HEADER_SIZE); // hdr size
        assert position() == SqueakImageConstants.IMAGE_HEADER_MEMORY_SIZE_POSITION;
        writeLong(0); // memory size (yet unknown, see finalizeFileHeader)
        writeLong(image.flags.getOldBaseAddress()); // oldBaseAddress
        writeLong(specialObjectOop);
        writeLong(0xffee); // last hash
        writeLong(image.flags.getScreenSize());
        writeLong(image.flags.getHeaderFlags());
        writeInt(0); // extra VM memory
        /* Continue with Spur header. */
        writeInt(0); // (num stack pages << 16) | cog code size
        writeInt(0); // eden bytes
        writeInt(0); // max ext semaphore size << 16
        assert position() == SqueakImageConstants.IMAGE_HEADER_FIRST_FRAGMENT_SIZE_POSITION;
        writeLong(0); // first segment size (yet unknown, see finalizeFileHeader)
        writeLong(0); // free old space in image
        writePadding((int) (SqueakImageConstants.IMAGE_HEADER_SIZE - position())); /* Skip to body. */
    }

    private void traceObjects() {
        /* The first objects need to in this order: */
        assert nextChunk == image.flags.getOldBaseAddress();
        nilOop = nextChunk;
        falseOop = nextChunk += 2 * SqueakImageConstants.WORD_SIZE;
        trueOop = nextChunk += 2 * SqueakImageConstants.WORD_SIZE;
        nextChunk += 2 * SqueakImageConstants.WORD_SIZE;
        freeListOop = reserve(freeList);
        assert image.validClassTableRootPages();
        hiddenRootsOop = reserve(image.getHiddenRoots());

        assert numTracedObjects == NUM_HIDDEN_OBJECTS;
        specialObjectOop = reserve(image.specialObjectsArray);

        /* Tracing an object may reserve further objects. */
        while (numPendingObjects > 0) {
            tracedObject(pendingObjects[--numPendingObjects]).trace(this);
        }
        nextChunkAfterTracing = nextChunk;
    }

    public void traceIfNecessary(final AbstractSqueakObjectWithHash object) {
        if (object != null) {
            reserveIfAbsent(object);
        }
    }

    public void traceIfNecessary(final Object object) {
        if (object instanceof final AbstractSqueakObjectWithHash o) {
            reserveIfAbsent(o);
        }
    }

    public void traceAllIfNecessary(final Object[] objects) {
        for (final Object object : objects) {
            traceIfNecessary(object);
        }
    }

    private void writeBody() {
        assert position() == SqueakImageConstants.IMAGE_HEADER_SIZE;
        NilObject.SINGLETON.write(this);
        assert currentOop() == falseOop;
        BooleanObject.write(this, false);
        assert currentOop() == trueOop;
        BooleanObject.write(this, true);
        assert currentOop() == freeListOop;
        freeList.writeAsFreeList(this);
        /* `- SqueakImageConstants.WORD_SIZE` for overflow header. */
        assert currentOop() == hiddenRootsOop - SqueakImageConstants.WORD_SIZE;
        image.getHiddenRoots().writeAsHiddenRoots(this);
        assert currentOop() == specialObjectOop : "First objects not written correctly";
        writeTracedObjects();
        assert currentOop() == nextChunkAfterTracing;
        /* Write additional large integers and boxed floats. */
        for (final AbstractSqueakObjectWithHash value : additionalBoxedObjects) {
            assert value.assertNotForwarded();
            value.write(this);
        }
        assert currentOop() == nextChunk;

        /* Write last bridge. */
        writePadding(SqueakImageConstants.IMAGE_BRIDGE_SIZE);
    }

    /** Answers where the traced object starts, in bytes from the base address. */
    private long startOf(final int index) {
        assert 0 <= index && index <= numTracedObjects;
        return index == numTracedObjects ? nextChunkAfterTracing - image.flags.getOldBaseAddress() : Integer.toUnsignedLong(tracedStarts[index]) * SqueakImageConstants.WORD_SIZE;
    }

    private void writeTracedObjects() {
        final int numWorkers = ObjectGraphUtils.getNumWorkers();
        /*
         * Two sets of workers: while this writer writes the buffers of one set to the file, the
         * other set already fills its buffers with the next objects.
         */
        final SqueakImageWriter[][] workerSets = new SqueakImageWriter[2][numWorkers];
        final int[] rangeLimits = new int[numWorkers];
        SqueakImageWriter[] runningWorkers = null;
        int numRunningWorkers = 0;
        Future<?>[] running = null;
        int nextSet = 0;
        try {
            int index = NUM_HIDDEN_OBJECTS;
            while (index < numTracedObjects) {
                if (startOf(index + 1) - startOf(index) >= LARGE_OBJECT_SIZE) {
                    if (running != null) {
                        final Future<?>[] futures = running;
                        running = null;
                        writeBuffers(futures, runningWorkers, numRunningWorkers);
                    }
                    writeObjectAndCheckSize(this, index, startOf(index + 1) - startOf(index));
                    index++;
                    continue;
                }
                /* Split the next objects up to a large one into ranges, one per worker. */
                final int firstIndex = index;
                int numRanges = 0;
                while (numRanges < numWorkers && index < numTracedObjects && startOf(index + 1) - startOf(index) < LARGE_OBJECT_SIZE) {
                    final long rangeStart = startOf(index);
                    do {
                        index++;
                    } while (index < numTracedObjects && startOf(index) - rangeStart < WORKER_RANGE_SIZE && startOf(index + 1) - startOf(index) < LARGE_OBJECT_SIZE);
                    rangeLimits[numRanges++] = index;
                }
                final SqueakImageWriter[] workers = workerSets[nextSet];
                nextSet = 1 - nextSet;
                final Runnable[] tasks = new Runnable[numRanges];
                for (int i = 0; i < numRanges; i++) {
                    if (workers[i] == null) {
                        workers[i] = new SqueakImageWriter(this);
                    }
                    final SqueakImageWriter worker = workers[i];
                    final int from = i == 0 ? firstIndex : rangeLimits[i - 1];
                    final int to = rangeLimits[i];
                    tasks[i] = () -> worker.writeRange(from, to);
                }
                final Future<?>[] previous = running;
                final SqueakImageWriter[] previousWorkers = runningWorkers;
                final int numPreviousWorkers = numRunningWorkers;
                running = ObjectGraphUtils.submitToWorkers(tasks);
                runningWorkers = workers;
                numRunningWorkers = numRanges;
                if (previous != null) {
                    writeBuffers(previous, previousWorkers, numPreviousWorkers);
                }
            }
            if (running != null) {
                final Future<?>[] futures = running;
                running = null;
                writeBuffers(futures, runningWorkers, numRunningWorkers);
            }
        } finally {
            if (running != null) {
                /* Failed: do not leave workers behind that still read objects. */
                try {
                    ObjectGraphUtils.awaitWorkers(running);
                } catch (final RuntimeException e) {
                    LogUtils.IMAGE.log(Level.FINE, "Worker failed after another failure", e);
                }
            }
        }
    }

    /** Writes the buffers of the workers to the file when they are done, in the order of their ranges. */
    private void writeBuffers(final Future<?>[] futures, final SqueakImageWriter[] workers, final int numWorkers) {
        ObjectGraphUtils.awaitWorkers(futures);
        flush();
        for (int i = 0; i < numWorkers; i++) {
            writeToChannel(workers[i].buffer, workers[i].bufferPosition);
        }
    }

    /** For workers: writes the given traced objects into the buffer. */
    private void writeRange(final int from, final int to) {
        bufferPosition = 0;
        for (int i = from; i < to; i++) {
            main.writeObjectAndCheckSize(this, i, main.startOf(i + 1) - main.startOf(i));
        }
    }

    private void writeObjectAndCheckSize(final SqueakImageWriter writer, final int index, final long expectedSize) {
        final AbstractSqueakObjectWithHash object = tracedObject(index);
        assert object.assertNotForwarded();
        final long before = writer.position();
        object.write(writer);
        if (writer.position() - before != expectedSize) {
            /* The object has changed since it was traced, or its write method is inconsistent with its size. */
            throw new UncheckedIOException(new IOException("Object was reserved with " + expectedSize + " bytes, but written with " + (writer.position() - before) + " bytes: " + object));
        }
    }

    /*
     * Memory size and first fragment size (the same value in TruffleSqueak's case) are unknown when
     * the image header is written. This updates both values in the header accordingly.
     */
    private void finalizeImageHeader() throws IOException {
        assert bufferPosition == 0 : "Buffer must have been flushed";
        final byte[] sizeBytes = new byte[Long.BYTES];
        VarHandleUtils.putLong(sizeBytes, 0, flushedBytes - SqueakImageConstants.IMAGE_HEADER_SIZE);
        for (final int headerPosition : new int[]{SqueakImageConstants.IMAGE_HEADER_MEMORY_SIZE_POSITION, SqueakImageConstants.IMAGE_HEADER_FIRST_FRAGMENT_SIZE_POSITION}) {
            channel.position(headerPosition);
            final ByteBuffer source = ByteBuffer.wrap(sizeBytes);
            while (source.hasRemaining()) {
                channel.write(source);
            }
        }
    }

    private long currentOop() {
        return image.flags.getOldBaseAddress() + position() - SqueakImageConstants.IMAGE_HEADER_SIZE;
    }

    public long toWord(final Object object) {
        assert object != null;
        if (object == NilObject.SINGLETON) {
            return nilOop;
        } else if (object instanceof final AbstractSqueakObjectWithHash aso) {
            final long oop = oopMap.get(aso);
            if (oop != OopMap.ABSENT) {
                return oop;
            } else {
                if (LogUtils.IMAGE.isLoggable(Level.WARNING)) {
                    LogUtils.IMAGE.warning("Unreserved object detected: " + aso + ". Replacing with nil.");
                }
                return nilOop;
            }
        } else if (object instanceof final Long l) {
            return toTaggedSmallInteger(l);
        } else if (object instanceof final Boolean b) {
            return b ? trueOop : falseOop;
        } else if (object instanceof final Character c) {
            return toTaggedCharacter(c);
        } else if (object instanceof final CharacterObject o) {
            return toTaggedCharacter(o.getValue());
        } else if (object instanceof final Double d) {
            return toTaggedSmallFloat(d);
        } else {
            /* Nil out any foreign objects. */
            assert !(object instanceof AbstractSqueakObject);
            return nilOop;
        }
    }

    private AbstractSqueakObjectWithHash tracedObject(final int index) {
        return tracedObjects[index >>> CHUNK_SHIFT][index & CHUNK_SIZE - 1];
    }

    private long reserve(final AbstractSqueakObjectWithHash object) {
        final long oop = reserveIfAbsent(object);
        assert oop != OopMap.ABSENT : "Object has already been reserved";
        return oop;
    }

    /** Answers the new oop of the object, or {@link OopMap#ABSENT} if it had already been reserved. */
    private long reserveIfAbsent(final AbstractSqueakObjectWithHash object) {
        final int slot = oopMap.findSlot(object);
        if (slot < 0) {
            return OopMap.ABSENT;
        }
        assert object.assertNotForwarded();
        final int numSlots = object.getNumSlots();
        final int headerSlots = numSlots < SqueakImageConstants.OVERFLOW_SLOTS ? 1 : 2;
        final int offset = (headerSlots - 1) * SqueakImageConstants.WORD_SIZE;
        final long oop = nextChunk + offset;
        nextChunk += (long) (headerSlots + Math.max(numSlots, 1 /* at least an alignment word */)) * SqueakImageConstants.WORD_SIZE;

        oopMap.putAtSlot(slot, object, oop);
        if (numTracedObjects == tracedStarts.length) {
            tracedStarts = Arrays.copyOf(tracedStarts, numTracedObjects + (numTracedObjects >> 1) + 16);
        }
        final int chunkIndex = numTracedObjects >>> CHUNK_SHIFT;
        if (chunkIndex == tracedObjects.length) {
            tracedObjects = Arrays.copyOf(tracedObjects, chunkIndex * 2);
        }
        AbstractSqueakObjectWithHash[] chunk = tracedObjects[chunkIndex];
        if (chunk == null) {
            chunk = new AbstractSqueakObjectWithHash[CHUNK_SIZE];
            tracedObjects[chunkIndex] = chunk;
        }
        chunk[numTracedObjects & CHUNK_SIZE - 1] = object;
        if (numPendingObjects == pendingObjects.length) {
            pendingObjects = Arrays.copyOf(pendingObjects, numPendingObjects * 2);
        }
        pendingObjects[numPendingObjects++] = numTracedObjects;
        /* In range, as the oop is (see OopMap). */
        tracedStarts[numTracedObjects] = (int) ((oop - offset - image.flags.getOldBaseAddress()) / SqueakImageConstants.WORD_SIZE);
        numTracedObjects++;
        return oop;
    }

    private long reserveLargeInteger(final long value) {
        return reserveBoxedObject(LargeIntegers.toNativeObject(image, BigInteger.valueOf(value)));
    }

    private long reserveBoxedFloat(final double value) {
        return reserveBoxedObject(new FloatObject(value));
    }

    private long reserveBoxedObject(final AbstractSqueakObjectWithHash object) {
        if (main != null) {
            return main.reserveBoxedObject(object);
        }
        synchronized (additionalBoxedObjects) {
            return reserveBoxedObjectLocked(object);
        }
    }

    private long reserveBoxedObjectLocked(final AbstractSqueakObjectWithHash object) {
        final long oop = nextChunk;
        final int numSlots = object.getNumSlots();
        final int headerSlots = numSlots < 255 ? 1 : 2;
        assert numSlots > 0 : "Boxed objects have at least one slot";
        nextChunk += (long) (headerSlots + numSlots) * SqueakImageConstants.WORD_SIZE /* No padding */;
        additionalBoxedObjects.add(object);
        return oop;
    }

    /** Ensures that the buffer has room for the given number of bytes. */
    private void ensureCapacity(final int numBytes) {
        if (buffer.length - bufferPosition < numBytes) {
            flush();
        }
    }

    private void flush() {
        if (bufferPosition > 0) {
            if (channel == null) {
                /* Workers write objects of a known size into a buffer that must be large enough. */
                throw new UncheckedIOException(new IOException("Objects exceed the size that was reserved for them"));
            }
            writeToChannel(buffer, bufferPosition);
            bufferPosition = 0;
        }
    }

    private void writeToChannel(final byte[] bytes, final int length) {
        final ByteBuffer source = ByteBuffer.wrap(bytes, 0, length);
        try {
            while (source.hasRemaining()) {
                channel.write(source);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        flushedBytes += length;
    }

    public void writeBytes(final byte[] bytes) {
        final int length = bytes.length;
        if (length >= DIRECT_WRITE_THRESHOLD && channel != null) {
            flush();
            writeToChannel(bytes, length);
        } else {
            ensureCapacity(length);
            System.arraycopy(bytes, 0, buffer, bufferPosition, length);
            bufferPosition += length;
        }
    }

    public void writeShorts(final short[] values) {
        int index = 0;
        while (index < values.length) {
            ensureCapacity(Short.BYTES);
            final int end = index + Math.min(values.length - index, (buffer.length - bufferPosition) / Short.BYTES);
            int position = bufferPosition;
            for (; index < end; index++, position += Short.BYTES) {
                VarHandleUtils.putShortIntoBytes(buffer, position, values[index]);
            }
            bufferPosition = position;
        }
    }

    public void writeInts(final int[] values) {
        int index = 0;
        while (index < values.length) {
            ensureCapacity(Integer.BYTES);
            final int end = index + Math.min(values.length - index, (buffer.length - bufferPosition) / Integer.BYTES);
            int position = bufferPosition;
            for (; index < end; index++, position += Integer.BYTES) {
                VarHandleUtils.putIntIntoBytes(buffer, position, values[index]);
            }
            bufferPosition = position;
        }
    }

    public void writeLongs(final long[] values) {
        int index = 0;
        while (index < values.length) {
            ensureCapacity(Long.BYTES);
            final int end = index + Math.min(values.length - index, (buffer.length - bufferPosition) / Long.BYTES);
            int position = bufferPosition;
            for (; index < end; index++, position += Long.BYTES) {
                VarHandleUtils.putLongIntoBytes(buffer, position, values[index]);
            }
            bufferPosition = position;
        }
    }

    private void writeInt(final int value) {
        ensureCapacity(Integer.BYTES);
        VarHandleUtils.putIntIntoBytes(buffer, bufferPosition, value);
        bufferPosition += Integer.BYTES;
    }

    public void writeLong(final long value) {
        ensureCapacity(Long.BYTES);
        VarHandleUtils.putLongIntoBytes(buffer, bufferPosition, value);
        bufferPosition += Long.BYTES;
    }

    public void writePadding(final int byteLength) {
        assert byteLength <= buffer.length;
        ensureCapacity(byteLength);
        Arrays.fill(buffer, bufferPosition, bufferPosition + byteLength, (byte) 0);
        bufferPosition += byteLength;
    }

    public void writeObjectHeader(final long numSlots, final long identityHash, final ClassObject classObject, final long formatOffset) {
        writeObjectHeader(numSlots, identityHash, classObject.getInstanceSpecification(), formatOffset, classObject.getSqueakHash());
    }

    public void writeObjectHeader(final long numSlots, final long identityHash, final long format, final long formatOffset, final long classIndex) {
        assert (format & formatOffset) == 0 : "Invalid formatOffset";
        writeLong(SqueakImageConstants.ObjectHeader.getHeader(numSlots, identityHash, format | formatOffset, classIndex));
    }

    public void writeNil() {
        writeLong(nilOop);
    }

    public void writeFalse() {
        writeLong(falseOop);
    }

    public void writeTrue() {
        writeLong(trueOop);
    }

    public void writeChar(final char value) {
        writeLong(toTaggedCharacter(value));
    }

    public void writeSmallInteger(final long value) {
        writeLong(toTaggedSmallInteger(value));
    }

    public void writeSmallFloat(final double value) {
        writeLong(toTaggedSmallFloat(value));
    }

    public void writeObject(final Object object) {
        writeLong(toWord(object));
    }

    public void writeObjects(final Object[] objects) {
        int index = 0;
        while (index < objects.length) {
            ensureCapacity(Long.BYTES);
            final int end = index + Math.min(objects.length - index, (buffer.length - bufferPosition) / Long.BYTES);
            int position = bufferPosition;
            for (; index < end; index++, position += Long.BYTES) {
                VarHandleUtils.putLongIntoBytes(buffer, position, toWord(objects[index]));
            }
            bufferPosition = position;
        }
    }

    public void writeObjectIfTracedElseNil(final Object object) {
        if (object instanceof final AbstractSqueakObjectWithHash aso) {
            final long oop = oopMap.get(aso);
            writeLong(oop != OopMap.ABSENT ? oop : nilOop);
        } else {
            writeLong(toWord(object));
        }
    }

    private static long toTaggedCharacter(final long value) {
        return value << SqueakImageConstants.NUM_TAG_BITS | SqueakImageConstants.CHARACTER_TAG;
    }

    private long toTaggedSmallInteger(final long value) {
        if (SqueakImageConstants.SMALL_INTEGER_MIN_VAL <= value && value <= SqueakImageConstants.SMALL_INTEGER_MAX_VAL) {
            return (value < 0 ? 0x8000000000000000L : 0) + value << SqueakImageConstants.NUM_TAG_BITS | SqueakImageConstants.SMALL_INTEGER_TAG;
        } else {
            /* value is too big for SmallInteger, so allocate a LargeIntegerObject for it. */
            return reserveLargeInteger(value);
        }
    }

    private long toTaggedSmallFloat(final double value) {
        assert Double.isFinite(value) : "Unboxed values must be finite";
        final long bits = Double.doubleToRawLongBits(value);
        if (isSmallFloatValue(bits)) {
            /* See Spur64BitMemoryManager>>smallFloatObjectOfBits:. */
            long valueWithoutTag = Long.rotateLeft(bits, 1);
            if (Long.compareUnsigned(valueWithoutTag, 1) > 0) { // a.k.a. ~= +/-0.0
                valueWithoutTag -= SqueakImageConstants.SMALL_FLOAT_TAG_BITS_MASK;
            }
            return valueWithoutTag << SqueakImageConstants.NUM_TAG_BITS | SqueakImageConstants.SMALL_FLOAT_TAG;
        } else {
            return reserveBoxedFloat(value);
        }
    }

    /** See Spur64BitMemoryManager>>isSmallFloatValue:. */
    private static boolean isSmallFloatValue(final long bits) {
        final long exponent = bits >>> SqueakImageConstants.SMALL_FLOAT_MANTISSA_BITS & 0x7FF;
        if (exponent > SqueakImageConstants.SMALL_FLOAT_EXPONENT_OFFSET) {
            return exponent <= 0xFF + SqueakImageConstants.SMALL_FLOAT_EXPONENT_OFFSET;
        } else if ((bits & (1L << SqueakImageConstants.SMALL_FLOAT_MANTISSA_BITS) - 1) != 0) {
            return exponent == SqueakImageConstants.SMALL_FLOAT_EXPONENT_OFFSET;
        } else {
            return exponent == 0; // +/-0.0
        }
    }

    /**
     * Maps objects (by identity) to their oops in the image that is being written. Replaces a
     * {@code HashMap<AbstractSqueakObjectWithHash, Long>}: almost all of the time for tracing and
     * writing is spent on cache misses of these lookups, so the table is kept as small as possible
     * (no entry objects, oops as 32-bit word offsets, up to 3/4 full).
     */
    private static final class OopMap {
        private static final long ABSENT = -1;
        /** Oops are stored as unsigned 32-bit word offsets from the base address. */
        private static final long MAX_OFFSET = (1L << Integer.SIZE) * SqueakImageConstants.WORD_SIZE;

        private final long baseAddress;
        /** In chunks, see {@link #CHUNK_SHIFT}. */
        private AbstractSqueakObjectWithHash[][] keys;
        private int[] offsets;
        private int size;
        private int growThreshold;
        private int mask;
        private int shift;

        private OopMap(final long baseAddress, final int expectedSize) {
            this.baseAddress = baseAddress;
            int capacity = CHUNK_SIZE;
            while (capacity - (capacity >> 2) <= expectedSize) {
                capacity <<= 1;
            }
            allocate(capacity);
        }

        private void allocate(final int capacity) {
            assert Integer.bitCount(capacity) == 1 && capacity >= CHUNK_SIZE;
            keys = new AbstractSqueakObjectWithHash[capacity >>> CHUNK_SHIFT][CHUNK_SIZE];
            offsets = new int[capacity];
            growThreshold = capacity - (capacity >> 2);
            mask = capacity - 1;
            shift = Integer.numberOfLeadingZeros(capacity) + 1;
        }

        private int firstSlot(final AbstractSqueakObjectWithHash key) {
            /* Fibonacci hashing: spreads the identity hash codes over the upper bits. */
            return System.identityHashCode(key) * 0x9E3779B9 >>> shift;
        }

        private long get(final AbstractSqueakObjectWithHash key) {
            final AbstractSqueakObjectWithHash[][] theKeys = keys;
            final int theMask = mask;
            int slot = firstSlot(key);
            while (true) {
                final AbstractSqueakObjectWithHash candidate = theKeys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1];
                if (candidate == key) {
                    return baseAddress + Integer.toUnsignedLong(offsets[slot]) * SqueakImageConstants.WORD_SIZE;
                } else if (candidate == null) {
                    return ABSENT;
                }
                slot = slot + 1 & theMask;
            }
        }

        /** Answers the slot at which the key can be put, or -1 if it is already present. */
        private int findSlot(final AbstractSqueakObjectWithHash key) {
            if (size >= growThreshold) {
                grow();
            }
            final AbstractSqueakObjectWithHash[][] theKeys = keys;
            final int theMask = mask;
            int slot = firstSlot(key);
            while (true) {
                final AbstractSqueakObjectWithHash candidate = theKeys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1];
                if (candidate == null) {
                    return slot;
                } else if (candidate == key) {
                    return -1;
                }
                slot = slot + 1 & theMask;
            }
        }

        private void putAtSlot(final int slot, final AbstractSqueakObjectWithHash key, final long oop) {
            assert keys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1] == null && oop != ABSENT;
            final long offset = oop - baseAddress;
            if (offset < 0 || offset >= MAX_OFFSET) {
                throw new UncheckedIOException(new IOException("Image is too large to be written"));
            }
            keys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1] = key;
            offsets[slot] = (int) (offset / SqueakImageConstants.WORD_SIZE);
            size++;
        }

        private void grow() {
            final AbstractSqueakObjectWithHash[][] oldKeys = keys;
            final int[] oldOffsets = offsets;
            if (oldOffsets.length >= 1 << 30) {
                throw new UncheckedIOException(new IOException("Too many objects to write an image"));
            }
            allocate(oldOffsets.length << 1);
            for (int i = 0; i < oldOffsets.length; i++) {
                final AbstractSqueakObjectWithHash key = oldKeys[i >>> CHUNK_SHIFT][i & CHUNK_SIZE - 1];
                if (key != null) {
                    int slot = firstSlot(key);
                    while (keys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1] != null) {
                        slot = slot + 1 & mask;
                    }
                    keys[slot >>> CHUNK_SHIFT][slot & CHUNK_SIZE - 1] = key;
                    offsets[slot] = oldOffsets[i];
                }
            }
        }
    }
}
