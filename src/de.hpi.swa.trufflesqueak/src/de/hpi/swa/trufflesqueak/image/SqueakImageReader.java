/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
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
import java.nio.charset.StandardCharsets;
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

public final class SqueakImageReader {
    public SqueakImageChunk hiddenRootsChunk;

    public final AddressToChunkMap chunkMap = new AddressToChunkMap();

    /*
     * Boxed values that end up in object arrays (method literals, array storage, generic slots)
     * are shared while loading: images contain many equal small integers and floats.
     */
    private static final int BOXED_LONG_CACHE_LOW = -1024;
    private static final int BOXED_LONG_CACHE_HIGH = 16384;
    private final Long[] boxedLongCache = new Long[BOXED_LONG_CACHE_HIGH - BOXED_LONG_CACHE_LOW];
    private final HashMap<Double, Double> boxedDoubleCache = new HashMap<>();
    public final SqueakImageContext image;

    private int headerSize;
    private long specialObjectsPointer;

    private SqueakImageChunk freePageList;
    private SqueakImageChunk blockClosureChunk;
    private SqueakImageChunk fullBlockClosureChunk;
    private HashMap<String, SqueakImageChunk> classChunksByName;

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
        final long start = MiscUtils.currentTimeMillis();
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
                readImage(new MemorySegmentReader(segment, ByteOrder.LITTLE_ENDIAN));
            }
        } catch (final IOException e) {
            throw SqueakException.create("Failed to read Smalltalk image:", e.getMessage());
        }
        initObjects();
        if (LogUtils.IMAGE.isLoggable(Level.FINE)) {
            LogUtils.IMAGE.fine("Image loaded in " + (MiscUtils.currentTimeMillis() - start) + "ms.");
            LogUtils.IMAGE.fine("Image screen size is " + image.flags.getScreenWidth() + "x" + image.flags.getScreenHeight());
        }
        image.setHiddenRoots((ArrayObject) hiddenRootsChunk.asObject());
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
        return MemorySegment.ofArray(buffer.array());
    }

    private void readImage(final MemorySegmentReader segmentReader) {
        // Read header
        image.imageFormat = segmentReader.getInt();
        if (!ArrayUtils.contains(SqueakImageConstants.SUPPORTED_IMAGE_FORMATS, image.imageFormat)) {
            throw SqueakException.create(MiscUtils.format("Image format %s not supported. Please supply a compatible 64bit Spur image (%s).", image.imageFormat,
                            Arrays.toString(SqueakImageConstants.SUPPORTED_IMAGE_FORMATS)));
        }

        // Base header start
        headerSize = segmentReader.getInt();
        final long dataSize = segmentReader.getLong();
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
        // version of the image (written by Pharo), unused otherwise
        final short imageVersion = segmentReader.getShort();
        assert segmentReader.position() == 72 : "Wrong position";
        final long firstSegmentSize = segmentReader.getLong();
        // freeOldSpace
        segmentReader.getLong();

        image.flags.initialize(oldBaseAddress, headerFlags, snapshotScreenSize, maxExternalSemaphoreTableSize);
        image.flags.setImageVersion(Short.toUnsignedLong(imageVersion));

        segmentReader.skip(headerSize - segmentReader.position());
        assert segmentReader.position() == headerSize;

        // Read body
        long segmentEnd = headerSize + firstSegmentSize;
        long currentAddressSwizzle = oldBaseAddress;
        while (segmentReader.position() < segmentEnd) {
            while (segmentReader.position() < segmentEnd - SqueakImageConstants.IMAGE_BRIDGE_SIZE) {
                readObject(segmentReader, currentAddressSwizzle);
            }
            assert hiddenRootsChunk != null : "hiddenRootsChunk must be known from now on.";
            final long bridge = segmentReader.getLong();
            long bridgeSpan = 0;
            if ((bridge & SqueakImageConstants.SLOTS_MASK) != 0) {
                bridgeSpan = bridge & ~SqueakImageConstants.SLOTS_MASK;
            }
            final long nextSegmentSize = segmentReader.getLong();
            assert bridgeSpan >= 0 && nextSegmentSize >= 0 && segmentReader.position() == segmentEnd;
            if (nextSegmentSize == 0) {
                break;
            }
            segmentEnd += nextSegmentSize;
            currentAddressSwizzle += bridgeSpan * SqueakImageConstants.WORD_SIZE;
        }
        assert segmentReader.position() == headerSize + dataSize;
    }

    private void readObject(final MemorySegmentReader segmentReader, final long currentAddressSwizzle) {
        long pos = segmentReader.position() - headerSize;
        assert pos % SqueakImageConstants.WORD_SIZE == 0 : "every object must be 64-bit aligned: " + pos % SqueakImageConstants.WORD_SIZE;
        long headerWord = segmentReader.getLong();
        long numSlots = SqueakImageConstants.ObjectHeader.getNumSlots(headerWord);
        if (numSlots == SqueakImageConstants.OVERFLOW_SLOTS) {
            numSlots = headerWord & ~SqueakImageConstants.SLOTS_MASK;
            assert numSlots >= SqueakImageConstants.OVERFLOW_SLOTS;
            pos = segmentReader.position() - headerSize;
            headerWord = segmentReader.getLong();
            assert SqueakImageConstants.ObjectHeader.getNumSlots(headerWord) == SqueakImageConstants.OVERFLOW_SLOTS : "Objects with long header must have 255 in slot count";
        }
        final long size = numSlots;
        assert size >= 0 : "Negative object size";
        final int classIndex = SqueakImageConstants.ObjectHeader.getClassIndex(headerWord);
        final byte[] objectData;
        if (ignoreObjectData(headerWord, classIndex, size)) {
            /* Skip some hidden objects for performance reasons. */
            objectData = null;
            segmentReader.skip(size * SqueakImageConstants.WORD_SIZE);
        } else {
            final int format = SqueakImageConstants.ObjectHeader.getFormat(headerWord);
            objectData = nextObjectData(segmentReader, size, format);
        }
        final SqueakImageChunk chunk = new SqueakImageChunk(this, headerWord, objectData);
        if (hiddenRootsChunk == null && isHiddenObject(classIndex)) {
            if (freePageList == null) {
                assert classIndex == SqueakImageConstants.WORD_SIZE_CLASS_INDEX_PUN && size == SqueakImageConstants.NUM_FREE_LISTS;
                freePageList = chunk; /* First hidden object. */
            } else {
                assert classIndex == SqueakImageConstants.ARRAY_CLASS_INDEX_PUN &&
                                size == SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS + SqueakImageConstants.HIDDEN_ROOT_SLOTS : "hiddenRootsObj has unexpected size";
                hiddenRootsChunk = chunk; /* Second hidden object. */
            }
        }
        chunkMap.put(pos + currentAddressSwizzle, chunk);
    }

    private static byte[] nextObjectData(final MemorySegmentReader segmentReader, final long size, final int format) {
        if (size == 0) {
            segmentReader.skip(SqueakImageConstants.WORD_SIZE); // skip trailing alignment word
            return ArrayUtils.EMPTY_BYTE_ARRAY;
        }
        final long paddedObjectSize = size * SqueakImageConstants.WORD_SIZE;
        final int padding = calculateObjectPadding(format);
        final long objectDataSize = paddedObjectSize - padding;
        if (objectDataSize > Integer.MAX_VALUE) {
            throw SqueakException.create(MiscUtils.format("Image object at byte offset %s is too large (%s bytes). Maximum supported object payload size is %s bytes.",
                            segmentReader.position(), objectDataSize, Integer.MAX_VALUE));
        }
        final byte[] bytes = segmentReader.getBytes((int) objectDataSize);
        segmentReader.skip(padding);
        return bytes;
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
        return chunkMap.get(specialObjectsChunk.getWord(idx));
    }

    private void initializeClass(final SqueakImageChunk specialChunk, final int index, final ClassObject targetClass) {
        final SqueakImageChunk chunk = specialObjectChunk(specialChunk, index).getClassChunk();
        chunk.setObject(targetClass);
        targetClass.setSqueakClass(chunk.getSqueakClass());
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final NativeObject object) {
        final SqueakImageChunk chunk = specialObjectChunk(specialObjectsChunk, idx);
        object.initializeFrom(chunk);
        assert 15 < chunk.getFormat() && chunk.getFormat() <= 23 : "non-byte NativeObject in special objects array";
        object.setStorage(chunk.getBytes());
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final AbstractSqueakObjectWithClassAndHash object) {
        object.initializeFrom(specialObjectChunk(specialObjectsChunk, idx));
    }

    private void setPrebuiltObject(final SqueakImageChunk specialObjectsChunk, final int idx, final Object object) {
        specialObjectChunk(specialObjectsChunk, idx).setObject(object);
    }

    /**
     * Initialize a class that is known to the VM. Some images (e.g., Pharo) do not provide all of
     * these classes through the special objects array. In this case, find the class by name.
     */
    private SqueakImageChunk setPrebuiltClass(final SqueakImageChunk specialChunk, final int idx, final String className, final Supplier<AbstractSqueakObjectWithClassAndHash> supplier) {
        SqueakImageChunk chunk = idx < 0 ? null : specialObjectChunk(specialChunk, idx);
        if (chunk == null || chunk.isNil()) {
            chunk = findClassChunkByName(className);
        }
        if (chunk != null) {
            supplier.get().initializeFrom(chunk);
        }
        return chunk;
    }

    private SqueakImageChunk findClassChunkByName(final String className) {
        if (classChunksByName == null) {
            classChunksByName = new HashMap<>();
            for (int p = 0; p < SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS; p++) {
                final SqueakImageChunk classTablePage = chunkMap.get(hiddenRootsChunk.getWord(p));
                if (classTablePage == null || classTablePage.isNil()) {
                    break; /* End of classTable reached (pages are consecutive). */
                }
                for (int i = 0; i < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; i++) {
                    final SqueakImageChunk classChunk = chunkMap.get(classTablePage.getWord(i));
                    if (classChunk == null || classChunk.isNil() || classChunk.getFormat() != 1 || classChunk.getWordSize() <= CLASS_DESCRIPTION.INLINE_POINTERS + CLASS.NAME) {
                        continue;
                    }
                    final SqueakImageChunk nameChunk = getClassChunkAt(classChunk, CLASS_DESCRIPTION.INLINE_POINTERS + CLASS.NAME);
                    if (nameChunk != null && 16 <= nameChunk.getFormat() && nameChunk.getFormat() <= 23) {
                        classChunksByName.putIfAbsent(chunkBytesToString(nameChunk), classChunk);
                    }
                }
            }
        }
        return classChunksByName.get(className);
    }

    private static String chunkBytesToString(final SqueakImageChunk chunk) {
        return new String(chunk.getBytes(), StandardCharsets.ISO_8859_1);
    }

    /** Answer whether instances of the given class are closures, also for subclasses of the closure classes. */
    public boolean isClosureClassChunk(final SqueakImageChunk classChunk) {
        SqueakImageChunk current = classChunk;
        while (current != null) {
            if (current == blockClosureChunk || current == fullBlockClosureChunk) {
                return true;
            }
            current = getSuperclassChunk(current);
        }
        return false;
    }

    private void setOptionalPrebuiltObject(final SqueakImageChunk specialChunk, final int idx, final Supplier<AbstractSqueakObjectWithClassAndHash> supplier) {
        final SqueakImageChunk chunk = specialObjectChunk(specialChunk, idx);
        if (!chunk.isNil()) {
            supplier.get().initializeFrom(chunk);
        }
    }

    private void initPrebuiltConstant() {
        final SqueakImageChunk specialChunk = chunkMap.get(specialObjectsPointer);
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
        setPrebuiltClass(specialChunk, SPECIAL_OBJECT.CLASS_WIDE_STRING, "WideString", image::initializeWideStringClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_POINT, image.pointClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_LARGE_POSITIVE_INTEGER, image.largePositiveIntegerClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_MESSAGE, image.messageClass);
        setPrebuiltClass(specialChunk, SPECIAL_OBJECT.CLASS_COMPILED_METHOD, "CompiledMethod", () -> image.compiledMethodClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_SEMAPHORE, image.semaphoreClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_CHARACTER, image.characterClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_DOES_NOT_UNDERSTAND, image.doesNotUnderstand);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_CANNOT_RETURN, image.cannotReturn);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SPECIAL_SELECTORS, image.specialSelectors);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_MUST_BE_BOOLEAN, image.mustBeBooleanSelector);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_BYTE_ARRAY, image.byteArrayClass);
        setPrebuiltClass(specialChunk, SPECIAL_OBJECT.CLASS_PROCESS, "Process", () -> image.processClass);
        if (image.isPharo()) {
            /* Pharo uses these slots for Float32Array and Float64Array. */
            setPrebuiltClass(specialChunk, -1, "DoubleByteArray", image::initializeDoubleByteArrayClass);
            setPrebuiltClass(specialChunk, -1, "WordArray", image::initializeWordArrayClass);
            setPrebuiltClass(specialChunk, -1, "DoubleWordArray", image::initializeDoubleWordArrayClass);
        } else {
            setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_DOUBLE_BYTE_ARRAY, image::initializeDoubleByteArrayClass);
            setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_WORD_ARRAY, image::initializeWordArrayClass);
            setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_DOUBLE_WORD_ARRAY, image::initializeDoubleWordArrayClass);
        }
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_CANNOT_INTERPRET, image.cannotInterpretSelector);
        blockClosureChunk = setPrebuiltClass(specialChunk, SPECIAL_OBJECT.CLASS_BLOCK_CLOSURE, "BlockClosure", () -> image.blockClosureClass);
        fullBlockClosureChunk = setPrebuiltClass(specialChunk, SPECIAL_OBJECT.CLASS_FULL_BLOCK_CLOSURE, "FullBlockClosure", image::initializeFullBlockClosureClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_LARGE_NEGATIVE_INTEGER, image.largeNegativeIntegerClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_ADDRESS, image::initializeExternalAddressClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_STRUCTURE, image::initializeExternalStructureClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_DATA, image::initializeExternalDataClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_FUNCTION, image::initializeExternalFunctionClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_EXTERNAL_LIBRARY, image::initializeExternalLibraryClass);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_ABOUT_TO_RETURN, image.aboutToReturnSelector);
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_RUN_WITHIN, image.runWithInSelector);
        if (specialChunk.getWordSize() > SPECIAL_OBJECT.SELECTOR_ATTEMPT_TO_ASSIGN && !specialObjectChunk(specialChunk, SPECIAL_OBJECT.SELECTOR_ATTEMPT_TO_ASSIGN).isNil()) {
            setPrebuiltObject(specialChunk, SPECIAL_OBJECT.SELECTOR_ATTEMPT_TO_ASSIGN, image.attemptToAssignSelector);
        }
        setPrebuiltObject(specialChunk, SPECIAL_OBJECT.PRIM_ERR_TABLE_INDEX, image.primitiveErrorTable);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_ALIEN, image::initializeAlienClass);
        setOptionalPrebuiltObject(specialChunk, SPECIAL_OBJECT.CLASS_UNSAFE_ALIEN, image::initializeUnsafeAlienClass);

        image.specialObjectsArray.setSqueakClass(specialChunk.getSqueakClass());
    }

    private void fillInSpecialObjects() {
        /*
         * Must happen after all classes are known because the special objects array may contain
         * classes that are not prebuilt (e.g., Float32Array in Pharo).
         */
        final SqueakImageChunk specialChunk = chunkMap.get(specialObjectsPointer);
        image.specialObjectsArray.fillin(specialChunk);
        image.specialSelectors.fillin(specialChunk.getChunk(SPECIAL_OBJECT.SPECIAL_SELECTORS));
    }

    private void initObjects() {
        detectPharo();
        initPrebuiltConstant();
        fillInClassObjects();
        fillInSpecialObjects();
        fillInObjects();
        fillInClassesFromCompactClassList();
    }

    /**
     * Pharo classes store a layout object (e.g., an instance of FixedLayout) in the slot in which
     * Squeak and Cuis classes store an array of instance variable names. This works on chunk level
     * and thus before any object is materialized, which is needed because the method trailer
     * differs in Pharo images.
     */
    private void detectPharo() {
        final SqueakImageChunk sqArray = chunkMap.get(specialObjectsPointer).getClassChunk();
        final SqueakImageChunk layoutChunk = getClassChunkAt(sqArray, CLASS_DESCRIPTION.INSTANCE_VARIABLES);
        if (layoutChunk == null) {
            return;
        }
        final SqueakImageChunk layoutClassChunk = layoutChunk.getClassChunk();
        if (layoutClassChunk == null || layoutClassChunk.getWordSize() <= CLASS_DESCRIPTION.INLINE_POINTERS + CLASS.NAME) {
            return;
        }
        final SqueakImageChunk nameChunk = getClassChunkAt(layoutClassChunk, CLASS_DESCRIPTION.INLINE_POINTERS + CLASS.NAME);
        if (nameChunk != null && chunkBytesToString(nameChunk).endsWith("Layout")) {
            image.setPharo();
        }
    }

    /**
     * Fill in classes and ensure instances of Behavior and its subclasses use {@link ClassObject}.
     */
    private void fillInClassObjects() {
        /*
         * Locate Metaclass and its superclasses on chunk level (Metaclass is the class of the class
         * of the class of the specialObjectsArray), which works before any object is materialized.
         */
        final SqueakImageChunk specialObjectsChunk = chunkMap.get(specialObjectsPointer);
        final SqueakImageChunk sqArray = specialObjectsChunk.getClassChunk();
        final SqueakImageChunk sqArrayClass = sqArray.getClassChunk();
        final SqueakImageChunk sqMetaclass = sqArrayClass.getClassChunk();
        final SqueakImageChunk sqClassDescription = getSuperclassChunk(sqMetaclass);
        final SqueakImageChunk sqBehavior = getSuperclassChunk(sqClassDescription);

        final List<SqueakImageChunk> metaclassChunks = new ArrayList<>();

        /* Pass 1: Instantiate ClassObjects for all metaclasses and their sole instance (thisClass). */
        for (int p = 0; p < SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS; p++) {
            final SqueakImageChunk classTablePage = chunkMap.get(hiddenRootsChunk.getWord(p));
            if (classTablePage == null || classTablePage.isNil()) {
                break; /* End of classTable reached (pages are consecutive). */
            }
            for (int i = 0; i < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; i++) {
                final long potentialClassPtr = classTablePage.getWord(i);
                assert potentialClassPtr != 0;
                final SqueakImageChunk classChunk = chunkMap.get(potentialClassPtr);
                if (classChunk == null || classChunk.isNil()) {
                    continue;
                }

                if (isMetaclassChunk(classChunk, sqMetaclass)) {
                    metaclassChunks.add(classChunk);
                    assert classChunk.getWordSize() >= METACLASS.INST_SIZE;
                    final ClassObject metaClassObject = classChunk.asClassObject();
                    assert metaClassObject != null;
                    metaClassObject.setInstancesAreClasses();
                    final SqueakImageChunk classInstance = getThisClassChunk(classChunk);
                    classInstance.asClassObject();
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
        while (current != null && !current.isNil()) {
            if (current == sqMetaclass) {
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
        final long pointer = classChunk.getWord(index);
        final SqueakImageChunk chunk = chunkMap.get(pointer);
        return chunk == null || chunk.isNil() ? null : chunk;
    }

    private void fillInObjects() {
        for (final SqueakImageChunk chunk : chunkMap.getChunks()) {
            if (chunk == null) {
                continue;
            }
            final Object chunkObject = chunk.asObject();
            if (chunkObject instanceof final AbstractSqueakObjectWithHash obj) {
                assert !(obj instanceof final AbstractSqueakObjectWithClassAndHash o) || !o.needsSqueakClass() : "object is missing class";
                assert obj.getSqueakHashInt() == chunk.getHash() : "object is missing hash";
                obj.fillin(chunk);
            }
        }
    }

    private void fillInClassesFromCompactClassList() {
        image.smallFloatClass = lookupClassInCompactClassList(SqueakImageConstants.SMALL_FLOAT_TAG);
    }

    private ClassObject lookupClassInCompactClassList(final int compactIndex) {
        final int majorIndex = SqueakImageConstants.majorClassIndexOf(compactIndex);
        final int minorIndex = SqueakImageConstants.minorClassIndexOf(compactIndex);
        final ArrayObject classTablePage = (ArrayObject) chunkMap.get(hiddenRootsChunk.getWord(majorIndex)).asObject();
        final Object result = ArrayObjectReadNode.executeUncached(classTablePage, minorIndex);
        return result instanceof final ClassObject c ? c : null;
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

    public static class AddressToChunkMap {
        private static final int INITIAL_CAPACITY = 1_000_000;
        private static final float THRESHOLD_PERCENTAGE = 0.75f;
        private static final float RESIZE_FACTOR = 1.5f;
        private static final int COLLISION_OFFSET = 31;

        private int capacity = INITIAL_CAPACITY;
        private int threshold = (int) (capacity * THRESHOLD_PERCENTAGE);
        private long[] addresses = new long[capacity];
        private SqueakImageChunk[] chunks = new SqueakImageChunk[capacity];
        private int size;

        public void put(final long address, final SqueakImageChunk chunk) {
            if (size > threshold) {
                resize();
            }
            int slot = getSlot(address);
            while (true) {
                if (chunks[slot] == null) {
                    addresses[slot] = address;
                    chunks[slot] = chunk;
                    size++;
                    return;
                }
                slot = (slot + COLLISION_OFFSET) % capacity;
            }
        }

        public SqueakImageChunk get(final long address) {
            int slot = getSlot(address);
            while (true) {
                assert chunks[slot] != null;
                if (addresses[slot] == address) {
                    return chunks[slot];
                }
                slot = (slot + COLLISION_OFFSET) % capacity;
            }
        }

        private int getSlot(final long address) {
            /* Object addresses are word-aligned, so discard the alignment bits before hashing. */
            return (int) ((address >>> SqueakImageConstants.NUM_TAG_BITS) % capacity);
        }

        private SqueakImageChunk[] getChunks() {
            return chunks;
        }

        private void resize() {
            capacity = (int) (capacity * RESIZE_FACTOR);
            threshold = (int) (capacity * THRESHOLD_PERCENTAGE);
            LogUtils.READER.log(Level.FINE, "Resizing chunk map to {0}", capacity);
            final long[] oldAddresses = addresses;
            final SqueakImageChunk[] oldChunks = chunks;
            addresses = new long[capacity];
            chunks = new SqueakImageChunk[capacity];
            size = 0;
            for (int i = 0; i < oldChunks.length; i++) {
                final SqueakImageChunk chunk = oldChunks[i];
                if (chunk != null) {
                    put(oldAddresses[i], chunk);
                }
            }
        }
    }
}
