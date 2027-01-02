/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.image;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS_DESCRIPTION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.METACLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SPECIAL_OBJECT;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.MemorySegmentReader;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

/**
 * Loads a Spur image. The image file is mapped into memory and read in place: a first pass over
 * the object headers records where objects start ({@link ObjectStarts}), which is all that is
 * needed to resolve object pointers to entries of the object table. Objects are then created and
 * filled in directly from the mapped file (see {@link SqueakImageChunk}).
 */
public final class SqueakImageReader {
    /*
     * Boxed values that end up in object arrays (method literals, array storage, generic slots)
     * are shared while loading: images contain many equal small integers and floats.
     */
    private static final int BOXED_LONG_CACHE_LOW = -1024;
    private static final int BOXED_LONG_CACHE_HIGH = 16384;
    private final Long[] boxedLongCache = new Long[BOXED_LONG_CACHE_HIGH - BOXED_LONG_CACHE_LOW];
    private final HashMap<Double, Double> boxedDoubleCache = new HashMap<>();
    public final SqueakImageContext image;

    /*
     * The image data (everything after the image header), either off-heap (memoryBase is null and
     * memoryOffset an address) or a byte array (memoryOffset is an index into it).
     */
    private Object memoryBase;
    private long memoryOffset;
    private long dataSize;

    /*
     * Segments of the image. Consecutive segments are adjacent in the file, but not necessarily in
     * the address space that the object pointers of the image refer to.
     */
    private int numSegments;
    private long[] segmentAddresses = new long[4];
    private long[] segmentPositions = new long[4];
    private long[] segmentSizes = new long[4];

    private final ObjectStarts objectStarts = new ObjectStarts();
    /*
     * The object table: one entry per object in the image, in file order. It is split into chunks
     * that are allocated when first written to. A single large array is always part of the old
     * generation, so each reference store needs the expensive part of the GC's write barrier (G1:
     * a memory barrier on AArch64); young chunks avoid this for most stores, as the table is
     * filled in roughly the same order as the objects appear in the file.
     */
    private static final int OBJECTS_CHUNK_SHIFT = 14;
    private static final int OBJECTS_CHUNK_SIZE = 1 << OBJECTS_CHUNK_SHIFT;
    private Object[][] objects;
    private int numObjects;
    /** Classes by class index. */
    private ClassObject[] classes = new ClassObject[SqueakImageConstants.CLASS_TABLE_PAGE_SIZE];

    private long specialObjectsPointer;
    private long freePageListPosition = -1;
    private long hiddenRootsPosition = -1;
    private SqueakImageChunk hiddenRootsChunk;

    public SqueakImageReader(final SqueakImageContext image) {
        this.image = image;
    }

    /** Image reading happens only once per TruffleSqueak instance and does not benefit from Truffle compilation. */
    @TruffleBoundary
    public static void load(final SqueakImageContext image) {
        new SqueakImageReader(image).run();
    }

    private void run() {
        SqueakImageContext.initializeBeforeLoadingImage();
        final long start = System.nanoTime();
        final TruffleFile truffleFile = image.env.getPublicTruffleFile(image.getImagePath());
        if (!truffleFile.isRegularFile()) {
            throw SqueakException.create(MiscUtils.format("Image at '%s' does not exist.", image.getImagePath()));
        }
        try (var channel = truffleFile.newByteChannel(EnumSet.of(StandardOpenOption.READ))) {
            final long fileSize = channel.size();
            try (var arena = Arena.ofConfined()) {
                MemorySegment segment;
                try {
                    segment = (MemorySegment) channel.map(FileChannel.MapMode.READ_ONLY, 0, fileSize, arena);
                } catch (final UnsupportedOperationException e) {
                    /* The file system of an embedder may not support memory mapping. */
                    segment = readFully(channel, fileSize);
                }
                /* The objects are created from the mapped file, which must thus stay mapped until all are filled in. */
                readHeaderAndScanObjects(segment);
                final long scanned = System.nanoTime();
                initObjects();
                image.setHiddenRoots((ArrayObject) hiddenRootsChunk.asObject());
                ObjectGraphUtils.setLastSeenObjects(numObjects);
                if (LogUtils.IMAGE.isLoggable(Level.FINE)) {
                    final long end = System.nanoTime();
                    LogUtils.IMAGE.fine("Image loaded in " + (end - start) / 1_000_000 + "ms (" + numObjects + " objects, " + fileSize + " bytes; scan: " + (scanned - start) / 1_000_000 +
                                    "ms, objects: " + (end - scanned) / 1_000_000 + "ms).");
                    LogUtils.IMAGE.fine("Image screen size is " + image.flags.getScreenWidth() + "x" + image.flags.getScreenHeight());
                }
            } finally {
                memoryBase = null;
                memoryOffset = 0;
                dataSize = 0;
            }
        } catch (final IOException e) {
            throw SqueakException.create("Failed to read Smalltalk image:", e.getMessage());
        }
        image.getSqueakImage();
    }

