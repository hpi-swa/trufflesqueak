/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleFile.AttributeDescriptor;
import com.oracle.truffle.api.TruffleFile.Attributes;
import com.oracle.truffle.api.TruffleLanguage.Env;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.io.BufferedFileChannel;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.OS;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

public final class FilePlugin extends AbstractPrimitiveFactoryHolder {
    private static final List<AttributeDescriptor<? extends Comparable<?>>> ENTRY_ATTRIBUTES = List.of(
                    TruffleFile.LAST_MODIFIED_TIME, TruffleFile.CREATION_TIME, TruffleFile.IS_DIRECTORY, TruffleFile.SIZE, TruffleFile.IS_SYMBOLIC_LINK);
    private static final EnumSet<StandardOpenOption> OPTIONS_DEFAULT = EnumSet.of(StandardOpenOption.READ);
    private static final EnumSet<StandardOpenOption> OPTIONS_WRITEABLE = EnumSet.of(StandardOpenOption.WRITE, StandardOpenOption.READ, StandardOpenOption.CREATE);

    /* Ints are transferred in chunks to bound the size of the intermediate buffer. */
    private static final int MAX_INTS_PER_TRANSFER = 16 * 1024;

    public static final class STDIO_HANDLES {
        public static final byte IN = 0;
        public static final byte OUT = 1;
        public static final byte ERROR = 2;
    }

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return FilePluginFactory.getFactories();
    }

    protected abstract static class AbstractFilePluginPrimitiveNode extends AbstractPrimitiveNode {

        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final SeekableByteChannel getChannelOrPrimFail(final PointersObject handle) {
            final Object hiddenObject = getChannelOrNil(handle);
            if (hiddenObject instanceof final SeekableByteChannel o) {
                return o;
            } else {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }

        protected static final Object getChannelOrNil(final PointersObject handle) {
            return handle.getHiddenObject();
        }

        protected static final TruffleFile asPublicTruffleFile(final SqueakImageContext image, final NativeObject obj) {
            return asPublicTruffleFile(image, obj.asStringFromUtf8Unsafe());
        }

        protected static final TruffleFile asPublicTruffleFile(final SqueakImageContext image, final String obj) {
            return image.env.getPublicTruffleFile(obj);
        }

        protected static final boolean inBounds(final long startIndex, final long count, final int slotSize) {
            return startIndex >= 1 && count >= 0 && count <= slotSize - startIndex + 1;
        }

        protected static final boolean isStdioFileDescriptor(final PointersObject fd) {
            return fd.getHiddenObject() instanceof Byte;
        }

        protected static final boolean isStdinFileDescriptor(final PointersObject fd) {
            return isStdioFileDescriptor(fd) && (byte) fd.getHiddenObject() == STDIO_HANDLES.IN;
        }

        protected static final boolean isStdoutFileDescriptor(final PointersObject fd) {
            return isStdioFileDescriptor(fd) && (byte) fd.getHiddenObject() == STDIO_HANDLES.OUT;
        }

        protected static final boolean isStderrFileDescriptor(final PointersObject fd) {
            return isStdioFileDescriptor(fd) && (byte) fd.getHiddenObject() == STDIO_HANDLES.ERROR;
        }
    }

    private static ByteBuffer allocateIntTransferBuffer(final int numInts) {
        return ByteBuffer.allocate(Math.min(numInts, MAX_INTS_PER_TRANSFER) * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }

    /**
     * The state of the directory listing in progress. Like the OpenSmalltalk VM, primitiveDirectoryLookup
     * remembers the directory of the last lookup, so that looking up all entries one after the other
     * reads the directory once instead of once per entry.
     */
    public static final class DirectoryListing {
        private String pathName;
        private TruffleFile[] files; // null until the second entry is looked up
        private int numFilesRead;
        private long nextIndex;

        private void clear() {
            pathName = null;
            files = null;
            numFilesRead = 0;
            nextIndex = 0;
        }
    }

    protected static PointersObject createFileHandleOrPrimFail(final SqueakImageContext image, final TruffleFile truffleFile, final boolean writableFlag) {
        return PointersObject.newHandleWithHiddenObject(image, createChannelOrPrimFail(image, truffleFile, writableFlag));
    }

    public static PointersObject createStdioFileHandle(final SqueakImageContext image, final byte type) {
        return PointersObject.newHandleWithHiddenObject(image, type);
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private static SeekableByteChannel createChannelOrPrimFail(final SqueakImageContext image, final TruffleFile truffleFile, final boolean writableFlag) {
        try {
            final SeekableByteChannel fileChannel = truffleFile.newByteChannel(writableFlag ? OPTIONS_WRITEABLE : OPTIONS_DEFAULT);
            try {
                final SeekableByteChannel channel = BufferedFileChannel.wrap(fileChannel, writableFlag);
                /* Buffered bytes are written to the file when the channel is closed. */
                image.env.registerOnDispose(channel);
                return channel;
            } catch (final Throwable t) {
                try {
                    fileChannel.close();
                } catch (final IOException e) {
                    t.addSuppressed(e);
                }
                throw t;
            }
        } catch (final NoSuchFileException e) {
            throw PrimitiveFailed.GENERIC_ERROR; // the file or its directory does not exist
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            log("Failed to create SeekableByteChannel", e);
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    private static Object newFileEntry(final SqueakImageContext image, final TruffleFile file, final String fileName) {
        final Attributes attributes = readEntryAttributes(file);
        if (attributes == null) {
            return NilObject.SINGLETON;
        }
        return newFileEntry(image, attributes, fileName);
    }

    /**
     * Reads the attributes of a file with a single lookup, unless it is a symbolic link. Answers
     * null if the file does not exist. Symbolic links are followed if their target exists.
     */
    private static Attributes readEntryAttributes(final TruffleFile file) {
        try {
            final Attributes attributes = file.getAttributes(ENTRY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
            if (attributes.get(TruffleFile.IS_SYMBOLIC_LINK)) {
                try {
                    return file.getAttributes(ENTRY_ATTRIBUTES);
                } catch (final IOException e) {
                    return attributes; // describe the link itself if its target does not exist
                }
            }
            return attributes;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return null;
        }
    }

    private static Object newFileEntry(final SqueakImageContext image, final Attributes attributes, final String fileName) {
        final Long creationTime = MiscUtils.toSqueakSecondsLocal(attributes.get(TruffleFile.CREATION_TIME).to(TimeUnit.SECONDS));
        final Long lastModifiedTime = MiscUtils.toSqueakSecondsLocal(attributes.get(TruffleFile.LAST_MODIFIED_TIME).to(TimeUnit.SECONDS));
        final Boolean isDirectory = attributes.get(TruffleFile.IS_DIRECTORY);
        final Long size = attributes.get(TruffleFile.SIZE);
        return image.asArrayOfObjects(image.asUtf8ByteString(fileName), creationTime, lastModifiedTime, isDirectory, size);
    }

    private static void log(final String message, final Throwable e) {
        LogUtils.IO.log(Level.WARNING, message, e);
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryCreate")
    protected abstract static class PrimDirectoryCreateNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "fullPath.isByteType()")
        protected static final Object doCreate(final Object receiver, final NativeObject fullPath,
                        @Bind final SqueakImageContext image) {
            try {
                asPublicTruffleFile(image, fullPath).createDirectory();
            } catch (FileAlreadyExistsException | NoSuchFileException e) {
                throw PrimitiveFailed.andTransferToInterpreter(); // the file exists or its parent does not
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                log("Failed to create directory", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryDelete")
    protected abstract static class PrimDirectoryDeleteNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "fullPath.isByteType()")
        protected static final Object doDelete(final Object receiver, final NativeObject fullPath,
                        @Bind final SqueakImageContext image) {
            final TruffleFile file = asPublicTruffleFile(image, fullPath);
            if (!file.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            try {
                file.delete();
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                log("Failed to delete directory", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryDelimitor")
    protected abstract static class PrimDirectoryDelimitorNode extends AbstractPrimitiveNode implements Primitive0 {

        @Specialization
        protected static final char doDelimitor(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.env.getFileNameSeparator().charAt(0);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryEntry")
    protected abstract static class PrimDirectoryEntryNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {

        @TruffleBoundary(transferToInterpreterOnException = false)
        @Specialization(guards = {"fullPath.isByteType()", "fName.isByteType()"})
        protected static final Object doEntry(@SuppressWarnings("unused") final Object receiver, final NativeObject fullPath, final NativeObject fName,
                        @Bind final SqueakImageContext image) {
            final String pathName = fullPath.asStringFromUtf8Unsafe();
            final String fileName = fName.asStringFromUtf8Unsafe();
            final String path;
            if (".".equals(fileName)) {
                path = pathName;
            } else if (OS.isWindows() && pathName.isEmpty() && fileName.endsWith(":")) {
                path = fileName + "\\";
            } else {
                path = pathName + image.env.getFileNameSeparator() + fileName;
            }
            final TruffleFile file;
            try {
                file = asPublicTruffleFile(image, path);
            } catch (final InvalidPathException e) {
                return NilObject.SINGLETON;
            }
            return newFileEntry(image, file, fileName);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryLookup")
    protected abstract static class PrimDirectoryLookupNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = {"longIndex > 0", "nativePathName.isByteType()", "nativePathName.getByteLength() == 0"})
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final Object doLookupEmptyString(@SuppressWarnings("unused") final Object receiver, @SuppressWarnings("unused") final NativeObject nativePathName, final long longIndex,
                        @Bind final SqueakImageContext image) {
            assert OS.isWindows() : "Unexpected empty path on a non-Windows system.";
            final ArrayList<TruffleFile> fileList = new ArrayList<>();
            // TODO: avoid to use Path and FileSystems here.
            for (final Path path : FileSystems.getDefault().getRootDirectories()) {
                fileList.add(image.env.getPublicTruffleFile(path.toUri()));
            }
            final int index = (int) longIndex - 1;
            if (index < fileList.size()) {
                final TruffleFile file = fileList.get(index);
                // Use getPath here, getName returns empty string on root path.
                // Squeak strips the trailing backslash from C:\ on Windows.
                return newFileEntry(image, file, file.getPath().replace("\\", ""));
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Specialization(guards = {"index > 0", "nativePathName.isByteType()", "nativePathName.getByteLength() > 0"})
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final Object doLookup(@SuppressWarnings("unused") final Object receiver, final NativeObject nativePathName, final long index,
                        @Bind final SqueakImageContext image) {
            String pathName = nativePathName.asStringFromUtf8Unsafe();
            if (OS.isWindows() && !pathName.endsWith("\\")) {
                pathName += "\\"; // new File("C:") will fail, we need to add a trailing backslash.
            }
            final DirectoryListing listing = image.directoryListing;
            final boolean isNextLookup = index > 1 && index == listing.nextIndex && pathName.equals(listing.pathName);
            if (!(isNextLookup && listing.files != null)) {
                /* Skip the files of previous lookups, or as many files as the index requires. */
                final long numFilesToSkip = isNextLookup ? listing.numFilesRead : index - 1;
                listing.clear();
                final TruffleFile directory = asPublicTruffleFile(image, pathName);
                if (!directory.isDirectory()) {
                    throw PrimitiveFailed.GENERIC_ERROR;
                }
                try (DirectoryStream<TruffleFile> stream = directory.newDirectoryStream()) {
                    if (index == 1) {
                        /* Do not read the entire directory, the first entry is often all that is needed. */
                        int numFilesRead = 0;
                        for (final TruffleFile file : stream) {
                            numFilesRead++;
                            final Attributes attributes = readEntryAttributes(file);
                            if (attributes != null) {
                                listing.pathName = pathName;
                                listing.nextIndex = 2;
                                listing.numFilesRead = numFilesRead;
                                return newFileEntry(image, attributes, file.getName());
                            }
                        }
                        return NilObject.SINGLETON;
                    }
                    final ArrayList<TruffleFile> files = new ArrayList<>();
                    for (final TruffleFile file : stream) {
                        files.add(file);
                    }
                    listing.pathName = pathName;
                    listing.files = files.toArray(new TruffleFile[0]);
                    listing.numFilesRead = (int) Math.min(numFilesToSkip, listing.files.length);
                } catch (IOException | DirectoryIteratorException | UnsupportedOperationException | SecurityException e) {
                    /* Iterating over a directory signals I/O errors with a DirectoryIteratorException. */
                    log("Failed to access directory", e);
                    throw PrimitiveFailed.GENERIC_ERROR;
                }
            }
            while (listing.numFilesRead < listing.files.length) {
                final TruffleFile file = listing.files[listing.numFilesRead++];
                final Attributes attributes = readEntryAttributes(file);
                if (attributes != null) { // otherwise, the file has been deleted in the meantime
                    listing.nextIndex = index + 1;
                    return newFileEntry(image, attributes, file.getName());
                }
            }
            listing.clear();
            return NilObject.SINGLETON;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"index <= 0"})
        protected static final Object doNil(final Object receiver, final NativeObject nativePathName, final long index) {
            return NilObject.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectoryGetMacTypeAndCreator")
    protected abstract static class PrimDirectoryGetMacTypeAndCreatorNode extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @SuppressWarnings("unused")
        @Specialization
        protected static final Object doNothing(final Object receiver, final NativeObject fileName, final NativeObject typeString, final NativeObject creatorString) {
            /*
             * Get the Macintosh file type and creator info for the file with the given name. Fails
             * if the file does not exist or if the type and creator type arguments are not strings
             * of length 4. This primitive is Mac specific; it is a noop on other platforms.
             */
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDirectorySetMacTypeAndCreator")
    protected abstract static class PrimDirectorySetMacTypeAndCreatorNode extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @SuppressWarnings("unused")
        @Specialization
        protected static final Object doNothing(final Object receiver, final NativeObject fileName, final NativeObject typeString, final NativeObject creatorString) {
            /*
             * Set the Macintosh file type and creator info for the file with the given name. Fails
             * if the file does not exist or if the type and creator type arguments are not strings
             * of length 4. Does nothing on other platforms (where the underlying primitive is a
             * noop).
             */
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileAtEnd")
    protected abstract static class PrimFileAtEndNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final boolean doAtEnd(@SuppressWarnings("unused") final Object receiver, final PointersObject fd) {
            return BooleanObject.wrap(atEndOrPrimFail(getChannelOrPrimFail(fd)));
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static boolean atEndOrPrimFail(final SeekableByteChannel channel) {
            try {
                return channel.position() >= channel.size();
            } catch (final IOException e) {
                log("Failed to check atEnd", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        /* Like feof, stdin is at its end only after reading from it has reached the end. */
        @SuppressWarnings("unused")
        @Specialization(guards = "isStdinFileDescriptor(fd)")
        protected static final boolean doAtEndStdin(final Object receiver, final PointersObject fd,
                        @Bind final SqueakImageContext image) {
            return BooleanObject.wrap(image.stdinAtEnd);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStdioFileDescriptor(fd)", "!isStdinFileDescriptor(fd)"})
        protected static final Object doAtEndStdio(final Object receiver, final PointersObject fd) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileClose")
    protected abstract static class PrimFileCloseNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final Object doClose(final Object receiver, final PointersObject fd) {
            final Object channelOrNil = getChannelOrNil(fd);
            if (channelOrNil instanceof final SeekableByteChannel channel) {
                closeFailsafe(channel);
            } else {
                assert channelOrNil == NilObject.SINGLETON;
            }
            return receiver;
        }

        @TruffleBoundary
        private static void closeFailsafe(final SeekableByteChannel channel) {
            try {
                channel.close();
            } catch (final IOException e) {
                log("Failed to close file", e);
            }
        }

        @Specialization(guards = "isStdioFileDescriptor(fd)")
        protected static final Object doCloseStdio(final Object receiver, @SuppressWarnings("unused") final PointersObject fd) {
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileDelete")
    protected abstract static class PrimFileDeleteNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "nativeFileName.isByteType()")
        protected static final Object doDelete(final Object receiver, final NativeObject nativeFileName,
                        @Bind final SqueakImageContext image) {
            try {
                asPublicTruffleFile(image, nativeFileName).delete();
            } catch (final NoSuchFileException e) {
                throw PrimitiveFailed.andTransferToInterpreter(); // the file does not exist
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                log("Failed to delete file", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileFlush")
    protected abstract static class PrimFileFlushNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStdoutFileDescriptor(fd)"})
        protected static final Object doFlushStdout(final Object receiver, final PointersObject fd,
                        @Bind final SqueakImageContext image) {
            flushStdioOrFail(image.env.out());
            return receiver;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStderrFileDescriptor(fd)"})
        protected static final Object doFlushStderr(final Object receiver, final PointersObject fd,
                        @Bind final SqueakImageContext image) {
            flushStdioOrFail(image.env.err());
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void flushStdioOrFail(final OutputStream outputStream) {
            try {
                outputStream.flush();
            } catch (final IOException e) {
                log("Failed to flush OutputStream", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final Object doFlush(final Object receiver, final PointersObject fd) {
            if (getChannelOrNil(fd) instanceof final BufferedFileChannel channel) {
                flushChannelOrFail(channel);
            }
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void flushChannelOrFail(final BufferedFileChannel channel) {
            try {
                channel.flush();
            } catch (final IOException e) {
                log("Failed to flush file", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileGetPosition")
    protected abstract static class PrimFileGetPositionNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doGet(@SuppressWarnings("unused") final Object receiver, final PointersObject fd) {
            try {
                return getChannelOrPrimFail(fd).position();
            } catch (final IOException e) {
                log("Failed to get file position", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "isStdioFileDescriptor(fd)")
        protected static final long doStdioGet(final Object receiver, final PointersObject fd) {
            return 0L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileOpen")
    protected abstract static class PrimFileOpenNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = "nativeFileName.isByteType()")
        protected static final Object doOpen(@SuppressWarnings("unused") final Object receiver, final NativeObject nativeFileName, final boolean writableFlag,
                        @Bind final SqueakImageContext image) {
            return createFileHandleOrPrimFail(image, asPublicTruffleFile(image, nativeFileName), writableFlag);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileRead")
    protected abstract static class PrimFileReadNode extends AbstractFilePluginPrimitiveNode implements Primitive4WithFallback {

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "target.isByteType()", "inBounds(startIndex, count, target.getByteLength())"})
        protected static final long doReadBytes(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final NativeObject target, final long startIndex, final long count) {
            final long read = readFrom(getChannelOrPrimFail(fd), target.getByteStorage(), (int) startIndex - 1, (int) count);
            return Math.max(read, 0L); // `read` can be `-1`, Squeak expects zero.
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long readFrom(final SeekableByteChannel channel, final byte[] bytes, final int startIndex, final int count) {
            try {
                return channel.read(ByteBuffer.wrap(bytes, startIndex, count));
            } catch (final IOException e) {
                log("Failed to read from channel", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "target.isIntType()", "inBounds(startIndex, count, target.getIntLength())"})
        protected static final long doReadInts(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final NativeObject target, final long startIndex, final long count) {
            return readInts(getChannelOrPrimFail(fd), target.getIntStorage(), (int) startIndex - 1, (int) count);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long readInts(final SeekableByteChannel channel, final int[] ints, final int startIndex, final int count) {
            final ByteBuffer buffer = allocateIntTransferBuffer(count);
            int readInts = 0;
            try {
                if (count == 0) {
                    channel.read(buffer); // fails for closed channels, like reading zero bytes
                }
                while (readInts < count) {
                    buffer.clear().limit(Math.min(count - readInts, MAX_INTS_PER_TRANSFER) * Integer.BYTES);
                    while (buffer.hasRemaining() && channel.read(buffer) > 0) {
                        // Continue after short reads, an int may otherwise be read only in part.
                    }
                    final int numInts = buffer.position() / Integer.BYTES;
                    buffer.flip().asIntBuffer().get(ints, startIndex + readInts, numInts);
                    readInts += numInts;
                    if (buffer.limit() < buffer.capacity() || numInts == 0) {
                        break; // end of file
                    }
                }
            } catch (final IOException e) {
                log("Failed to read from channel", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return readInts;
        }

        @Specialization(guards = {"isStdinFileDescriptor(fd)", "target.isByteType()", "inBounds(startIndex, count, target.getByteLength())"})
        protected static final long doReadBytesFromStdin(@SuppressWarnings("unused") final Object receiver, @SuppressWarnings("unused") final PointersObject fd, final NativeObject target,
                        final long startIndex, final long count,
                        @Bind final SqueakImageContext image) {
            return readFromStdin(image, target.getByteStorage(), (int) startIndex - 1, (int) count);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long readFromStdin(final SqueakImageContext image, final byte[] bytes, final int startIndex, final int count) {
            if (count == 0) {
                return 0L;
            }
            final InputStream in = image.env.in();
            try {
                final int read = in.read(bytes, startIndex, count);
                if (read < 0) {
                    image.stdinAtEnd = true;
                    return 0L;
                }
                return read;
            } catch (final IOException e) {
                log("Failed to read from stdin", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStdioFileDescriptor(fd)", "!isStdinFileDescriptor(fd)"})
        protected static final Object doReadStdio(final Object receiver, final PointersObject fd, final NativeObject target, final long startIndex, final long longCount) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileRename")
    protected abstract static class PrimFileRenameNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = {"oldName.isByteType()", "newName.isByteType()"})
        protected static final Object doRename(final Object receiver, final NativeObject oldName, final NativeObject newName,
                        @Bind final SqueakImageContext image) {
            try {
                asPublicTruffleFile(image, oldName).move(asPublicTruffleFile(image, newName));
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                log("Failed to move file", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileSetPosition")
    protected abstract static class PrimFileSetPositionNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final Object doSet(final Object receiver, final PointersObject fd, final long position) {
            setPosition(getChannelOrPrimFail(fd), position);
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void setPosition(final SeekableByteChannel channel, final long position) {
            try {
                channel.position(position);
            } catch (IllegalArgumentException | IOException e) {
                log("Failed to set position", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "isStdioFileDescriptor(fd)")
        protected static final Object doSetStdio(final Object receiver, final PointersObject fd, final long position) {
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileSize")
    protected abstract static class PrimFileSizeNode extends AbstractFilePluginPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final long doSize(@SuppressWarnings("unused") final Object receiver, final PointersObject fd) {
            return getSize(getChannelOrPrimFail(fd));
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long getSize(final SeekableByteChannel channel) {
            if (!channel.isOpen()) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            try {
                return channel.size();
            } catch (final IOException e) {
                log("Failed to get file size", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "isStdioFileDescriptor(fd)")
        protected static final long doSizeStdio(final Object receiver, final PointersObject fd) {
            return 0L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileStdioHandles")
    protected abstract static class PrimFileStdioHandlesNode extends AbstractFilePluginPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object getHandles(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.asArrayOfObjects(createStdioFileHandle(image, STDIO_HANDLES.IN),
                            createStdioFileHandle(image, STDIO_HANDLES.OUT),
                            createStdioFileHandle(image, STDIO_HANDLES.ERROR));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileTruncate")
    protected abstract static class PrimFileTruncateNode extends AbstractFilePluginPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "!isStdioFileDescriptor(fd)")
        protected static final Object doTruncate(final Object receiver, final PointersObject fd, final long to) {
            truncate(getChannelOrPrimFail(fd), to);
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void truncate(final SeekableByteChannel channel, final long to) {
            try {
                if (to > channel.size()) {
                    /* Channels cannot be extended by truncating, write the new last byte instead. */
                    final long position = channel.position();
                    try {
                        channel.position(to - 1);
                        channel.write(ByteBuffer.allocate(1));
                    } finally {
                        channel.position(position); // also if the file cannot be extended
                    }
                } else {
                    channel.truncate(to);
                }
            } catch (final NonWritableChannelException e) {
                throw PrimitiveFailed.GENERIC_ERROR; // file was opened read-only
            } catch (IllegalArgumentException | IOException e) {
                log("Failed to truncate file", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "isStdioFileDescriptor(fd)")
        protected static final Object doTruncateStdio(final Object receiver, final PointersObject fd, final long to) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @ImportStatic({FloatObject.class})
    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFileWrite")
    protected abstract static class PrimFileWriteNode extends AbstractFilePluginPrimitiveNode implements Primitive4WithFallback {

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "content.isByteType()", "inBounds(startIndex, count, content.getByteLength())"})
        protected static final long doWriteByte(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final NativeObject content, final long startIndex, final long count) {
            return fileWriteFromAt(fd, count, content.getByteStorage(), startIndex, 1);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStdoutFileDescriptor(fd)", "content.isByteType()", "inBounds(startIndex, count, content.getByteLength())"})
        protected static final long doWriteByteToStdout(final Object receiver, final PointersObject fd, final NativeObject content, final long startIndex, final long count,
                        @Bind final SqueakImageContext image) {
            writeToOutputStream(image.env.out(), content.getByteStorage(), (int) (startIndex - 1), (int) count);
            return count;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"isStderrFileDescriptor(fd)", "content.isByteType()", "inBounds(startIndex, count, content.getByteLength())"})
        protected static final long doWriteByteToStderr(final Object receiver, final PointersObject fd, final NativeObject content, final long startIndex, final long count,
                        @Bind final SqueakImageContext image) {
            writeToOutputStream(image.env.err(), content.getByteStorage(), (int) (startIndex - 1), (int) count);
            return count;
        }

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "content.isIntType()", "inBounds(startIndex, count, content.getIntLength())"})
        protected static final long doWriteInt(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final NativeObject content, final long startIndex, final long count) {
            return writeInts(getChannelOrPrimFail(fd), content.getIntStorage(), (int) startIndex - 1, (int) count);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long writeInts(final SeekableByteChannel channel, final int[] ints, final int startIndex, final int count) {
            final ByteBuffer buffer = allocateIntTransferBuffer(count);
            int writtenInts = 0;
            try {
                if (count == 0) {
                    channel.write(buffer); // fails for closed or read-only channels, like writing zero bytes
                }
                while (writtenInts < count) {
                    final int numInts = Math.min(count - writtenInts, MAX_INTS_PER_TRANSFER);
                    buffer.clear().limit(numInts * Integer.BYTES);
                    buffer.asIntBuffer().put(ints, startIndex + writtenInts, numInts);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    writtenInts += numInts;
                }
            } catch (final NonWritableChannelException e) {
                throw PrimitiveFailed.GENERIC_ERROR; // file was opened read-only
            } catch (final IOException e) {
                log("Failed to write to file", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return writtenInts;
        }

        @Specialization(guards = {"isStdoutFileDescriptor(fd) || isStderrFileDescriptor(fd)", "content.isIntType()", "inBounds(startIndex, count, content.getIntLength())"})
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doWriteIntToStdio(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final NativeObject content, final long startIndex, final long count,
                        @Bind final SqueakImageContext image) {
            /* Write the words as they are (e.g., for WideStrings), like fwrite() does in other VMs. */
            final int[] ints = content.getIntStorage();
            final byte[] bytes = new byte[(int) count * Integer.BYTES];
            for (int i = 0; i < count; i++) {
                VarHandleUtils.putInt(bytes, i, ints[(int) (startIndex - 1 + i)]);
            }
            writeToOutputStream(isStdoutFileDescriptor(fd) ? image.env.out() : image.env.err(), bytes, 0, bytes.length);
            return count;
        }

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "inBounds(startIndex, count, WORD_LENGTH)"})
        protected static final long doWriteDouble(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final double content, final long startIndex, final long count) {
            return fileWriteFromAt(fd, count, toWords(content), startIndex, Integer.BYTES);
        }

        @Specialization(guards = {"!isStdioFileDescriptor(fd)", "inBounds(startIndex, count, WORD_LENGTH)"})
        protected static final long doWriteFloatObject(@SuppressWarnings("unused") final Object receiver, final PointersObject fd, final FloatObject content, final long startIndex, final long count) {
            return fileWriteFromAt(fd, count, toWords(content.getValue()), startIndex, Integer.BYTES);
        }

        /* A Float consists of two 32-bit words, which are written in memory order. */
        private static byte[] toWords(final double value) {
            final byte[] bytes = new byte[Long.BYTES];
            VarHandleUtils.putLong(bytes, 0, Double.doubleToRawLongBits(value));
            return bytes;
        }

        private static long fileWriteFromAt(final PointersObject fd, final long count, final byte[] bytes, final long startIndex, final int elementSize) {
            final int offset = (int) (startIndex - 1) * elementSize;
            final int length = (int) count * elementSize;
            final int written = fileWriteFromAtInternal(getChannelOrPrimFail(fd), bytes, offset, length);
            return written / elementSize;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static int fileWriteFromAtInternal(final SeekableByteChannel channel, final byte[] bytes, final int offset, final int length) {
            try {
                return channel.write(ByteBuffer.wrap(bytes, offset, length));
            } catch (final NonWritableChannelException e) {
                throw PrimitiveFailed.GENERIC_ERROR; // file was opened read-only
            } catch (final IOException e) {
                log("Failed to write to file", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void writeToOutputStream(final OutputStream outputStream, final byte[] content, final int offset, final int length) {
            try {
                outputStream.write(content, offset, length);
            } catch (final IOException e) {
                log("Failed to write to OutputStream", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetWorkingDirectory")
    protected abstract static class PrimGetWorkingDirectoryNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        public static final NativeObject getWorkingDirectory(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.asUtf8ByteString(image.env.getCurrentWorkingDirectory().getPath());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveHasFileAccess")
    protected abstract static class PrimHasFileAccessNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final boolean hasFileAccess(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return BooleanObject.wrap(image.env.isFileIOAllowed());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSetWorkingDirectory")
    protected abstract static class PrimSetWorkingDirectoryNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "path.isByteType()")
        protected static final Object setWorkingDirectory(final Object receiver, final NativeObject path,
                        @Bind final SqueakImageContext image) {
            setWorkingDirectoryOrFail(image, path);
            return receiver;
        }

        public static final void setWorkingDirectoryOrFail(final SqueakImageContext image, final NativeObject path) {
            final Env env = image.env;
            try {
                /* The working directory must be an absolute path to a directory. */
                final TruffleFile file = env.getPublicTruffleFile(path.asStringFromUtf8Unsafe()).getAbsoluteFile();
                if (!file.isDirectory()) {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
                env.setCurrentWorkingDirectory(file);
                /* A listing of a relative path must not continue in the previous directory. */
                image.directoryListing.clear();
            } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException e) {
                log("Failed to set working directory", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }
}
