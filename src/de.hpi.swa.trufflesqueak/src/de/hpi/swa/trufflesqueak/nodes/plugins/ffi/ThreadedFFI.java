/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins.ffi;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.logging.Level;

import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.IndirectCallNode;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.interop.LookupMethodByStringNode;
import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.ExecuteTopLevelContextNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectToObjectArrayCopyNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode.TryPrimitiveNaryNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.OS;

/**
 * Support for the foreign function interface of Pharo ("ThreadedFFI"), which is implemented on top
 * of libffi in the Pharo VM. This implementation is based on the Foreign Function &amp; Memory API.
 *
 * <p>
 * The image refers to types and function definitions through handles (addresses stored in
 * ExternalAddress objects). Here, these handles are identifiers that are resolved through tables.
 * </p>
 *
 * <p>
 * Objects on the Java heap cannot be passed to native code by address. An object that is pinned or
 * passed to a function therefore gets a copy in native memory, which lives as long as the object.
 * The address of a pinned object (see primitiveGetAddressOfOOP) is the address of this copy. The
 * contents of the object are copied to its native copy before a call that it is passed to and
 * copied back afterwards. Outside of such calls, reads and writes of the image through the address
 * are redirected to the object.
 * </p>
 */
@SuppressWarnings("restricted")
public final class ThreadedFFI {
    private static final long POINTER_SIZE = ValueLayout.ADDRESS.byteSize();

