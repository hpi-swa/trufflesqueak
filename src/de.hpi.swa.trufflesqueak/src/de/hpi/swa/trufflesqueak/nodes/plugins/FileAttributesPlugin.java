/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.OS;

/**
 * File attributes and directory streams as used by Pharo's file system (see FileAttributesPlugin
 * in the Pharo VM). Paths are UTF-8 encoded byte arrays.
 */
public final class FileAttributesPlugin extends AbstractPrimitiveFactoryHolder {
    private static final String VERSION_STRING = "2.0.9";
    private static final long PATH_MAX = 4096;

    /* Status codes (see faConstants.h). */
    private static final long FA_STRING_TOO_LONG = -1;
    private static final long FA_CANT_STAT_PATH = -3;
    private static final long FA_INVALID_ARGUMENTS = -6;
    private static final long FA_CANT_OPEN_DIR = -9;
    private static final long FA_UNSUPPORTED_OPERATION = -13;
    private static final long FA_UNEXPECTED_ERROR = -14;
    private static final long FA_BAD_SESSION_ID = -17;

    /* File type masks (see stat(2)). */
    private static final long S_IFMT = 0xF000;
    private static final long S_IFSOCK = 0xC000;
    private static final long S_IFLNK = 0xA000;
    private static final long S_IFREG = 0x8000;
    private static final long S_IFBLK = 0x6000;
    private static final long S_IFDIR = 0x4000;
    private static final long S_IFCHR = 0x2000;
    private static final long S_IFIFO = 0x1000;

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return FileAttributesPluginFactory.getFactories();
    }

    /** State of an open directory stream, referenced from the image through a handle. */
    private static final class DirectoryState {
        private final TruffleFile directory;
        private DirectoryStream<TruffleFile> stream;
        private Iterator<TruffleFile> iterator;

        private DirectoryState(final TruffleFile directory) throws IOException {
            this.directory = directory;
            open();
        }

        private void open() throws IOException {
            stream = directory.newDirectoryStream();
            iterator = stream.iterator();
        }

        private void close() throws IOException {
            if (stream != null) {
                stream.close();
                stream = null;
                iterator = null;
            }
        }

        private boolean isOpen() {
            return stream != null;
        }
    }

    private static TruffleFile asTruffleFile(final SqueakImageContext image, final NativeObject path) {
        if (path.getByteLength() >= PATH_MAX) {
            throw PrimitiveFailed.forOSError(FA_STRING_TOO_LONG);
        }
        return image.env.getPublicTruffleFile(new String(path.getByteStorage(), StandardCharsets.UTF_8));
    }

    private static NativeObject pathToObject(final SqueakImageContext image, final String path) {
        return image.asByteArray(path.getBytes(StandardCharsets.UTF_8));
    }

    private static long toSqueakTime(final TruffleFile file, final TruffleFile.AttributeDescriptor<java.nio.file.attribute.FileTime> descriptor, final LinkOption[] options) throws IOException {
        return MiscUtils.toSqueakSecondsLocal(file.getAttribute(descriptor, options).to(TimeUnit.SECONDS));
    }

    private static long modeOf(final TruffleFile file, final LinkOption[] options) throws IOException {
        try {
            return file.getAttribute(TruffleFile.UNIX_MODE, options);
        } catch (final UnsupportedOperationException e) {
            /* Not available on this platform, derive it from portable attributes. */
            long mode;
            if (file.isSymbolicLink() && options.length > 0) {
                mode = S_IFLNK;
            } else if (file.isDirectory(options)) {
                mode = S_IFDIR;
            } else {
                mode = S_IFREG;
            }
            if (file.isReadable()) {
                mode |= 0444;
            }
            if (file.isWritable()) {
                mode |= 0222;
            }
            if (file.isExecutable()) {
                mode |= 0111;
            }
            return mode;
        }
    }

    private static long unixAttributeOrZero(final TruffleFile file, final TruffleFile.AttributeDescriptor<? extends Number> descriptor, final LinkOption[] options) throws IOException {
        try {
            return file.getAttribute(descriptor, options).longValue();
        } catch (final UnsupportedOperationException e) {
            return 0L;
        }
    }

    /** See faFileStatAttributes in faSupport.c. Answers null if the file cannot be accessed. */
    @TruffleBoundary
    private static ArrayObject statAttributesOrNull(final SqueakImageContext image, final TruffleFile file, final boolean useLinkStat) {
        final LinkOption[] options = useLinkStat ? new LinkOption[]{LinkOption.NOFOLLOW_LINKS} : new LinkOption[0];
        try {
            if (!file.exists(options)) {
                return null;
            }
            Object target = NilObject.SINGLETON;
            if (useLinkStat && file.isSymbolicLink()) {
                target = pathToObject(image, file.readSymbolicLink().getPath());
            }
            final long mode = modeOf(file, options);
            final boolean isDirectory = (mode & S_IFMT) == S_IFDIR;
            return image.asArrayOfObjects(
                            target,
                            mode,
                            unixAttributeOrZero(file, TruffleFile.UNIX_INODE, options),
                            unixAttributeOrZero(file, TruffleFile.UNIX_DEV, options),
                            unixAttributeOrZero(file, TruffleFile.UNIX_NLINK, options),
                            unixAttributeOrZero(file, TruffleFile.UNIX_UID, options),
                            unixAttributeOrZero(file, TruffleFile.UNIX_GID, options),
                            isDirectory ? 0L : file.size(options),
                            toSqueakTime(file, TruffleFile.LAST_ACCESS_TIME, options),
                            toSqueakTime(file, TruffleFile.LAST_MODIFIED_TIME, options),
                            changeTime(file, options),
                            NilObject.SINGLETON,
                            NilObject.SINGLETON);
        } catch (final IOException | SecurityException | UnsupportedOperationException e) {
            return null;
        }
    }

    private static long changeTime(final TruffleFile file, final LinkOption[] options) throws IOException {
        try {
            return toSqueakTime(file, TruffleFile.UNIX_CTIME, options);
        } catch (final UnsupportedOperationException e) {
            return toSqueakTime(file, TruffleFile.LAST_MODIFIED_TIME, options);
        }
    }

    @TruffleBoundary
    private static ArrayObject accessAttributes(final SqueakImageContext image, final TruffleFile file) {
        return image.asArrayOfObjects(BooleanObject.wrap(file.isReadable()), BooleanObject.wrap(file.isWritable()), BooleanObject.wrap(file.isExecutable()));
    }

    /** See FileAttributesPlugin>>processDirectory:. Answers nil at the end of the stream. */
    private static Object nextEntry(final SqueakImageContext image, final DirectoryState state, final Object directoryHandle) {
        if (!state.iterator.hasNext()) {
            return NilObject.SINGLETON;
        }
        final TruffleFile entry = state.iterator.next();
        final ArrayObject attributes = statAttributesOrNull(image, entry, true);
        return image.asArrayOfObjects(pathToObject(image, entry.getName()), NilObject.nullToNil(attributes), directoryHandle);
    }

    private static DirectoryState getDirectoryStateOrFail(final PointersObject handle) {
        if (handle.getHiddenObject() instanceof final DirectoryState state && state.isOpen()) {
            return state;
        } else {
            throw PrimitiveFailed.forOSError(FA_BAD_SESSION_ID);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveVersionString")
    protected abstract static class PrimVersionStringNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final NativeObject doVersion(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.asByteString(VERSION_STRING);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitivePathMax")
    protected abstract static class PrimPathMaxNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doPathMax(@SuppressWarnings("unused") final Object receiver) {
            return PATH_MAX;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileMasks")
    protected abstract static class PrimFileMasksNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final ArrayObject doMasks(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.asArrayOfObjects(S_IFMT, S_IFSOCK, S_IFLNK, S_IFREG, S_IFBLK, S_IFDIR, S_IFCHR, S_IFIFO);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveLogicalDrives")
    protected abstract static class PrimLogicalDrivesNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        @TruffleBoundary
        protected static final long doDrives(@SuppressWarnings("unused") final Object receiver) {
            if (!OS.isWindows()) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            long mask = 0;
            for (final java.io.File root : java.io.File.listRoots()) {
                final String path = root.getPath();
                if (!path.isEmpty() && Character.isLetter(path.charAt(0))) {
                    mask |= 1L << Character.toUpperCase(path.charAt(0)) - 'A';
                }
            }
            return mask;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileExists")
    protected abstract static class PrimFileExistsNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = "path.isByteType()")
        @TruffleBoundary
        protected static final boolean doExists(@SuppressWarnings("unused") final Object receiver, final NativeObject path,
                        @Bind final SqueakImageContext image) {
            try {
                return BooleanObject.wrap(asTruffleFile(image, path).exists());
            } catch (final SecurityException e) {
                return BooleanObject.FALSE;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileAttribute")
    protected abstract static class PrimFileAttributeNode extends AbstractPrimitiveNode implements Primitive2 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1, final Object arg2) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = {"path.isByteType()", "1 <= attributeNumber", "attributeNumber <= 16"})
        @TruffleBoundary
        protected static final Object doAttribute(@SuppressWarnings("unused") final Object receiver, final NativeObject path, final long attributeNumber,
                        @Bind final SqueakImageContext image) {
            final TruffleFile file = asTruffleFile(image, path);
            if (attributeNumber <= 12) {
                final ArrayObject attributes = statAttributesOrNull(image, file, false);
                if (attributes == null) {
                    throw PrimitiveFailed.forOSError(FA_CANT_STAT_PATH);
                }
                /* The name is not supported for a single attribute. */
                return attributeNumber == 1 ? NilObject.SINGLETON : attributes.getObject((int) attributeNumber - 1);
            } else if (attributeNumber < 16) {
                final boolean result = switch ((int) attributeNumber) {
                    case 13 -> file.isReadable();
                    case 14 -> file.isWritable();
                    default -> file.isExecutable();
                };
                return BooleanObject.wrap(result);
            } else {
                if (!file.exists(LinkOption.NOFOLLOW_LINKS)) {
                    throw PrimitiveFailed.forOSError(FA_CANT_STAT_PATH);
                }
                return BooleanObject.wrap(file.isSymbolicLink());
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileAttributes")
    protected abstract static class PrimFileAttributesNode extends AbstractPrimitiveNode implements Primitive2 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1, final Object arg2) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = "path.isByteType()")
        @TruffleBoundary
        protected static final Object doAttributes(@SuppressWarnings("unused") final Object receiver, final NativeObject path, final long attributeMask,
                        @Bind final SqueakImageContext image) {
            final boolean getStats = (attributeMask & 1) != 0;
            final boolean getAccess = (attributeMask & 2) != 0;
            final boolean getLinkStats = (attributeMask & 4) != 0;
            if (!getStats && !getAccess) {
                throw PrimitiveFailed.forOSError(FA_INVALID_ARGUMENTS);
            }
            final TruffleFile file = asTruffleFile(image, path);
            ArrayObject statAttributes = null;
            if (getStats) {
                statAttributes = statAttributesOrNull(image, file, getLinkStats);
                if (statAttributes == null) {
                    throw PrimitiveFailed.forOSError(FA_CANT_STAT_PATH);
                }
                if (!getAccess) {
                    return statAttributes;
                }
            }
            final ArrayObject accessAttributes = accessAttributes(image, file);
            return getStats ? image.asArrayOfObjects(statAttributes, accessAttributes) : accessAttributes;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveOpendir")
    protected abstract static class PrimOpendirNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = "path.isByteType()")
        @TruffleBoundary
        protected static final Object doOpen(@SuppressWarnings("unused") final Object receiver, final NativeObject path,
                        @Bind final SqueakImageContext image) {
            final TruffleFile directory = asTruffleFile(image, path);
            final DirectoryState state;
            try {
                state = new DirectoryState(directory);
            } catch (final IOException | SecurityException | UnsupportedOperationException e) {
                throw PrimitiveFailed.forOSError(FA_CANT_OPEN_DIR);
            }
            final PointersObject handle = PointersObject.newHandleWithHiddenObject(image, state);
            final Object firstEntry = nextEntry(image, state, handle);
            if (firstEntry == NilObject.SINGLETON) {
                /* The directory is empty. */
                closeQuietly(state);
            }
            return firstEntry;
        }
    }

    private static void closeQuietly(final DirectoryState state) {
        try {
            state.close();
        } catch (final IOException e) {
            /* Nothing to do. */
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveReaddir")
    protected abstract static class PrimReaddirNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization
        @TruffleBoundary
        protected static final Object doRead(@SuppressWarnings("unused") final Object receiver, final PointersObject handle,
                        @Bind final SqueakImageContext image) {
            return nextEntry(image, getDirectoryStateOrFail(handle), NilObject.SINGLETON);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveRewinddir")
    protected abstract static class PrimRewinddirNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization
        @TruffleBoundary
        protected static final Object doRewind(@SuppressWarnings("unused") final Object receiver, final PointersObject handle,
                        @Bind final SqueakImageContext image) {
            final DirectoryState state = getDirectoryStateOrFail(handle);
            try {
                state.close();
                state.open();
            } catch (final IOException | SecurityException e) {
                throw PrimitiveFailed.forOSError(FA_UNEXPECTED_ERROR);
            }
            return nextEntry(image, state, NilObject.SINGLETON);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveClosedir")
    protected abstract static class PrimClosedirNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization
        @TruffleBoundary
        protected static final Object doClose(@SuppressWarnings("unused") final Object receiver, final PointersObject handle) {
            if (handle.getHiddenObject() instanceof final DirectoryState state) {
                /* Closing a stream that reached its end (and was closed implicitly) is fine. */
                closeQuietly(state);
                return handle;
            } else {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = {"primitivePlatToStPath", "primitiveStToPlatPath"})
    protected abstract static class PrimConvertPathNode extends AbstractPrimitiveNode implements Primitive1 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        /* Both encodings are UTF-8. */
        @Specialization(guards = "path.isByteType()")
        protected static final NativeObject doConvert(@SuppressWarnings("unused") final Object receiver, final NativeObject path,
                        @Bind final SqueakImageContext image) {
            return image.asByteArray(path.getByteStorage().clone());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveChangeMode")
    protected abstract static class PrimChangeModeNode extends AbstractPrimitiveNode implements Primitive2 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1, final Object arg2) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = "path.isByteType()")
        @TruffleBoundary
        protected static final Object doChangeMode(@SuppressWarnings("unused") final Object receiver, final NativeObject path, final long mode,
                        @Bind final SqueakImageContext image) {
            final Set<PosixFilePermission> permissions = new java.util.HashSet<>();
            final PosixFilePermission[] all = {PosixFilePermission.OTHERS_EXECUTE, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_READ,
                            PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_READ,
                            PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_READ};
            for (int i = 0; i < all.length; i++) {
                if ((mode & 1L << i) != 0) {
                    permissions.add(all[i]);
                }
            }
            try {
                asTruffleFile(image, path).setPosixPermissions(permissions);
            } catch (final IOException | SecurityException e) {
                throw PrimitiveFailed.forOSError(FA_UNEXPECTED_ERROR);
            } catch (final UnsupportedOperationException e) {
                throw PrimitiveFailed.forOSError(FA_UNSUPPORTED_OPERATION);
            }
            return NilObject.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = {"primitiveChangeOwner", "primitiveSymlinkChangeOwner"})
    protected abstract static class PrimChangeOwnerNode extends AbstractPrimitiveNode implements Primitive3 {
        @Fallback
        @SuppressWarnings("unused")
        protected static final Object doBadArgument(final Object receiver, final Object arg1, final Object arg2, final Object arg3) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "path.isByteType()")
        protected static final Object doChangeOwner(final Object receiver, final NativeObject path, final long ownerId, final long groupId) {
            /* Changing owners by numeric id is not supported. */
            throw PrimitiveFailed.forOSError(FA_UNSUPPORTED_OPERATION);
        }
    }
}