    private static MemorySegment readFully(final SeekableByteChannel channel, final long fileSize) throws IOException {
        if (fileSize > Integer.MAX_VALUE - 8) {
            throw new IOException("Image is too large to be read without memory mapping");
        }
        final ByteBuffer buffer = ByteBuffer.allocate((int) fileSize);
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            // read the remaining bytes
        }
        if (buffer.hasRemaining()) {
            throw new IOException("Unexpected end of image file");
        }
        return MemorySegment.ofArray(buffer.array());
    }

    private void readHeaderAndScanObjects(final MemorySegment segment) {
        if (segment.byteSize() < SqueakImageConstants.IMAGE_HEADER_SIZE) {
            throw SqueakException.create("Image file is too small to contain an image header.");
        }
        final MemorySegmentReader segmentReader = new MemorySegmentReader(segment, ByteOrder.LITTLE_ENDIAN);
        // Read header
        image.imageFormat = segmentReader.getInt();
        if (!ArrayUtils.contains(SqueakImageConstants.SUPPORTED_IMAGE_FORMATS, image.imageFormat)) {
            throw SqueakException.create(MiscUtils.format("Image format %s not supported. Please supply a compatible 64bit Spur image (%s).", image.imageFormat,
                            Arrays.toString(SqueakImageConstants.SUPPORTED_IMAGE_FORMATS)));
        }

        // Base header start
        final int headerSize = segmentReader.getInt();
        final long imageDataSize = segmentReader.getLong();
        final long oldBaseAddress = segmentReader.getLong();
        specialObjectsPointer = segmentReader.getLong();
        // 1 word last used hash
        segmentReader.getLong();
        final long snapshotScreenSize = segmentReader.getLong();
        final long headerFlags = segmentReader.getLong();
        // extraVMMemory
        segmentReader.getInt();

        // Spur header start
        // numStackPages
        segmentReader.getShort();
        // cogCodeSize
        segmentReader.getShort();
        assert segmentReader.position() == 64 : "Wrong position";
        // edenBytes
        segmentReader.getInt();
        final short maxExternalSemaphoreTableSize = segmentReader.getShort();
        // unused, realign to word boundary
        segmentReader.getShort();
        assert segmentReader.position() == 72 : "Wrong position";
        final long firstSegmentSize = segmentReader.getLong();
        // freeOldSpace
        segmentReader.getLong();

        image.flags.initialize(oldBaseAddress, headerFlags, snapshotScreenSize, maxExternalSemaphoreTableSize);

        if (headerSize < segmentReader.position() || imageDataSize < 0 || imageDataSize > segment.byteSize() - headerSize || imageDataSize % SqueakImageConstants.WORD_SIZE != 0) {
            throw SqueakException.create(MiscUtils.format("Corrupt image: header size %s and data size %s do not match file size %s.", headerSize, imageDataSize, segment.byteSize()));
        }
        dataSize = imageDataSize;
        if (segment.isNative()) {
            memoryBase = null;
            memoryOffset = segment.address() + headerSize;
        } else {
            memoryBase = segment.heapBase().orElseThrow();
            memoryOffset = headerSize;
        }
        scanObjects(oldBaseAddress, firstSegmentSize);
    }

    /** Records the position of each object in {@link #objectStarts} and sets up the object table. */
    private void scanObjects(final long oldBaseAddress, final long firstSegmentSize) {
        objectStarts.initialize(dataSize);
        final LongList ignoredObjects = new LongList();
        long segmentStart = 0;
        long segmentAddress = oldBaseAddress;
        long segmentSize = firstSegmentSize;
        while (true) {
            if (segmentSize < SqueakImageConstants.IMAGE_BRIDGE_SIZE || segmentSize > dataSize - segmentStart) {
                throw SqueakException.create(MiscUtils.format("Corrupt image: segment of %s bytes at position %s exceeds the image data (%s bytes).", segmentSize, segmentStart, dataSize));
            }
            final long bridgePosition = segmentStart + segmentSize - SqueakImageConstants.IMAGE_BRIDGE_SIZE;
            addSegment(segmentAddress, segmentStart, segmentSize - SqueakImageConstants.IMAGE_BRIDGE_SIZE);
            long position = segmentStart;
            while (position < bridgePosition) {
                position = scanObject(position, bridgePosition, ignoredObjects);
            }
            assert position == bridgePosition;
            /* The bridge connects to the next segment: its span and the size of the next segment. */
            final long bridge = getLong(bridgePosition);
            final long bridgeSpan = (bridge & SqueakImageConstants.SLOTS_MASK) != 0 ? bridge & ~SqueakImageConstants.SLOTS_MASK : 0;
            final long nextSegmentSize = getLong(bridgePosition + SqueakImageConstants.WORD_SIZE);
            if (nextSegmentSize == 0) {
                break;
            }
            segmentAddress += segmentSize + bridgeSpan * SqueakImageConstants.WORD_SIZE;
            segmentStart += segmentSize;
            segmentSize = nextSegmentSize;
        }
        if (hiddenRootsPosition < 0) {
            throw SqueakException.create("Corrupt image: hidden roots object not found.");
        }
        numObjects = objectStarts.finish();
        objects = new Object[(numObjects + OBJECTS_CHUNK_SIZE - 1) >>> OBJECTS_CHUNK_SHIFT][];
        /* Ignored objects are nil. */
        for (int i = 0; i < ignoredObjects.size; i++) {
            setObject(objectStarts.indexOf(ignoredObjects.values[i]), NilObject.SINGLETON);
        }
        hiddenRootsChunk = getChunkAtPosition(hiddenRootsPosition);
    }

    private void addSegment(final long address, final long position, final long size) {
        if (numSegments == segmentAddresses.length) {
            segmentAddresses = Arrays.copyOf(segmentAddresses, numSegments * 2);
            segmentPositions = Arrays.copyOf(segmentPositions, numSegments * 2);
            segmentSizes = Arrays.copyOf(segmentSizes, numSegments * 2);
        }
        segmentAddresses[numSegments] = address;
        segmentPositions[numSegments] = position;
        segmentSizes[numSegments] = size;
        numSegments++;
    }

    /** Answers the position after the object that starts at the given position. */
    private long scanObject(final long objectPosition, final long limit, final LongList ignoredObjects) {
        long position = objectPosition;
        long headerWord = getLong(position);
        long numSlots = SqueakImageConstants.ObjectHeader.getNumSlots(headerWord);
        if (numSlots == SqueakImageConstants.OVERFLOW_SLOTS) {
            numSlots = headerWord & ~SqueakImageConstants.SLOTS_MASK;
            position += SqueakImageConstants.WORD_SIZE;
            if (position >= limit) {
                throw corruptObject(objectPosition);
            }
            headerWord = getLong(position);
            if (SqueakImageConstants.ObjectHeader.getNumSlots(headerWord) != SqueakImageConstants.OVERFLOW_SLOTS) {
                throw corruptObject(objectPosition);
            }
        }
        /* Objects without slots are followed by an alignment word. */
        final long end = position + SqueakImageConstants.WORD_SIZE + Math.max(numSlots, 1) * SqueakImageConstants.WORD_SIZE;
        if (numSlots > Integer.MAX_VALUE / SqueakImageConstants.WORD_SIZE || end > limit) {
            if (numSlots <= (limit - position) / SqueakImageConstants.WORD_SIZE) {
                throw SqueakException.create(MiscUtils.format("Image object at byte offset %s is too large (%s slots). Maximum supported object size is %s slots.", objectPosition, numSlots,
                                Integer.MAX_VALUE / SqueakImageConstants.WORD_SIZE));
            }
            throw corruptObject(objectPosition);
        }
        objectStarts.add(position);
        final int classIndex = SqueakImageConstants.ObjectHeader.getClassIndex(headerWord);
        if (ignoreObjectData(headerWord, classIndex, numSlots)) {
            /* Skip some hidden objects for performance reasons. */
            ignoredObjects.add(position);
        }
        if (hiddenRootsPosition < 0 && isHiddenObject(classIndex)) {
            if (freePageListPosition < 0) {
                assert classIndex == SqueakImageConstants.WORD_SIZE_CLASS_INDEX_PUN && numSlots == SqueakImageConstants.NUM_FREE_LISTS;
                freePageListPosition = position; /* First hidden object. */
            } else {
                if (classIndex != SqueakImageConstants.ARRAY_CLASS_INDEX_PUN || numSlots != SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS + SqueakImageConstants.HIDDEN_ROOT_SLOTS) {
                    throw SqueakException.create("Corrupt image: hidden roots object has an unexpected size or class index.");
                }
                hiddenRootsPosition = position; /* Second hidden object. */
            }
        }
        return end;
    }

    private static SqueakException corruptObject(final long position) {
        return SqueakException.create(MiscUtils.format("Corrupt image: object at byte offset %s of the image data exceeds its segment.", position));
    }

    /*
     * Memory access. The bounds are always checked: the positions come from the image file, and the image data
     * is released when the image has been loaded.
     */

    long getLong(final long position) {
        checkBounds(position, Long.BYTES);
        return UnsafeUtils.getLongFromMemory(memoryBase, memoryOffset + position);
    }

    byte[] copyBytes(final long position, final int length) {
        checkBounds(position, length);
        return UnsafeUtils.copyMemoryToBytes(memoryBase, memoryOffset + position, length);
    }

    short[] copyShorts(final long position, final int length) {
        checkBounds(position, (long) length * Short.BYTES);
        return UnsafeUtils.copyMemoryToShorts(memoryBase, memoryOffset + position, length);
    }

    int[] copyInts(final long position, final int length) {
        checkBounds(position, (long) length * Integer.BYTES);
        return UnsafeUtils.copyMemoryToInts(memoryBase, memoryOffset + position, length);
    }

    long[] copyLongs(final long position, final int length) {
        checkBounds(position, (long) length * Long.BYTES);
        return UnsafeUtils.copyMemoryToLongs(memoryBase, memoryOffset + position, length);
    }

    private void checkBounds(final long position, final long numBytes) {
        if (position < 0 || numBytes < 0 || position > dataSize - numBytes) {
            throw SqueakException.create(MiscUtils.format("Corrupt image: access to %s bytes at position %s of %s bytes of image data.", numBytes, position, dataSize));
        }
    }

    /*
     * Object table
     */

    /** Answers the position of the object header that the given object pointer refers to. */
    private long positionOf(final long address) {
        /* The common case: a single segment. */
        final long firstSegmentOffset = address - segmentAddresses[0];
        if (Long.compareUnsigned(firstSegmentOffset, segmentSizes[0]) < 0) {
            return firstSegmentOffset;
        }
        for (int i = 1; i < numSegments; i++) {
            final long offset = address - segmentAddresses[i];
            if (Long.compareUnsigned(offset, segmentSizes[i]) < 0) {
                return segmentPositions[i] + offset;
            }
        }
        throw SqueakException.create(MiscUtils.format("Corrupt image: object pointer 0x%s is outside of the image.", Long.toHexString(address)));
    }

    Object getObject(final int objectIndex) {
        final Object[] chunk = objects[objectIndex >>> OBJECTS_CHUNK_SHIFT];
        return chunk == null ? null : chunk[objectIndex & OBJECTS_CHUNK_SIZE - 1];
    }

    void setObject(final int objectIndex, final Object value) {
        Object[] chunk = objects[objectIndex >>> OBJECTS_CHUNK_SHIFT];
        if (chunk == null) {
            chunk = new Object[OBJECTS_CHUNK_SIZE];
            objects[objectIndex >>> OBJECTS_CHUNK_SHIFT] = chunk;
        }
        chunk[objectIndex & OBJECTS_CHUNK_SIZE - 1] = value;
    }

    SqueakImageChunk getChunk(final long address) {
        final long position = positionOf(address);
        final int index = objectStarts.indexOf(position);
        if (index < 0) {
            throw SqueakException.create(MiscUtils.format("Corrupt image: object pointer 0x%s does not refer to an object.", Long.toHexString(address)));
        }
        return newChunk(position, index);
    }

    private SqueakImageChunk getChunkAtPosition(final long position) {
        return newChunk(position, objectStarts.indexOf(position));
    }

    /** Creates the chunk for the object whose header is at the given position. */
    private SqueakImageChunk newChunk(final long position, final int objectIndex) {
        final long headerWord = getLong(position);
        int numSlots = SqueakImageConstants.ObjectHeader.getNumSlots(headerWord);
        if (numSlots == SqueakImageConstants.OVERFLOW_SLOTS) {
            /* Has been validated by scanObject. */
            numSlots = (int) (getLong(position - SqueakImageConstants.WORD_SIZE) & ~SqueakImageConstants.SLOTS_MASK);
        }
        return new SqueakImageChunk(this, headerWord, position + SqueakImageConstants.WORD_SIZE, numSlots, objectIndex);
    }

    Object decodePointer(final long ptr) {
        switch ((int) (ptr & 7)) {
            case SqueakImageConstants.OBJECT_TAG:
                final long position = positionOf(ptr);
                final int index = objectStarts.indexOf(position);
                if (index < 0) {
                    throw SqueakException.create(MiscUtils.format("Corrupt image: object pointer 0x%s does not refer to an object.", Long.toHexString(ptr)));
                }
                final Object object = getObject(index);
                return object != null ? object : newChunk(position, index).asObject();
            case SqueakImageConstants.SMALL_INTEGER_TAG: // SmallInteger
                return boxSmallInteger(ptr >> SqueakImageConstants.NUM_TAG_BITS);
            case SqueakImageConstants.CHARACTER_TAG: // Character
                return CharacterObject.valueOf(MiscUtils.toIntExact(ptr >> SqueakImageConstants.NUM_TAG_BITS));
            case SqueakImageConstants.SMALL_FLOAT_TAG:
                /* SmallFloat (see Spur64BitMemoryManager>>#smallFloatBitsOf:). */
                long valueWithoutTag = ptr >>> SqueakImageConstants.NUM_TAG_BITS;
                if (valueWithoutTag > 1) {
                    valueWithoutTag += SqueakImageConstants.SMALL_FLOAT_TAG_BITS_MASK;
                }
                final double value = Double.longBitsToDouble(Long.rotateRight(valueWithoutTag, 1));
                assert Double.isFinite(value) : "SmallFloats must be finite";
                return boxSmallFloat(value);
            default:
                throw SqueakException.create("Unexpected pointer");
        }
    }

    /** Answers the chunk of the class with the given index, or {@code null} if there is none. */
    SqueakImageChunk getClassChunk(final int classIndex) {
        final int majorIndex = SqueakImageConstants.majorClassIndexOf(classIndex);
        final int minorIndex = SqueakImageConstants.minorClassIndexOf(classIndex);
        final SqueakImageChunk classTablePage = getChunk(hiddenRootsChunk.getWord(majorIndex));
        if (classTablePage.isNil() || classTablePage.getWordSize() != SqueakImageConstants.CLASS_TABLE_PAGE_SIZE) {
            return null; /* Not a class table page. */
        }
        final long classPointer = classTablePage.getWord(minorIndex);
        return (classPointer & 7) == SqueakImageConstants.OBJECT_TAG ? getChunk(classPointer) : null;
    }

    /** Answers the class with the given index, or {@code null} if there is none. */
    ClassObject getClassObject(final int classIndex) {
        if (classIndex < classes.length) {
            final ClassObject cachedClass = classes[classIndex];
            if (cachedClass != null) {
                return cachedClass;
            }
        }
        final SqueakImageChunk classChunk = getClassChunk(classIndex);
        final ClassObject classObject = classChunk == null ? null : classChunk.asClassObject();
        if (classObject != null) {
            if (classIndex >= classes.length) {
                classes = Arrays.copyOf(classes, Math.max(classes.length * 2, classIndex + 1));
            }
            classes[classIndex] = classObject;
        }
        return classObject;
    }

    /** For tests: creates a chunk for an object with the given data that is not part of an image. */
    public static SqueakImageChunk newChunkForTesting(final SqueakImageContext image, final long header, final byte[] data) {
        assert data.length % SqueakImageConstants.WORD_SIZE == 0;
        final SqueakImageReader reader = new SqueakImageReader(image);
        reader.memoryBase = data;
        reader.dataSize = data.length;
        reader.numObjects = 1;
        reader.objects = new Object[1][];
        return new SqueakImageChunk(reader, header, 0, data.length / SqueakImageConstants.WORD_SIZE, 0);
    }

    private static boolean ignoreObjectData(final long headerWord, final int classIndex, final long size) {
        return isFreeObject(classIndex) || isObjectStack(classIndex, size) || isHiddenObject(classIndex) && SqueakImageConstants.ObjectHeader.isPinned(headerWord);
    }

    Long boxSmallInteger(final long value) {
        if (BOXED_LONG_CACHE_LOW <= value && value < BOXED_LONG_CACHE_HIGH) {
            final int index = (int) value - BOXED_LONG_CACHE_LOW;
            Long boxed = boxedLongCache[index];
            if (boxed == null) {
                boxed = value;
                boxedLongCache[index] = boxed;
            }
            return boxed;
        } else {
            return value;
        }
    }

    Double boxSmallFloat(final double value) {
        final Double boxed = value;
        final Double existing = boxedDoubleCache.putIfAbsent(boxed, boxed);
        return existing != null ? existing : boxed;
    }

    protected static boolean isHiddenObject(final int classIndex) {
        return classIndex <= SqueakImageConstants.LAST_CLASS_INDEX_PUN;
    }

    private static boolean isFreeObject(final int classIndex) {
        return classIndex == SqueakImageConstants.FREE_OBJECT_CLASS_INDEX_PUN;
    }

    private static boolean isObjectStack(final int classIndex, final long size) {
        return classIndex == SqueakImageConstants.WORD_SIZE_CLASS_INDEX_PUN && size == SqueakImageConstants.OBJ_STACK_PAGE_SLOTS;
    }

    private SqueakImageChunk specialObjectChunk(final SqueakImageChunk specialObjectsChunk, final int idx) {
        return getChunk(specialObjectsChunk.getWord(idx));
    }

    private void initializeClass(final SqueakImageChunk specialChunk, final int index, final ClassObject targetClass) {
        final SqueakImageChunk chunk = specialObjectChunk(specialChunk, index).getClassChunk();
        chunk.setObject(targetClass);
        targetClass.setSqueakClass(chunk.getSqueakClass());
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final NativeObject object) {
        final SqueakImageChunk chunk = specialObjectChunk(specialObjectsChunk, idx);
        object.initializeFrom(chunk);
        if (chunk.getFormat() <= 15 || chunk.getFormat() > 23) {
            throw SqueakException.create("Corrupt image: non-byte object in special objects array at index " + idx);
        }
        object.setStorage(chunk.getBytes());
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final AbstractSqueakObjectWithClassAndHash object) {
        object.initializeFrom(specialObjectChunk(specialObjectsChunk, idx));
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final Object object) {
        specialObjectChunk(specialObjectsChunk, idx).setObject(object);
    }

    private void setOptionalPrebuiltObject(final SqueakImageChunk specialChunk, final int idx, final Supplier<AbstractSqueakObjectWithClassAndHash> supplier) {
        final SqueakImageChunk chunk = specialObjectChunk(specialChunk, idx);
        if (!chunk.isNil()) {
            supplier.get().initializeFrom(chunk);
        }
    }

    private void initPrebuiltConstant() {
        final SqueakImageChunk specialChunk = getChunk(specialObjectsPointer);
        specialChunk.setObject(image.specialObjectsArray);

        // first we find the Metaclass, we need it to correctly instantiate
        // those classes that do not have any instances. Metaclass always
        // has instances, and all instances of Metaclass have their singleton
        // Behavior instance, so these are all correctly initialized already
        final SqueakImageChunk sqArray = specialChunk.getClassChunk();
        final SqueakImageChunk sqArrayClass = sqArray.getClassChunk();
        final SqueakImageChunk sqMetaclass = sqArrayClass.getClassChunk();
        sqMetaclass.setObject(image.metaClass);
        image.metaClass.setSqueakClass(sqMetaclass.getSqueakClass());

        // also cache nil, true, and false classes
        initializeClass(specialChunk, SPECIAL_OBJECT.NIL_OBJECT, image.nilClass);
        initializeClass(specialChunk, SPECIAL_OBJECT.FALSE_OBJECT, image.falseClass);
        initializeClass(specialChunk, SPECIAL_OBJECT.TRUE_OBJECT, image.trueClass);

        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.NIL_OBJECT, NilObject.SINGLETON);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.FALSE_OBJECT, BooleanObject.FALSE);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.TRUE_OBJECT, BooleanObject.TRUE);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SCHEDULER_ASSOCIATION, image.schedulerAssociation);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_BITMAP, image.bitmapClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_SMALL_INTEGER, image.smallIntegerClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_STRING, image.byteStringClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_ARRAY, image.arrayClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SMALLTALK_DICTIONARY, image.smalltalk);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_FLOAT, image.floatClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_METHOD_CONTEXT, image.methodContextClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_WIDE_STRING, image::initializeWideStringClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_POINT, image.pointClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_LARGE_POSITIVE_INTEGER, image.largePositiveIntegerClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_MESSAGE, image.messageClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_COMPILED_METHOD, () -> image.compiledMethodClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_SEMAPHORE, image.semaphoreClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_CHARACTER, image.characterClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_DOES_NOT_UNDERSTAND, image.doesNotUnderstand);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_CANNOT_RETURN, image.cannotReturn);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SPECIAL_SELECTORS, image.specialSelectors);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_MUST_BE_BOOLEAN, image.mustBeBooleanSelector);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_BYTE_ARRAY, image.byteArrayClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_PROCESS, () -> image.processClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_DOUBLE_BYTE_ARRAY, image::initializeDoubleByteArrayClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_WORD_ARRAY, image::initializeWordArrayClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_DOUBLE_WORD_ARRAY, image::initializeDoubleWordArrayClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_CANNOT_INTERPRET, image.cannotInterpretSelector);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_BLOCK_CLOSURE, () -> image.blockClosureClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_FULL_BLOCK_CLOSURE, image::initializeFullBlockClosureClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_LARGE_NEGATIVE_INTEGER, image.largeNegativeIntegerClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_ADDRESS, image::initializeExternalAddressClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_STRUCTURE, image::initializeExternalStructureClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_DATA, image::initializeExternalDataClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_FUNCTION, image::initializeExternalFunctionClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_LIBRARY, image::initializeExternalLibraryClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_ABOUT_TO_RETURN, image.aboutToReturnSelector);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_RUN_WITHIN, image.runWithInSelector);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.PRIM_ERR_TABLE_INDEX, image.primitiveErrorTable);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_ALIEN, image::initializeAlienClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_UNSAFE_ALIEN, image::initializeUnsafeAlienClass);

        image.specialObjectsArray.setSqueakClass(specialChunk.getSqueakClass());
        image.specialObjectsArray.fillin(specialChunk);
        image.specialSelectors.fillin(specialChunk.getChunk(SPECIAL_OBJECT.SPECIAL_SELECTORS));
    }

    private void initObjects() {
        initPrebuiltConstant();
        fillInClassObjects();
        fillInObjects();
        fillInClassesFromCompactClassList();
    }

    /**
     * Fill in classes and ensure instances of Behavior and its subclasses use {@link ClassObject}.
     */
    private void fillInClassObjects() {
        /*
         * Locate Metaclass and its superclasses on chunk level (Metaclass is the class of the class
         * of the class of the specialObjectsArray), which works before any object is materialized.
         */
        final SqueakImageChunk specialObjectsChunk = getChunk(specialObjectsPointer);
        final SqueakImageChunk sqArray = specialObjectsChunk.getClassChunk();
        final SqueakImageChunk sqArrayClass = sqArray.getClassChunk();
        final SqueakImageChunk sqMetaclass = sqArrayClass.getClassChunk();
        final SqueakImageChunk sqClassDescription = getSuperclassChunk(sqMetaclass);
        final SqueakImageChunk sqBehavior = getSuperclassChunk(sqClassDescription);

        final List<SqueakImageChunk> metaclassChunks = new ArrayList<>();

        /* Pass 1: Instantiate ClassObjects for all metaclasses and their sole instance (thisClass). */
        for (int p = 0; p < SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS; p++) {
            final SqueakImageChunk classTablePage = getChunk(hiddenRootsChunk.getWord(p));
            if (classTablePage.isNil() || classTablePage.getWordSize() != SqueakImageConstants.CLASS_TABLE_PAGE_SIZE) {
                break; /* End of classTable reached (pages are consecutive). */
            }
            for (int i = 0; i < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; i++) {
                final long potentialClassPtr = classTablePage.getWord(i);
                if ((potentialClassPtr & 7) != SqueakImageConstants.OBJECT_TAG) {
                    continue;
                }
                final SqueakImageChunk classChunk = getChunk(potentialClassPtr);
                if (classChunk.isNil()) {
                    continue;
                }

                if (isMetaclassChunk(classChunk, sqMetaclass)) {
                    metaclassChunks.add(classChunk);
                    assert classChunk.getWordSize() >= METACLASS.INST_SIZE;
                    final ClassObject metaClassObject = classChunk.asClassObject();
                    assert metaClassObject != null;
                    metaClassObject.setInstancesAreClasses();
                    final SqueakImageChunk classInstance = getThisClassChunk(classChunk);
                    if (classInstance != null) {
                        classInstance.asClassObject();
                    }
                }
            }
        }

        final HashSet<ClassObject> behaviorClasses = new HashSet<>(32);
        final ClassObject classDescriptionClass = sqClassDescription.asClassObject();
        final ClassObject behaviorClass = sqBehavior.asClassObject();
        if (classDescriptionClass != null) {
            classDescriptionClass.setInstancesAreClasses();
            behaviorClasses.add(classDescriptionClass);
        }
        if (behaviorClass != null) {
            behaviorClass.setInstancesAreClasses();
            behaviorClasses.add(behaviorClass);
        }

        final List<ClassObject> classInstances = new ArrayList<>(metaclassChunks.size());

        /* Pass 2: Fill in all classes. */
        for (final SqueakImageChunk metaclassChunk : metaclassChunks) {
            final SqueakImageChunk classInstanceChunk = getThisClassChunk(metaclassChunk);
            if (classInstanceChunk != null) {
                final ClassObject classObject = classInstanceChunk.asClassObject();
                if (classObject != null) {
                    classObject.fillin(classInstanceChunk);
                    classInstances.add(classObject);
                }
            }
        }

        /* Pass 3: Propagate instancesAreClasses down the hierarchy. */
        for (final ClassObject classObject : classInstances) {
            checkAndMarkBehaviorClass(classObject, behaviorClasses);
        }

        assert image.metaClass.instancesAreClasses();
        image.setByteSymbolClass(((NativeObject) image.metaClass.getOtherPointers()[CLASS.NAME]).getSqueakClass());
    }

    /**
     * Unbounded hierarchy walk to determine if classChunk's class is kind of Metaclass.
     */
    private boolean isMetaclassChunk(final SqueakImageChunk classChunk, final SqueakImageChunk sqMetaclass) {
        if (classChunk == null || classChunk.isNil()) {
            return false;
        }
        SqueakImageChunk current = classChunk.getClassChunk();
        /* Bounded, so that a cyclic hierarchy in a corrupt image cannot hang the reader. */
        for (int depth = 0; current != null && !current.isNil() && depth < numObjects; depth++) {
            if (current.isSameAs(sqMetaclass)) {
                return true;
            }
            current = getSuperclassChunk(current);
        }
        return false;
    }

    /**
     * Recursively walks up the class hierarchy to determine if a class inherits from Behavior.
     * Memoizes results in the provided behaviorClasses set.
     */
    private boolean checkAndMarkBehaviorClass(final ClassObject classObject, final HashSet<ClassObject> behaviorClasses) {
        if (classObject == null) {
            return false;
        }
        if (behaviorClasses.contains(classObject)) {
            return true;
        }

        if (checkAndMarkBehaviorClass(classObject.getSuperclassOrNull(), behaviorClasses)) {
            behaviorClasses.add(classObject);
            classObject.setInstancesAreClasses();
            return true;
        }
        return false;
    }

    private SqueakImageChunk getSuperclassChunk(final SqueakImageChunk classChunk) {
        return getClassChunkAt(classChunk, CLASS_DESCRIPTION.SUPERCLASS);
    }

    private SqueakImageChunk getThisClassChunk(final SqueakImageChunk metaclassChunk) {
        return getClassChunkAt(metaclassChunk, METACLASS.THIS_CLASS);
    }

    private SqueakImageChunk getClassChunkAt(final SqueakImageChunk classChunk, final int index) {
        if (index >= classChunk.getWordSize()) {
            return null;
        }
        final long pointer = classChunk.getWord(index);
        if ((pointer & 7) != SqueakImageConstants.OBJECT_TAG) {
            return null;
        }
        final SqueakImageChunk chunk = getChunk(pointer);
        return chunk.isNil() ? null : chunk;
    }

    private void fillInObjects() {
        /* In file order, which is also the order of the object table. */
        int objectIndex = 0;
        for (long position = objectStarts.next(0); position >= 0; position = objectStarts.next(position + SqueakImageConstants.WORD_SIZE)) {
            final int index = objectIndex++;
            Object object = getObject(index);
            if (object == NilObject.SINGLETON) {
                continue; /* Ignored object or nil, nothing to fill in. */
            }
            final SqueakImageChunk chunk = newChunk(position, index);
            if (object == null) {
                object = chunk.asObject();
            }
            if (object instanceof final AbstractSqueakObjectWithHash obj) {
                assert !(obj instanceof final AbstractSqueakObjectWithClassAndHash o) || !o.needsSqueakClass() : "object is missing class";
                assert obj.getSqueakHashInt() == chunk.getHash() : "object is missing hash";
                obj.fillin(chunk);
            }
        }
        assert objectIndex == numObjects;
    }

    private void fillInClassesFromCompactClassList() {
        image.smallFloatClass = lookupClassInCompactClassList(SqueakImageConstants.SMALL_FLOAT_TAG);
    }

    private ClassObject lookupClassInCompactClassList(final int compactIndex) {
        final int majorIndex = SqueakImageConstants.majorClassIndexOf(compactIndex);
        final int minorIndex = SqueakImageConstants.minorClassIndexOf(compactIndex);
        if (getChunk(hiddenRootsChunk.getWord(majorIndex)).asObject() instanceof final ArrayObject classTablePage) {
            return ArrayObjectReadNode.executeUncached(classTablePage, minorIndex) instanceof final ClassObject c ? c : null;
        } else {
            return null;
        }
    }

    /* Calculate odd bits (see Behavior>>instSpec). */
    public static int calculateObjectPadding(final int format) {
        if (16 <= format && format <= 31) {
            return format & 7; /* 8-bit indexable and compiled methods: three odd bits */
        } else if (format == 11) {
            return Integer.BYTES; /* 32-bit words with 1 word padding. */
        } else if (12 <= format && format <= 15) {
            // 16-bit words with 2, 4, or 6 bytes padding
            return (format & 3) * Short.BYTES; /* 16-bit indexable: two odd bits */
        } else if (10 <= format) {
            return format & 1; /* 1 word padding */
        } else {
            return 0;
        }
    }

    /**
     * Records at which positions of the image data objects start (one bit per word) and maps such
     * a position to the index of its object (the number of objects that start before it).
     */
    private static final class ObjectStarts {
        private long[] bits;
        /** Number of objects that start before the first word of each element of {@link #bits}. */
        private int[] ranks;

        private void initialize(final long dataSize) {
            final long numWords = dataSize / SqueakImageConstants.WORD_SIZE;
            final long numElements = (numWords + Long.SIZE - 1) / Long.SIZE;
            if (numElements > Integer.MAX_VALUE - 8) {
                throw SqueakException.create("Image is too large");
            }
            bits = new long[(int) numElements];
        }

        private void add(final long position) {
            final long word = position / SqueakImageConstants.WORD_SIZE;
            bits[(int) (word >>> 6)] |= 1L << word;
        }

        /** Answers the total number of objects. */
        private int finish() {
            ranks = new int[bits.length];
            long count = 0;
            for (int i = 0; i < bits.length; i++) {
                ranks[i] = (int) count;
                count += Long.bitCount(bits[i]);
            }
            if (count > Integer.MAX_VALUE - 8) {
                throw SqueakException.create("Image contains too many objects: " + count);
            }
            return (int) count;
        }

        /** Answers the index of the object that starts at the given position, or -1 if none does. */
        private int indexOf(final long position) {
            final long word = position >>> 3;
            final long element = word >>> 6;
            if ((position & 7) != 0 || element >= bits.length) {
                return -1;
            }
            final long elementBits = bits[(int) element];
            final long bit = 1L << word;
            if ((elementBits & bit) == 0) {
                return -1;
            }
            return ranks[(int) element] + Long.bitCount(elementBits & (bit - 1));
        }

        /** Answers the first position >= the given one at which an object starts, or -1. */
        private long next(final long position) {
            final long word = position / SqueakImageConstants.WORD_SIZE;
            int element = (int) (word >>> 6);
            if (element >= bits.length) {
                return -1;
            }
            long elementBits = bits[element] & -1L << word;
            while (elementBits == 0) {
                if (++element == bits.length) {
                    return -1;
                }
                elementBits = bits[element];
            }
            return ((long) element * Long.SIZE + Long.numberOfTrailingZeros(elementBits)) * SqueakImageConstants.WORD_SIZE;
        }
    }

    private static final class LongList {
        private long[] values = new long[64];
        private int size;

        private void add(final long value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size++] = value;
        }
    }
}