    /** All native memory, used to access memory through raw addresses. */
    private static final MemorySegment NATIVE_MEMORY = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);

    /* Instance variables of TFCallback (see primitiveRegisterCallback). */
    public static final int CALLBACK_DATA_INDEX = 1;
    public static final int CALLBACK_PARAMETER_HANDLERS_INDEX = 2;
    public static final int CALLBACK_RETURN_TYPE_HANDLER_INDEX = 3;

    private static final long TYPE_HANDLE_BASE = 0x5000_0000_0000_0000L;
    private static final long DEFINITION_HANDLE_BASE = 0x5100_0000_0000_0000L;
    /* A fragment of the name of a bundled library, followed by the file names of its dependencies in load order. */
    private static final String[][] BUNDLED_DEPENDENCIES = {
                    {"png16", "libz.so.1", "zlib1.dll"},
                    {"cairo", "libz.so.1", "zlib1.dll", "libpng16.so.16", "libpng16.16.dylib", "libpng16.dll", "libfreetype.so.6", "libfreetype.6.dylib", "libfreetype-6.dll", "libpixman-1.so.0",
                                    "libpixman-1.0.dylib", "libpixman-1-0.dll"},
    };

    private static final long WORKER_TASK_HANDLE_BASE = 0x5400_0000_0000_0000L;
    private static final long HANDLE_ALIGNMENT = 16;
    private static final long VM_SYMBOL_HANDLE = 0x5300_0000_0000_0000L;
    private static final String AVAILABILITY_PROBE_SYMBOL = "primitiveLoadSymbolFromModule";

    /* Type codes (see TFBasicType class>>initializeTypes). */
    private static final int TYPE_VOID = 1;
    private static final int TYPE_FLOAT = 2;
    private static final int TYPE_DOUBLE = 3;
    private static final int TYPE_UINT8 = 4;
    private static final int TYPE_UINT16 = 5;
    private static final int TYPE_UINT32 = 6;
    private static final int TYPE_UINT64 = 7;
    private static final int TYPE_SINT8 = 8;
    private static final int TYPE_SINT16 = 9;
    private static final int TYPE_SINT32 = 10;
    private static final int TYPE_SINT64 = 11;
    private static final int TYPE_POINTER = 12;
    private static final int TYPE_UCHAR = 13;
    private static final int TYPE_SCHAR = 14;
    private static final int TYPE_USHORT = 15;
    private static final int TYPE_SSHORT = 16;
    private static final int TYPE_UINT = 17;
    private static final int TYPE_SINT = 18;
    private static final int TYPE_ULONG = 19;
    private static final int TYPE_SLONG = 20;
    private static final int MAX_BASIC_TYPE = TYPE_SLONG;

    /* Typed memory access (see primitives 600-659 of the Pharo VM). */
    public static final int ACCESS_BOOLEAN8 = 0;
    public static final int ACCESS_UINT8 = 1;
    public static final int ACCESS_INT8 = 2;
    public static final int ACCESS_UINT16 = 3;
    public static final int ACCESS_INT16 = 4;
    public static final int ACCESS_UINT32 = 5;
    public static final int ACCESS_INT32 = 6;
    public static final int ACCESS_UINT64 = 7;
    public static final int ACCESS_INT64 = 8;
    public static final int ACCESS_POINTER = 9;
    public static final int ACCESS_CHAR8 = 10;
    public static final int ACCESS_CHAR16 = 11;
    public static final int ACCESS_CHAR32 = 12;
    public static final int ACCESS_FLOAT32 = 13;
    public static final int ACCESS_FLOAT64 = 14;
    public static final int NUM_ACCESS_TYPES = 15;

    private static final long[] ACCESS_SIZES = {1, 1, 1, 2, 2, 4, 4, 8, 8, POINTER_SIZE, 1, 2, 4, 4, 8};

    public enum Kind {
        VOID,
        FLOAT,
        DOUBLE,
        UINT8,
        UINT16,
        UINT32,
        UINT64,
        SINT8,
        SINT16,
        SINT32,
        SINT64,
        POINTER,
        STRUCT
    }

    /** Description of a C type. */
    public static final class Type {
        private final Kind kind;
        private final MemoryLayout layout;
        private final long[] memberOffsets;

        private Type(final Kind kind, final MemoryLayout layout, final long[] memberOffsets) {
            this.kind = kind;
            this.layout = layout;
            this.memberOffsets = memberOffsets;
        }

        public Kind getKind() {
            return kind;
        }

        public long getByteSize() {
            return layout == null ? 0 : layout.byteSize();
        }

        public long[] getMemberOffsets() {
            return memberOffsets;
        }
    }

    /** Description of a C function signature with its downcall handle. */
    public static final class FunctionDefinition {
        private final Type returnType;
        private final Type[] parameterTypes;
        private final MethodHandle downcallHandle;

        private FunctionDefinition(final Type returnType, final Type[] parameterTypes, final MethodHandle downcallHandle) {
            this.returnType = returnType;
            this.parameterTypes = parameterTypes;
            this.downcallHandle = downcallHandle;
        }

        public int getNumParameters() {
            return parameterTypes.length;
        }
    }

    private final SqueakImageContext image;
    private final Linker linker = Linker.nativeLinker();
    private final Type[] basicTypes = new Type[MAX_BASIC_TYPE + 1];
    private final HashMap<Long, Type> structTypes = new HashMap<>();
    private final HashMap<Long, FunctionDefinition> definitions = new HashMap<>();
    private final HashMap<String, Optional<SymbolLookup>> libraries = new HashMap<>();
    private final WeakHashMap<NativeObject, Long> pinnedObjectAddresses = new WeakHashMap<>();
    private final TreeMap<Long, WeakReference<NativeObject>> pinnedObjects = new TreeMap<>();
    /** The native memory of objects that were passed to C code (see {@link #copyToNative}). */
    private final WeakHashMap<NativeObject, MemorySegment> nativeCopies = new WeakHashMap<>();
    /** The objects that were passed to the functions that are running at the moment. */
    private final ArrayList<CopiedObject> activeCopies = new ArrayList<>();
    private final HashMap<Long, Callback> callbacks = new HashMap<>();
    private final HashMap<Long, Object> workerResults = new HashMap<>();
    private long nextWorkerTaskHandle = WORKER_TASK_HANDLE_BASE;
    private MethodHandle getSurfaceFormatHandle;
    private MethodHandle lockSurfaceHandle;
    private MethodHandle unlockSurfaceHandle;
    private long nextStructHandle = TYPE_HANDLE_BASE + (MAX_BASIC_TYPE + 1) * HANDLE_ALIGNMENT;
    private long nextDefinitionHandle = DEFINITION_HANDLE_BASE;
    private MethodHandle mallocHandle;
    private MethodHandle freeHandle;
    private MethodHandle getenvHandle;

    public ThreadedFFI(final SqueakImageContext image) {
        this.image = image;
        final boolean longIs64Bit = !OS.isWindows();
        basicTypes[TYPE_VOID] = new Type(Kind.VOID, null, null);
        basicTypes[TYPE_FLOAT] = new Type(Kind.FLOAT, ValueLayout.JAVA_FLOAT, null);
        basicTypes[TYPE_DOUBLE] = new Type(Kind.DOUBLE, ValueLayout.JAVA_DOUBLE, null);
        basicTypes[TYPE_UINT8] = new Type(Kind.UINT8, ValueLayout.JAVA_BYTE, null);
        basicTypes[TYPE_UINT16] = new Type(Kind.UINT16, ValueLayout.JAVA_SHORT, null);
        basicTypes[TYPE_UINT32] = new Type(Kind.UINT32, ValueLayout.JAVA_INT, null);
        basicTypes[TYPE_UINT64] = new Type(Kind.UINT64, ValueLayout.JAVA_LONG, null);
        basicTypes[TYPE_SINT8] = new Type(Kind.SINT8, ValueLayout.JAVA_BYTE, null);
        basicTypes[TYPE_SINT16] = new Type(Kind.SINT16, ValueLayout.JAVA_SHORT, null);
        basicTypes[TYPE_SINT32] = new Type(Kind.SINT32, ValueLayout.JAVA_INT, null);
        basicTypes[TYPE_SINT64] = new Type(Kind.SINT64, ValueLayout.JAVA_LONG, null);
        basicTypes[TYPE_POINTER] = new Type(Kind.POINTER, ValueLayout.ADDRESS, null);
        basicTypes[TYPE_UCHAR] = basicTypes[TYPE_UINT8];
        basicTypes[TYPE_SCHAR] = basicTypes[TYPE_SINT8];
        basicTypes[TYPE_USHORT] = basicTypes[TYPE_UINT16];
        basicTypes[TYPE_SSHORT] = basicTypes[TYPE_SINT16];
        basicTypes[TYPE_UINT] = basicTypes[TYPE_UINT32];
        basicTypes[TYPE_SINT] = basicTypes[TYPE_SINT32];
        basicTypes[TYPE_ULONG] = longIs64Bit ? basicTypes[TYPE_UINT64] : basicTypes[TYPE_UINT32];
        basicTypes[TYPE_SLONG] = longIs64Bit ? basicTypes[TYPE_SINT64] : basicTypes[TYPE_SINT32];
    }

    /*
     * ExternalAddress objects
     */

    public boolean isExternalAddress(final Object object) {
        if (object instanceof final NativeObject nativeObject && nativeObject.isByteType() && nativeObject.getByteLength() == POINTER_SIZE) {
            final AbstractSqueakObject externalAddressClass = image.getExternalAddressClass();
            ClassObject current = nativeObject.getSqueakClass();
            while (current != null) {
                if (current == externalAddressClass) {
                    return true;
                }
                current = current.getSuperclassOrNull();
            }
        }
        return false;
    }

    public static long readAddress(final NativeObject externalAddress) {
        return readAddress(externalAddress.getByteStorage());
    }

    public static long readAddress(final byte[] bytes) {
        return (long) ValueLayout.JAVA_LONG_UNALIGNED.varHandle().get(MemorySegment.ofArray(bytes), 0L);
    }

    public static void writeAddress(final NativeObject externalAddress, final long address) {
        ValueLayout.JAVA_LONG_UNALIGNED.varHandle().set(MemorySegment.ofArray(externalAddress.getByteStorage()), 0L, address);
    }

    public long readAddressOrFail(final Object object) {
        if (isExternalAddress(object)) {
            return readAddress((NativeObject) object);
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    public NativeObject newExternalAddress(final long address) {
        if (!(image.getExternalAddressClass() instanceof final ClassObject externalAddressClass)) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
        final NativeObject externalAddress = NativeObject.newNativeBytes(externalAddressClass, (int) POINTER_SIZE);
        writeAddress(externalAddress, address);
        return externalAddress;
    }

    /*
     * Native memory
     */

    public long allocate(final long byteSize) {
        try {
            if (mallocHandle == null) {
                mallocHandle = linker.downcallHandle(linker.defaultLookup().find("malloc").orElseThrow(), FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
            }
            return (long) mallocHandle.invokeExact(byteSize);
        } catch (final Throwable e) {
            throw failWith(e);
        }
    }

    public void free(final long address) {
        try {
            if (freeHandle == null) {
                freeHandle = linker.downcallHandle(linker.defaultLookup().find("free").orElseThrow(), FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG));
            }
            freeHandle.invokeExact(address);
        } catch (final Throwable e) {
            throw failWith(e);
        }
    }

    /** Answers the value of an environment variable as seen by the C library, or null. */
    public String getenvOrNull(final String name) {
        try (Arena arena = Arena.ofConfined()) {
            if (getenvHandle == null) {
                getenvHandle = linker.downcallHandle(linker.defaultLookup().find("getenv").orElseThrow(), FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            }
            final MemorySegment result = (MemorySegment) getenvHandle.invokeExact(arena.allocateFrom(name));
            return result.address() == 0 ? null : result.reinterpret(Long.MAX_VALUE).getString(0);
        } catch (final Throwable e) {
            return null;
        }
    }

    /** The entry of the pinned object whose native copy includes the address, null if none. */
    private Map.Entry<Long, WeakReference<NativeObject>> pinnedObjectEntryAt(final long address) {
        final Map.Entry<Long, WeakReference<NativeObject>> entry = pinnedObjects.floorEntry(address);
        final NativeObject object = entry == null ? null : entry.getValue().get();
        if (object == null) {
            return null;
        }
        final MemorySegment nativeCopy = nativeCopies.get(object);
        if (nativeCopy == null || nativeCopy.address() != entry.getKey() || address - entry.getKey() >= nativeCopy.byteSize()) {
            return null;
        }
        return entry;
    }

    private boolean isPassedToActiveCall(final long nativeCopyAddress) {
        for (final CopiedObject copiedObject : activeCopies) {
            if (copiedObject.nativeCopy.address() == nativeCopyAddress) {
                return true;
            }
        }
        return false;
    }

    /** A view on memory at an address: native memory or the storage of a pinned object. */
    private MemorySegment segmentAt(final long address, final long byteSize) {
        if (address == 0) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        final Map.Entry<Long, WeakReference<NativeObject>> entry = pinnedObjectEntryAt(address);
        if (entry != null && !isPassedToActiveCall(entry.getKey())) {
            /*
             * The object has the current contents. Its native copy is only current while a function
             * runs that the object was passed to (e.g., when a callback of this function accesses it).
             */
            final MemorySegment segment = storageSegment(entry.getValue().get());
            final long offset = address - entry.getKey();
            if (offset + byteSize > segment.byteSize()) {
                throw PrimitiveFailed.BAD_INDEX;
            }
            return segment.asSlice(offset, byteSize);
        } else {
            return NATIVE_MEMORY.asSlice(address, byteSize);
        }
    }

    private static MemorySegment storageSegment(final NativeObject object) {
        if (object.isByteType()) {
            return MemorySegment.ofArray(object.getByteStorage());
        } else if (object.isIntType()) {
            return MemorySegment.ofArray(object.getIntStorage());
        } else if (object.isShortType()) {
            return MemorySegment.ofArray(object.getShortStorage());
        } else if (object.isLongType()) {
            return MemorySegment.ofArray(object.getLongStorage());
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    /** A view on the memory denoted by a bytes object or by the address in an ExternalAddress. */
    public MemorySegment segmentOf(final Object bytesOrExternalAddress, final long offset, final long byteSize) {
        if (offset < 0 || byteSize < 0) {
            throw PrimitiveFailed.BAD_INDEX;
        }
        if (isExternalAddress(bytesOrExternalAddress)) {
            return segmentAt(readAddress((NativeObject) bytesOrExternalAddress) + offset, byteSize);
        } else if (bytesOrExternalAddress instanceof final NativeObject object && object.isByteType()) {
            if (offset + byteSize > object.getByteLength()) {
                throw PrimitiveFailed.BAD_INDEX;
            }
            return MemorySegment.ofArray(object.getByteStorage()).asSlice(offset, byteSize);
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    public void copy(final Object from, final Object to, final long byteSize) {
        MemorySegment.copy(segmentOf(from, 0, byteSize), 0, segmentOf(to, 0, byteSize), 0, byteSize);
    }

    /*
     * Pinned objects
     */

    public boolean isPinned(final Object object) {
        return object instanceof final NativeObject nativeObject && pinnedObjectAddresses.containsKey(nativeObject);
    }

    public boolean setPinned(final Object object, final boolean pinned) {
        if (!(object instanceof final NativeObject nativeObject)) {
            /* Objects never move, but only the contents of non-pointer objects can be exposed. */
            return false;
        }
        final boolean wasPinned = pinnedObjectAddresses.containsKey(nativeObject);
        if (pinned && !wasPinned) {
            /* The address of a pinned object is the address of its native copy. */
            final long address = ensureNativeCopy(nativeObject, storageSegment(nativeObject)).address();
            pinnedObjectAddresses.put(nativeObject, address);
            pinnedObjects.put(address, new WeakReference<>(nativeObject));
            if (pinnedObjects.size() % 1024 == 0) {
                pinnedObjects.values().removeIf(reference -> reference.get() == null);
            }
        } else if (!pinned && wasPinned) {
            pinnedObjects.remove(pinnedObjectAddresses.remove(nativeObject));
        }
        return wasPinned;
    }

    public long addressOfPinnedObject(final Object object) {
        if (object instanceof final NativeObject nativeObject) {
            final Long address = pinnedObjectAddresses.get(nativeObject);
            if (address != null) {
                return address;
            }
        }
        throw PrimitiveFailed.GENERIC_ERROR;
    }

    public Object pinnedObjectAt(final long address) {
        final WeakReference<NativeObject> reference = pinnedObjects.get(address);
        final NativeObject object = reference == null ? null : reference.get();
        if (object == null) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
        return object;
    }

    /*
     * Symbols
     */

    public long loadSymbol(final String symbolName, final String moduleNameOrNull) {
        final Optional<MemorySegment> symbol;
        try {
            if (moduleNameOrNull == null && AVAILABILITY_PROBE_SYMBOL.equals(symbolName)) {
                /* The image checks whether this backend is available by looking up a primitive of the VM (see TFFIBackend>>isAvailable). */
                return VM_SYMBOL_HANDLE;
            }
            if (moduleNameOrNull == null) {
                symbol = linker.defaultLookup().find(symbolName);
            } else {
                /* Loading a library can add its dependencies to the table. */
                Optional<SymbolLookup> library = libraries.get(moduleNameOrNull);
                if (library == null) {
                    library = loadLibrary(moduleNameOrNull);
                    libraries.put(moduleNameOrNull, library);
                }
                symbol = library.isPresent() ? library.get().find(symbolName) : Optional.empty();
            }
        } catch (final Throwable e) {
            throw failWith(e);
        }
        if (symbol.isEmpty()) {
            throw PrimitiveFailed.andTransferToInterpreter(de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ERROR_TABLE.NOT_FOUND.ordinal());
        }
        final long address = symbol.get().address();
        LogUtils.FFI.fine(() -> "Symbol " + symbolName + " in " + moduleNameOrNull + " is at 0x" + Long.toHexString(address));
        return address;
    }

    private Optional<SymbolLookup> loadLibrary(final String name) {
        for (final String candidate : libraryNameCandidates(name)) {
            try {
                loadBundledDependencies(candidate);
                return Optional.of(SymbolLookup.libraryLookup(candidate, Arena.global()));
            } catch (final IllegalArgumentException e) {
                /* Try the next candidate. */
            }
        }
        LogUtils.PRIMITIVES.fine(() -> "Unable to load library " + name);
        return Optional.empty();
    }

    /**
     * The libraries that are bundled with TruffleSqueak for Pharo images (taken from the Pharo VM)
     * depend on each other, but the dynamic linker does not look for dependencies in the directory
     * of a library. Load the bundled dependencies of a bundled library first, so that the linker
     * finds them among the loaded libraries.
     */
    private void loadBundledDependencies(final String libraryPath) {
        final java.io.File library = new java.io.File(libraryPath);
        final java.io.File directory = library.getParentFile();
        if (directory == null || !directory.equals(bundledLibraryDirectory()) || !library.isFile()) {
            return;
        }
        for (final String[] entry : BUNDLED_DEPENDENCIES) {
            if (library.getName().contains(entry[0])) {
                for (int i = 1; i < entry.length; i++) {
                    final java.io.File dependency = new java.io.File(directory, entry[i]);
                    if (dependency.isFile() && libraries.putIfAbsent(dependency.getPath(), Optional.empty()) == null) {
                        try {
                            libraries.put(dependency.getPath(), Optional.of(SymbolLookup.libraryLookup(dependency.getPath(), Arena.global())));
                        } catch (final IllegalArgumentException e) {
                            LogUtils.FFI.fine(() -> "Unable to load bundled library " + dependency);
                        }
                    }
                }
            }
        }
    }

    private java.io.File bundledLibraryDirectory() {
        if (image.getLanguage().getTruffleLanguageHome() == null) {
            return null;
        }
        return new java.io.File(image.getLibraryPath().getAbsoluteFile().getPath());
    }

    private List<String> libraryNameCandidates(final String name) {
        final List<String> candidates = new ArrayList<>();
        if (name.indexOf('/') < 0 && name.indexOf('\\') < 0) {
            /* Prefer a library that is bundled with TruffleSqueak. */
            final java.io.File bundledLibraryDirectory = bundledLibraryDirectory();
            final java.io.File bundledLibrary = bundledLibraryDirectory == null ? null : new java.io.File(bundledLibraryDirectory, name);
            if (bundledLibrary != null && bundledLibrary.isFile()) {
                candidates.add(bundledLibrary.getPath());
            }
        }
        candidates.add(name);
        if (name.indexOf('/') < 0 && name.indexOf('\\') < 0) {
            /* Also look next to the image. */
            final java.io.File imageDirectory = new java.io.File(image.getImagePath()).getAbsoluteFile().getParentFile();
            if (imageDirectory != null) {
                candidates.add(new java.io.File(imageDirectory, name).getPath());
            }
            final String mapped = System.mapLibraryName(name);
            if (!mapped.equals(name) && !name.contains(".")) {
                candidates.add(mapped);
            }
        }
        return candidates;
    }

    /*
     * Types
     */

    public static long basicTypeHandle(final long typeCode) {
        if (typeCode < TYPE_VOID || typeCode > MAX_BASIC_TYPE) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        return TYPE_HANDLE_BASE + typeCode * HANDLE_ALIGNMENT;
    }

    public Type typeForHandle(final long handle) {
        final long index = (handle - TYPE_HANDLE_BASE) / HANDLE_ALIGNMENT;
        final Type type;
        if (handle >= TYPE_HANDLE_BASE && index <= MAX_BASIC_TYPE) {
            type = basicTypes[(int) index];
        } else {
            type = structTypes.get(handle);
        }
        if (type == null) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        return type;
    }

    public long defineStructType(final Type[] members) {
        final long[] offsets = new long[members.length];
        final List<MemoryLayout> elements = new ArrayList<>();
        long offset = 0;
        long maxAlignment = 1;
        for (int i = 0; i < members.length; i++) {
            final MemoryLayout memberLayout = members[i].layout;
            if (memberLayout == null) {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            final long alignment = memberLayout.byteAlignment();
            maxAlignment = Math.max(maxAlignment, alignment);
            final long alignedOffset = offset + alignment - 1 & -alignment;
            if (alignedOffset > offset) {
                elements.add(MemoryLayout.paddingLayout(alignedOffset - offset));
            }
            offsets[i] = alignedOffset;
            elements.add(memberLayout);
            offset = alignedOffset + memberLayout.byteSize();
        }
        final long size = offset + maxAlignment - 1 & -maxAlignment;
        if (size > offset) {
            elements.add(MemoryLayout.paddingLayout(size - offset));
        }
        final long handle = nextStructHandle;
        nextStructHandle += HANDLE_ALIGNMENT;
        structTypes.put(handle, new Type(Kind.STRUCT, MemoryLayout.structLayout(elements.toArray(new MemoryLayout[0])), offsets));
        return handle;
    }

    public void freeStructType(final long handle) {
        if (structTypes.remove(handle) == null) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    /*
     * Function definitions
     */

    public long defineFunction(final Type[] parameterTypes, final Type returnType, final int numFixedArgumentsOrNegative) {
        final MemoryLayout[] parameterLayouts = new MemoryLayout[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            if (parameterTypes[i].layout == null) {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            parameterLayouts[i] = parameterTypes[i].layout;
        }
        final FunctionDescriptor descriptor = returnType.layout == null ? FunctionDescriptor.ofVoid(parameterLayouts) : FunctionDescriptor.of(returnType.layout, parameterLayouts);
        final MethodHandle downcallHandle;
        try {
            if (numFixedArgumentsOrNegative >= 0 && numFixedArgumentsOrNegative < parameterTypes.length) {
                downcallHandle = linker.downcallHandle(descriptor, Linker.Option.firstVariadicArg(numFixedArgumentsOrNegative));
            } else {
                downcallHandle = linker.downcallHandle(descriptor);
            }
        } catch (final Throwable e) {
            throw failWith(e);
        }
        final long handle = nextDefinitionHandle;
        nextDefinitionHandle += HANDLE_ALIGNMENT;
        definitions.put(handle, new FunctionDefinition(returnType, parameterTypes, downcallHandle));
        return handle;
    }

    public FunctionDefinition definitionForHandle(final long handle) {
        final FunctionDefinition definition = definitions.get(handle);
        if (definition == null) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        return definition;
    }

    public void freeDefinition(final long handle) {
        if (definitions.remove(handle) == null) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    /*
     * Calls
     */

    /** Contents of an object that were copied to native memory for the duration of a call. */
    private record CopiedObject(MemorySegment objectStorage, MemorySegment nativeCopy) {
    }

    public Object call(final long functionAddress, final FunctionDefinition definition, final Object[] arguments, final Object receiver) {
        if (functionAddress == 0 || arguments.length != definition.parameterTypes.length) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        try (Arena arena = Arena.ofConfined()) {
            final List<CopiedObject> copiedObjects = new ArrayList<>(0);
            final boolean returnsStruct = definition.returnType.kind == Kind.STRUCT;
            final Object[] nativeArguments = new Object[arguments.length + (returnsStruct ? 2 : 1)];
            int index = 0;
            nativeArguments[index++] = MemorySegment.ofAddress(functionAddress);
            if (returnsStruct) {
                nativeArguments[index++] = arena;
            }
            for (int i = 0; i < arguments.length; i++) {
                nativeArguments[index++] = toNative(arguments[i], definition.parameterTypes[i], arena, copiedObjects);
            }
            if (LogUtils.FFI.isLoggable(Level.FINER)) {
                LogUtils.FFI.finer("Calling 0x" + Long.toHexString(functionAddress) + " with " + Arrays.toString(nativeArguments));
            }
            final Object result;
            final int numActiveCopies = activeCopies.size();
            activeCopies.addAll(copiedObjects);
            try {
                result = definition.downcallHandle.invokeWithArguments(nativeArguments);
            } catch (final PrimitiveFailed e) {
                throw e;
            } catch (final Throwable e) {
                throw failWith(e);
            } finally {
                activeCopies.subList(numActiveCopies, activeCopies.size()).clear();
            }
            for (final CopiedObject copiedObject : copiedObjects) {
                MemorySegment.copy(copiedObject.nativeCopy, 0, copiedObject.objectStorage, 0, copiedObject.objectStorage.byteSize());
            }
            return toSmalltalk(result, definition.returnType, receiver);
        }
    }

    private Object toNative(final Object value, final Type type, final Arena arena, final List<CopiedObject> copiedObjects) {
        return switch (type.kind) {
            case UINT8, SINT8 -> (byte) integerValueOf(value);
            case UINT16, SINT16 -> (short) integerValueOf(value);
            case UINT32, SINT32 -> (int) integerValueOf(value);
            case UINT64, SINT64 -> integerValueOf(value);
            case FLOAT -> (float) floatValueOf(value);
            case DOUBLE -> floatValueOf(value);
            case POINTER -> MemorySegment.ofAddress(pointerValueOf(value, copiedObjects));
            case STRUCT -> {
                final MemorySegment struct = arena.allocate(type.layout);
                MemorySegment.copy(segmentOf(value, 0, type.getByteSize()), 0, struct, 0, type.getByteSize());
                yield struct;
            }
            case VOID -> throw PrimitiveFailed.BAD_ARGUMENT;
        };
    }

    private long integerValueOf(final Object value) {
        if (value instanceof final Long l) {
            return l;
        } else if (value instanceof final Boolean b) {
            return b ? 1 : 0;
        } else if (value instanceof final Character c) {
            return c;
        } else if (value instanceof final CharacterObject c) {
            return c.getValue();
        } else if (value instanceof final NativeObject n && image.isLargeInteger(n) && n.getByteLength() <= Long.BYTES) {
            /* Unsigned 64-bit values and their negative counterparts. */
            final byte[] bytes = n.getByteStorage();
            long result = 0;
            for (int i = bytes.length - 1; i >= 0; i--) {
                result = result << 8 | bytes[i] & 0xFF;
            }
            return n.getSqueakClass() == image.largeNegativeIntegerClass ? -result : result;
        } else if (isExternalAddress(value)) {
            return readAddress((NativeObject) value);
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    private static double floatValueOf(final Object value) {
        if (value instanceof final Double d) {
            return d;
        } else if (value instanceof final FloatObject f) {
            return f.getValue();
        } else if (value instanceof final Long l) {
            return l;
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    private long pointerValueOf(final Object value, final List<CopiedObject> copiedObjects) {
        if (value == NilObject.SINGLETON) {
            return 0;
        } else if (value instanceof final Long l) {
            return copyIfPinnedObjectAddress(l, copiedObjects);
        } else if (isExternalAddress(value)) {
            return copyIfPinnedObjectAddress(readAddress((NativeObject) value), copiedObjects);
        } else if (value instanceof final NativeObject object) {
            /* Not supported by the Pharo VM, but convenient: pass the contents of the object. */
            return copyToNative(object, storageSegment(object), copiedObjects);
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    private long copyIfPinnedObjectAddress(final long address, final List<CopiedObject> copiedObjects) {
        final Map.Entry<Long, WeakReference<NativeObject>> entry = pinnedObjectEntryAt(address);
        if (entry == null) {
            return address;
        }
        final NativeObject object = entry.getValue().get();
        final MemorySegment storage = storageSegment(object);
        final long offset = address - entry.getKey();
        /* The same object may be passed more than once (e.g., as source and destination). */
        for (final CopiedObject copiedObject : copiedObjects) {
            if (copiedObject.objectStorage.heapBase().orElse(null) == storage.heapBase().orElse(null)) {
                return copiedObject.nativeCopy.address() + offset;
            }
        }
        return copyToNative(object, storage, copiedObjects) + offset;
    }

    /**
     * Copies the contents of an object to native memory. C code may keep the pointer after the call
     * (e.g., SDL_CreateRGBSurfaceFrom), which is fine for the pinned objects of the Pharo VM. The
     * native copy therefore belongs to the object and lives as long as the object does. Its contents
     * are only synchronized with the object when the object is passed to a function.
     */
    private long copyToNative(final NativeObject object, final MemorySegment storage, final List<CopiedObject> copiedObjects) {
        final MemorySegment nativeCopy = ensureNativeCopy(object, storage);
        MemorySegment.copy(storage, 0, nativeCopy, 0, storage.byteSize());
        copiedObjects.add(new CopiedObject(storage, nativeCopy));
        return nativeCopy.address();
    }

    private MemorySegment ensureNativeCopy(final NativeObject object, final MemorySegment storage) {
        /* Allocate at least one word so that the address of an empty object is valid. */
        final long size = Math.max(storage.byteSize(), Long.BYTES);
        MemorySegment nativeCopy = nativeCopies.get(object);
        if (nativeCopy == null || nativeCopy.byteSize() != size) {
            nativeCopy = Arena.ofAuto().allocate(size, Long.BYTES);
            nativeCopies.put(object, nativeCopy);
            final Long pinnedAddress = pinnedObjectAddresses.get(object);
            if (pinnedAddress != null) {
                /* The size of a pinned object has changed, so that it has a new address. */
                pinnedObjects.remove(pinnedAddress);
                pinnedObjectAddresses.put(object, nativeCopy.address());
                pinnedObjects.put(nativeCopy.address(), new WeakReference<>(object));
            }
        }
        return nativeCopy;
    }

    private Object toSmalltalk(final Object result, final Type type, final Object receiver) {
        return switch (type.kind) {
            case VOID -> receiver;
            case UINT8 -> (long) ((byte) result & 0xFF);
            case SINT8 -> (long) (byte) result;
            case UINT16 -> (long) ((short) result & 0xFFFF);
            case SINT16 -> (long) (short) result;
            case UINT32 -> (int) result & 0xFFFFFFFFL;
            case SINT32 -> (long) (int) result;
            case UINT64 -> unsignedToSmalltalk((long) result);
            case SINT64 -> (long) result;
            case FLOAT -> (double) (float) result;
            case DOUBLE -> (double) result;
            case POINTER -> newExternalAddress(((MemorySegment) result).address());
            case STRUCT -> image.asByteArray(((MemorySegment) result).toArray(ValueLayout.JAVA_BYTE));
        };
    }

    public Object unsignedToSmalltalk(final long value) {
        return value >= 0 ? value : LargeIntegers.toUnsigned(image, value);
    }

    /*
     * Typed memory access
     */

    public Object load(final Object bytesOrExternalAddress, final long offset, final int accessType) {
        final MemorySegment segment = segmentOf(bytesOrExternalAddress, offset, ACCESS_SIZES[accessType]);
        return switch (accessType) {
            case ACCESS_BOOLEAN8 -> BooleanObject.wrap(segment.get(ValueLayout.JAVA_BYTE, 0) != 0);
            case ACCESS_UINT8 -> (long) (segment.get(ValueLayout.JAVA_BYTE, 0) & 0xFF);
            case ACCESS_INT8 -> (long) segment.get(ValueLayout.JAVA_BYTE, 0);
            case ACCESS_UINT16 -> (long) (segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, 0) & 0xFFFF);
            case ACCESS_INT16 -> (long) segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, 0);
            case ACCESS_UINT32 -> segment.get(ValueLayout.JAVA_INT_UNALIGNED, 0) & 0xFFFFFFFFL;
            case ACCESS_INT32 -> (long) segment.get(ValueLayout.JAVA_INT_UNALIGNED, 0);
            case ACCESS_UINT64 -> unsignedToSmalltalk(segment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0));
            case ACCESS_INT64 -> segment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0);
            case ACCESS_POINTER -> newExternalAddress(segment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0));
            case ACCESS_CHAR8 -> CharacterObject.valueOf(segment.get(ValueLayout.JAVA_BYTE, 0) & 0xFF);
            case ACCESS_CHAR16 -> CharacterObject.valueOf(segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, 0) & 0xFFFF);
            case ACCESS_CHAR32 -> {
                final int value = segment.get(ValueLayout.JAVA_INT_UNALIGNED, 0);
                if (value < 0 || value > CharacterObject.MAX_CODE_POINT) {
                    throw PrimitiveFailed.GENERIC_ERROR;
                }
                yield CharacterObject.valueOf(value);
            }
            case ACCESS_FLOAT32 -> (double) segment.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 0);
            case ACCESS_FLOAT64 -> segment.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, 0);
            default -> throw PrimitiveFailed.GENERIC_ERROR;
        };
    }

    public Object store(final Object bytesOrExternalAddress, final long offset, final int accessType, final Object value) {
        final MemorySegment segment = segmentOf(bytesOrExternalAddress, offset, ACCESS_SIZES[accessType]);
        switch (accessType) {
            case ACCESS_BOOLEAN8 -> {
                if (!(value instanceof final Boolean b)) {
                    throw PrimitiveFailed.BAD_ARGUMENT;
                }
                segment.set(ValueLayout.JAVA_BYTE, 0, (byte) (b ? 1 : 0));
            }
            case ACCESS_UINT8 -> segment.set(ValueLayout.JAVA_BYTE, 0, (byte) checkedInteger(value, 0, 0xFF));
            case ACCESS_INT8 -> segment.set(ValueLayout.JAVA_BYTE, 0, (byte) checkedInteger(value, Byte.MIN_VALUE, Byte.MAX_VALUE));
            case ACCESS_UINT16 -> segment.set(ValueLayout.JAVA_SHORT_UNALIGNED, 0, (short) checkedInteger(value, 0, 0xFFFF));
            case ACCESS_INT16 -> segment.set(ValueLayout.JAVA_SHORT_UNALIGNED, 0, (short) checkedInteger(value, Short.MIN_VALUE, Short.MAX_VALUE));
            case ACCESS_UINT32 -> segment.set(ValueLayout.JAVA_INT_UNALIGNED, 0, (int) checkedInteger(value, 0, 0xFFFFFFFFL));
            case ACCESS_INT32 -> segment.set(ValueLayout.JAVA_INT_UNALIGNED, 0, (int) checkedInteger(value, Integer.MIN_VALUE, Integer.MAX_VALUE));
            case ACCESS_UINT64 -> {
                if (value instanceof final Long l && l < 0 || value instanceof final NativeObject n && n.getSqueakClass() == image.largeNegativeIntegerClass) {
                    throw PrimitiveFailed.BAD_ARGUMENT;
                }
                segment.set(ValueLayout.JAVA_LONG_UNALIGNED, 0, integerValueOf(value));
            }
            case ACCESS_INT64 -> {
                if (!(value instanceof final Long l)) {
                    throw PrimitiveFailed.BAD_ARGUMENT;
                }
                segment.set(ValueLayout.JAVA_LONG_UNALIGNED, 0, l);
            }
            case ACCESS_POINTER -> segment.set(ValueLayout.JAVA_LONG_UNALIGNED, 0, readAddressOrFail(value));
            case ACCESS_CHAR8 -> segment.set(ValueLayout.JAVA_BYTE, 0, (byte) checkedCharacter(value, 0xFF));
            case ACCESS_CHAR16 -> segment.set(ValueLayout.JAVA_SHORT_UNALIGNED, 0, (short) checkedCharacter(value, 0xFFFF));
            case ACCESS_CHAR32 -> segment.set(ValueLayout.JAVA_INT_UNALIGNED, 0, (int) checkedCharacter(value, CharacterObject.MAX_CODE_POINT));
            case ACCESS_FLOAT32 -> segment.set(ValueLayout.JAVA_FLOAT_UNALIGNED, 0, (float) checkedFloat(value));
            case ACCESS_FLOAT64 -> segment.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, 0, checkedFloat(value));
            default -> throw PrimitiveFailed.GENERIC_ERROR;
        }
        return value;
    }

    private static long checkedInteger(final Object value, final long min, final long max) {
        if (value instanceof final Long l && min <= l && l <= max) {
            return l;
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    private static long checkedCharacter(final Object value, final long max) {
        final long codePoint;
        if (value instanceof final Character c) {
            codePoint = c;
        } else if (value instanceof final CharacterObject c) {
            codePoint = c.getValue();
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        if (codePoint > max) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        return codePoint;
    }

    private static double checkedFloat(final Object value) {
        if (value instanceof final Double d) {
            return d;
        } else if (value instanceof final FloatObject f) {
            return f.getValue();
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    /** Integer access with a size in bytes (see primitiveFFIIntegerAt). */
    public Object integerAt(final Object bytesOrExternalAddress, final long offset, final long byteSize, final boolean isSigned) {
        final int accessType = integerAccessType(byteSize, isSigned);
        return load(bytesOrExternalAddress, offset, accessType);
    }

    public Object integerAtPut(final Object bytesOrExternalAddress, final long offset, final Object value, final long byteSize, final boolean isSigned) {
        return store(bytesOrExternalAddress, offset, integerAccessType(byteSize, isSigned), value);
    }

    private static int integerAccessType(final long byteSize, final boolean isSigned) {
        return switch ((int) byteSize) {
            case 1 -> isSigned ? ACCESS_INT8 : ACCESS_UINT8;
            case 2 -> isSigned ? ACCESS_INT16 : ACCESS_UINT16;
            case 4 -> isSigned ? ACCESS_INT32 : ACCESS_UINT32;
            case 8 -> isSigned ? ACCESS_INT64 : ACCESS_UINT64;
            default -> throw PrimitiveFailed.BAD_ARGUMENT;
        };
    }

    public static String utf8String(final NativeObject bytes) {
        return new String(bytes.getByteStorage(), StandardCharsets.UTF_8);
    }

    /*
     * Workers
     */

    /** Keeps the result of a call that a worker executed and answers a handle for it. */
    public long addWorkerResult(final Object result) {
        final long handle = nextWorkerTaskHandle;
        nextWorkerTaskHandle += HANDLE_ALIGNMENT;
        workerResults.put(handle, result);
        return handle;
    }

    public Object removeWorkerResult(final long handle) {
        final Object result = workerResults.remove(handle);
        if (result == null) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }
        return result;
    }

    /*
     * Callbacks
     */

    /**
     * A function pointer that C code can call to run a block of the image. The Pharo VM queues the
     * invocations of such a function and lets a process of the image execute them, while the C code
     * waits. Here, the block is evaluated directly on the calling thread (see
     * {@link #executeCallback}), so that callbacks must not depend on process switches.
     */
    private static final class Callback {
        private static final MethodHandle INVOKE;

        static {
            try {
                INVOKE = MethodHandles.lookup().findVirtual(Callback.class, "invoke", MethodType.methodType(Object.class, Object[].class));
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private final ThreadedFFI ffi;
        private final WeakReference<AbstractPointersObject> callbackObject;
        private final Type[] parameterTypes;
        private final Type returnType;
        private final Arena arena = Arena.ofShared();

        private Callback(final ThreadedFFI ffi, final AbstractPointersObject callbackObject, final Type[] parameterTypes, final Type returnType) {
            this.ffi = ffi;
            this.callbackObject = new WeakReference<>(callbackObject);
            this.parameterTypes = parameterTypes;
            this.returnType = returnType;
        }

        @SuppressWarnings("unused") // called through INVOKE
        private Object invoke(final Object[] arguments) {
            return ffi.executeCallback(this, arguments);
        }
    }

    /** Answers the address of a new function that evaluates the block of a TFCallback. */
    public long registerCallback(final AbstractPointersObject callbackObject, final Type[] parameterTypes, final Type returnType) {
        final MemoryLayout[] parameterLayouts = new MemoryLayout[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            if (parameterTypes[i].layout == null) {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            parameterLayouts[i] = parameterTypes[i].layout;
        }
        final FunctionDescriptor descriptor = returnType.layout == null ? FunctionDescriptor.ofVoid(parameterLayouts) : FunctionDescriptor.of(returnType.layout, parameterLayouts);
        final Callback callback = new Callback(this, callbackObject, parameterTypes, returnType);
        try {
            final MethodHandle handle = Callback.INVOKE.bindTo(callback).asCollector(Object[].class, parameterTypes.length).asType(descriptor.toMethodType());
            final long address = linker.upcallStub(handle, descriptor, callback.arena).address();
            callbacks.put(address, callback);
            return address;
        } catch (final Throwable e) {
            callback.arena.close();
            throw failWith(e);
        }
    }

    public void unregisterCallback(final long address) {
        final Callback callback = callbacks.remove(address);
        if (callback != null) {
            callback.arena.close();
        }
    }

    /**
     * Executes a callback like TFCallbackInvocation>>#execute does: the argument values are stored
     * in native memory, from where the type objects of the image read and convert them, and the
     * image writes the return value into native memory.
     */
    private Object executeCallback(final Callback callback, final Object[] nativeArguments) {
        try (Arena arena = Arena.ofConfined()) {
            final AbstractPointersObject callbackObject = callback.callbackObject.get();
            /* The types that convert values, not the basic types that the function was registered with. */
            if (callbackObject != null && callbackObject.send(image, "parameterTypes") instanceof final ArrayObject parameterTypeObjects &&
                            callbackObject.send(image, "returnType") instanceof final AbstractSqueakObjectWithHash returnTypeObject) {
                final Object[] typeObjects = ArrayObjectToObjectArrayCopyNode.executeUncached(parameterTypeObjects);
                final Object[] arguments = new Object[nativeArguments.length];
                for (int i = 0; i < arguments.length; i++) {
                    final Type type = callback.parameterTypes[i];
                    final MemorySegment holder = arena.allocate(Math.max(type.getByteSize(), Long.BYTES), Long.BYTES);
                    writeNativeValue(holder, type, nativeArguments[i]);
                    final AbstractSqueakObjectWithHash typeObject = (AbstractSqueakObjectWithHash) typeObjects[i];
                    final Object value = typeObject.send(image, "callbackReadValue:", newExternalAddress(holder.address()));
                    arguments[i] = typeObject.send(image, "marshallFromPrimitive:", value);
                }
                final AbstractSqueakObjectWithHash frontendCallback = (AbstractSqueakObjectWithHash) callbackObject.send(image, "frontendCallback");
                final Object result = evaluateCallback(frontendCallback, image.asArrayOfObjects(arguments));
                if (callback.returnType.kind == Kind.VOID) {
                    return null;
                }
                final Object primitiveResult = returnTypeObject.send(image, "marshallToPrimitive:", result);
                final MemorySegment returnHolder = arena.allocate(Math.max(callback.returnType.getByteSize(), Long.BYTES), Long.BYTES);
                returnTypeObject.send(image, "callbackWrite:into:", primitiveResult, newExternalAddress(returnHolder.address()));
                return readNativeValue(returnHolder, callback.returnType);
            }
        } catch (final Throwable e) {
            /* Nothing can be unwound through the C code that called the function. */
            LogUtils.FFI.warning("Callback failed: " + e);
        }
        return switch (callback.returnType.kind) {
            case VOID -> null;
            case UINT8, SINT8 -> (byte) 0;
            case UINT16, SINT16 -> (short) 0;
            case UINT32, SINT32 -> 0;
            case UINT64, SINT64 -> 0L;
            case FLOAT -> 0f;
            case DOUBLE -> 0d;
            case POINTER -> MemorySegment.NULL;
            case STRUCT -> Arena.ofAuto().allocate(callback.returnType.layout);
        };
    }

    private static void writeNativeValue(final MemorySegment holder, final Type type, final Object value) {
        switch (type.kind) {
            case UINT8, SINT8 -> holder.set(ValueLayout.JAVA_BYTE, 0, (byte) value);
            case UINT16, SINT16 -> holder.set(ValueLayout.JAVA_SHORT, 0, (short) value);
            case UINT32, SINT32 -> holder.set(ValueLayout.JAVA_INT, 0, (int) value);
            case UINT64, SINT64 -> holder.set(ValueLayout.JAVA_LONG, 0, (long) value);
            case FLOAT -> holder.set(ValueLayout.JAVA_FLOAT, 0, (float) value);
            case DOUBLE -> holder.set(ValueLayout.JAVA_DOUBLE, 0, (double) value);
            case POINTER -> holder.set(ValueLayout.JAVA_LONG, 0, ((MemorySegment) value).address());
            case STRUCT -> MemorySegment.copy((MemorySegment) value, 0, holder, 0, type.getByteSize());
            case VOID -> throw new IllegalArgumentException();
        }
    }

    private static Object readNativeValue(final MemorySegment holder, final Type type) {
        return switch (type.kind) {
            case UINT8, SINT8 -> holder.get(ValueLayout.JAVA_BYTE, 0);
            case UINT16, SINT16 -> holder.get(ValueLayout.JAVA_SHORT, 0);
            case UINT32, SINT32 -> holder.get(ValueLayout.JAVA_INT, 0);
            case UINT64, SINT64 -> holder.get(ValueLayout.JAVA_LONG, 0);
            case FLOAT -> holder.get(ValueLayout.JAVA_FLOAT, 0);
            case DOUBLE -> holder.get(ValueLayout.JAVA_DOUBLE, 0);
            case POINTER -> MemorySegment.ofAddress(holder.get(ValueLayout.JAVA_LONG, 0));
            case STRUCT -> {
                /* The caller copies the struct after the callback has returned. */
                final MemorySegment struct = Arena.ofAuto().allocate(type.layout);
                MemorySegment.copy(holder, 0, struct, 0, type.getByteSize());
                yield struct;
            }
            case VOID -> null;
        };
    }

    /**
     * Sends valueWithArguments: to an FFICallback. Unlike other sends from the VM, the block of a
     * callback may wait for other processes (e.g., on a semaphore). In this case, the image
     * continues with other processes until the callback has returned.
     */
    private Object evaluateCallback(final AbstractSqueakObjectWithHash frontendCallback, final ArrayObject arguments) {
        final Object methodObject = LookupMethodByStringNode.executeUncached(SqueakObjectClassNode.executeUncached(frontendCallback), "valueWithArguments:");
        if (!(methodObject instanceof final CompiledCodeObject method)) {
            return frontendCallback.send(image, "valueWithArguments:", arguments);
        }
        /* A sender that identifies this invocation, like the sender of other sends from the VM. */
        final VirtualFrame senderFrame = image.newExternalSenderFrame();
        final ContextObject sender = FrameAccess.getOrCreateContextWithoutFrame(senderFrame);
        try {
            final Object result = TryPrimitiveNaryNode.executeUncached(senderFrame, method, frontendCallback, new Object[]{arguments});
            if (result != null) {
                return result;
            }
            return IndirectCallNode.getUncached().call(method.getCallTarget(), FrameAccess.newWith(sender, null, frontendCallback, arguments));
        } catch (final ProcessSwitch e) {
            return ExecuteTopLevelContextNode.createForSwitchedCallback(image, image.getLanguage(), sender).getCallTarget().call();
        }
    }

    /*
     * Surfaces that are registered with functions (see sqSurfaceDispatch in SurfacePlugin.h)
     */

    /**
     * Calls getSurfaceFormat and lockSurface of a surface. Answers the address of the pixels (zero
     * on failure) and stores width, height, depth, isMSB and pitch into the given array.
     */
    public long lockSurface(final long getSurfaceFormatFunction, final long lockSurfaceFunction, final long surfaceHandle, final int[] format) {
        if (getSurfaceFormatFunction == 0 || lockSurfaceFunction == 0) {
            return 0;
        }
        try (Arena arena = Arena.ofConfined()) {
            if (getSurfaceFormatHandle == null) {
                getSurfaceFormatHandle = linker.downcallHandle(
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                lockSurfaceHandle = linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            }
            final MemorySegment values = arena.allocate(ValueLayout.JAVA_INT, 5);
            final int ok = (int) getSurfaceFormatHandle.invokeExact(MemorySegment.ofAddress(getSurfaceFormatFunction), surfaceHandle, values, values.asSlice(4), values.asSlice(8),
                            values.asSlice(12));
            if (ok == 0) {
                return 0;
            }
            for (int i = 0; i < 4; i++) {
                format[i] = values.getAtIndex(ValueLayout.JAVA_INT, i);
            }
            final long pointer = (long) lockSurfaceHandle.invokeExact(MemorySegment.ofAddress(lockSurfaceFunction), surfaceHandle, values.asSlice(16), 0, 0, format[0], format[1]);
            format[4] = values.getAtIndex(ValueLayout.JAVA_INT, 4);
            return pointer;
        } catch (final Throwable e) {
            LogUtils.FFI.warning("Locking a surface failed: " + e);
            return 0;
        }
    }

    /** Reads a word from native memory. */
    public static long readNativeLong(final long address) {
        return MemorySegment.ofAddress(address).reinterpret(Long.BYTES).get(ValueLayout.JAVA_LONG, 0);
    }

    public void unlockSurface(final long unlockSurfaceFunction, final long surfaceHandle, final int x, final int y, final int width, final int height) {
        if (unlockSurfaceFunction == 0) {
            return;
        }
        try {
            if (unlockSurfaceHandle == null) {
                unlockSurfaceHandle = linker.downcallHandle(
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            }
            unlockSurfaceHandle.invoke(MemorySegment.ofAddress(unlockSurfaceFunction), surfaceHandle, x, y, width, height);
        } catch (final Throwable e) {
            LogUtils.FFI.warning("Unlocking a surface failed: " + e);
        }
    }

    private static PrimitiveFailed failWith(final Throwable e) {
        if (e instanceof final PrimitiveFailed primitiveFailed) {
            return primitiveFailed;
        }
        LogUtils.PRIMITIVES.fine(() -> "Foreign function interface failure: " + e);
        return PrimitiveFailed.GENERIC_ERROR;
    }
}
