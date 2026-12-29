/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import de.hpi.swa.trufflesqueak.io.BufferedFileChannel;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.util.OS;

public final class FilePluginTest extends AbstractSqueakTestCaseWithImage {
    private Path directory;

    @Before
    public void createDirectory() throws IOException {
        directory = Files.createTempDirectory("trufflesqueak-fileplugin").toRealPath();
    }

    @After
    public void deleteDirectory() throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /** Evaluates {@code code}, in which {@code f} is a StandardFileStream for calling primitives. */
    private static Object evaluateWithStream(final String code) {
        return evaluate("| f | f := StandardFileStream new. [" + code + "] on: Error do: [:e | #failed]");
    }

    private static void assertTrueWithStream(final String code) {
        assertEquals(true, evaluateWithStream(code));
    }

    private static void patchWorkingDirectoryMethods() {
        patchMethod("Object", "tsSetWorkingDirectory:", "tsSetWorkingDirectory: aPath <primitive: ''primitiveSetWorkingDirectory'' module: ''FilePlugin''> ^ #failed");
        patchMethod("Object", "tsGetWorkingDirectory", "tsGetWorkingDirectory <primitive: ''primitiveGetWorkingDirectory'' module: ''FilePlugin''> ^ #failed");
    }

    private String path(final String name) {
        return "'" + directory.resolve(name) + "'";
    }

    @Test
    public void testWriteAndTruncateFailOnReadOnlyHandle() throws IOException {
        final Path file = Files.writeString(directory.resolve("readonly.txt"), "abc");
        assertTrueWithStream("| id | id := f primOpen: " + path("readonly.txt") + " writable: false. " +
                        "[([f primWrite: id from: 'xyz' startingAt: 1 count: 3. false] on: Error do: [:e | true]) and: [" +
                        "[f primTruncate: id to: 0. false] on: Error do: [:e | true]]] ensure: [f primClose: id]");
        assertEquals("abc", Files.readString(file));
    }

    /** A Float has two 32-bit words; the OpenSmalltalk VM writes them in memory order. */
    @Test
    public void testWriteFloat() throws IOException {
        assertEquals(4L, evaluateWithStream("| id | id := f primOpen: " + path("float.bin") + " writable: true. " +
                        "[(f primWrite: id from: 1.0e300 startingAt: 1 count: 2) + (f primWrite: id from: 1.0e300 startingAt: 2 count: 1) + " +
                        "(f primWrite: id from: 1.5 startingAt: 1 count: 1)] ensure: [f primClose: id]"));
        assertArrayEquals(new byte[]{(byte) 0x9c, 0x75, 0x00, (byte) 0x88, 0x3c, (byte) 0xe4, 0x37, 0x7e, 0x3c, (byte) 0xe4, 0x37, 0x7e, 0, 0, 0, 0},
                        Files.readAllBytes(directory.resolve("float.bin")));
        assertEquals(true, evaluateWithStream("| id | id := f primOpen: " + path("float.bin") + " writable: true. " +
                        "[[f primWrite: id from: 1.0e300 startingAt: 2 count: 2. false] on: Error do: [:e | true]] ensure: [f primClose: id]"));
    }

    @Test
    public void testSetWorkingDirectory() throws IOException {
        Files.createDirectory(directory.resolve("sub"));
        Files.createFile(directory.resolve("file.txt"));
        patchWorkingDirectoryMethods();
        final String original = ((NativeObject) evaluate("nil tsGetWorkingDirectory")).asStringFromUtf8Unsafe();
        try {
            assertEquals(true, evaluate("(nil tsSetWorkingDirectory: " + path("file.txt") + ") == #failed"));
            assertEquals(true, evaluate("(nil tsSetWorkingDirectory: " + path("missing") + ") == #failed"));
            assertEquals(true, evaluate("(nil tsSetWorkingDirectory: " + path("") + ") isNil"));
            /* Relative paths are resolved against the current working directory. */
            assertEquals(true, evaluate("(nil tsSetWorkingDirectory: 'sub') isNil"));
            assertEquals(directory.resolve("sub").toString(), ((NativeObject) evaluate("nil tsGetWorkingDirectory")).asStringFromUtf8Unsafe());
        } finally {
            evaluate("nil tsSetWorkingDirectory: '" + original + "'");
        }
    }

    /** Like the OpenSmalltalk VM, describe and delete symbolic links without a target. */
    @Test
    public void testBrokenSymbolicLink() throws IOException {
        assumeFalse("Creating symbolic links requires privileges on Windows", OS.isWindows());
        Files.createFile(directory.resolve("a"));
        Files.createFile(directory.resolve("b"));
        final Path link = Files.createSymbolicLink(directory.resolve("broken"), directory.resolve("missing"));
        final String entries = "((1 to: 4) collect: [:i | (FileDirectory default primLookupEntryIn: " + path("") + " index: i) ifNotNil: [:entry | entry first]])";
        assertEquals(true, evaluate("| e | e := " + entries + ". e last isNil and: [e allButLast asSet = #('a' 'b' 'broken') asSet]"));
        assertEquals(true, evaluate("(FileDirectory default primLookupEntryIn: " + path("") + " name: 'broken') first = 'broken'"));
        assertTrueWithStream("(FileDirectory default primDeleteFileNamed: " + path("broken") + ") notNil");
        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
    }

    /** Relative paths are resolved against the current working directory. */
    @Test
    public void testRelativePaths() {
        patchWorkingDirectoryMethods();
        final String original = ((NativeObject) evaluate("nil tsGetWorkingDirectory")).asStringFromUtf8Unsafe();
        try {
            evaluate("nil tsSetWorkingDirectory: " + path(""));
            assertTrueWithStream("(FileDirectory default primCreateDirectory: 'relative') notNil");
            assertTrueWithStream("| id | id := f primOpen: 'relative.txt' writable: true. f primWrite: id from: 'abc' startingAt: 1 count: 3. f primClose: id. true");
            assertTrueWithStream("| id | id := f primOpen: 'relative.txt' writable: false. [(f primSize: id) = 3] ensure: [f primClose: id]");
            assertTrueWithStream("(f primOpen: 'missing.txt' writable: false) isNil");
            assertTrueWithStream("(f primOpen: 'missing/file.txt' writable: true) isNil");
            assertTrueWithStream("[FileDirectory default primCreateDirectory: 'missing/directory'. false] on: Error do: [:e | true]");
            assertTrue(Files.isDirectory(directory.resolve("relative")));
            assertTrue(Files.isRegularFile(directory.resolve("relative.txt")));
            assertTrueWithStream("[FileDirectory default primCreateDirectory: 'relative'. false] on: Error do: [:e | true]");
            assertTrueWithStream("[FileDirectory default primCreateDirectory: 'relative.txt'. false] on: Error do: [:e | true]");
            assertTrueWithStream("(FileDirectory default primLookupEntryIn: '.' name: 'relative.txt') first = 'relative.txt'");
            assertTrueWithStream("(FileDirectory default primLookupEntryIn: '.' name: 'relative') fourth");
            assertTrueWithStream("(FileDirectory default primLookupEntryIn: '.' name: 'missing.txt') isNil");
            assertTrueWithStream("((1 to: 2) collect: [:i | (FileDirectory default primLookupEntryIn: '.' index: i) first]) asSet = #('relative' 'relative.txt') asSet");
            assertTrueWithStream("[FileDirectory default primDeleteDirectory: 'relative.txt'. false] on: Error do: [:e | true]");
            assertTrueWithStream("FileDirectory default primDeleteDirectory: 'relative'. true");
            assertFalse(Files.exists(directory.resolve("relative")));
            assertTrueWithStream("(FileDirectory default primDeleteFileNamed: 'relative.txt') notNil");
            assertTrueWithStream("(FileDirectory default primDeleteFileNamed: 'missing.txt') isNil");
            assertFalse(Files.exists(directory.resolve("relative.txt")));
        } finally {
            evaluate("nil tsSetWorkingDirectory: '" + original + "'");
        }
    }

    @Test
    public void testDirectoryDelete() throws IOException {
        final Path file = Files.createFile(directory.resolve("file.txt"));
        final Path subdirectory = Files.createDirectory(directory.resolve("sub"));
        assertTrueWithStream("[FileDirectory default primDeleteDirectory: " + path("file.txt") + ". false] on: Error do: [:e | true]");
        assertTrueWithStream("[FileDirectory default primDeleteDirectory: " + path("missing") + ". false] on: Error do: [:e | true]");
        assertTrueWithStream("FileDirectory default primDeleteDirectory: " + path("sub") + ". true");
        assertTrue(Files.exists(file));
        assertFalse(Files.exists(subdirectory));
    }

    /** Like ftruncate in the OpenSmalltalk VM, truncating to a larger size extends the file. */
    @Test
    public void testTruncate() throws IOException {
        final Path file = Files.writeString(directory.resolve("truncate.txt"), "abcdef");
        assertTrueWithStream("| id | id := f primOpen: " + path("truncate.txt") + " writable: true. [f primSetPosition: id to: 2. f primTruncate: id to: 4. " +
                        "(f primSize: id) = 4 and: [(f primGetPosition: id) = 2]] ensure: [f primClose: id]");
        assertEquals("abcd", Files.readString(file));
        assertTrueWithStream("| id | id := f primOpen: " + path("truncate.txt") + " writable: true. [f primSetPosition: id to: 2. f primTruncate: id to: 8. " +
                        "(f primSize: id) = 8 and: [(f primGetPosition: id) = 2]] ensure: [f primClose: id]");
        assertArrayEquals(new byte[]{'a', 'b', 'c', 'd', 0, 0, 0, 0}, Files.readAllBytes(file));
        /* The position does not change if the file cannot be extended. */
        assertTrueWithStream("| id | id := f primOpen: " + path("truncate.txt") + " writable: false. [f primSetPosition: id to: 2. " +
                        "([f primTruncate: id to: 100. false] on: Error do: [:e | true]) and: [(f primGetPosition: id) = 2]] ensure: [f primClose: id]");
        assertEquals(8, Files.size(file));
    }

    @Test
    public void testReadAndWriteWords() throws IOException {
        /* More words than are transferred at once, followed by an incomplete word. */
        final int numWords = 40_000;
        assertTrueWithStream("| id words | words := WordArray new: " + (numWords + 2) + ". 1 to: words size do: [:i | words at: i put: i * 16r10001]. " +
                        "id := f primOpen: " + path("words.bin") + " writable: true. " +
                        "[(f primWrite: id from: words startingAt: 2 count: " + numWords + ") = " + numWords + " and: [" +
                        "(f primWrite: id from: #[1 2 3] startingAt: 1 count: 3) = 3]] ensure: [f primClose: id]");
        final byte[] bytes = Files.readAllBytes(directory.resolve("words.bin"));
        assertEquals(numWords * 4 + 3, bytes.length);
        assertArrayEquals(new byte[]{2, 0, 2, 0, 3, 0, 3, 0}, Arrays.copyOf(bytes, 8));
        assertTrueWithStream("| id words | words := WordArray new: " + (numWords + 3) + ". " +
                        "id := f primOpen: " + path("words.bin") + " writable: false. " +
                        "[(f primRead: id into: words startingAt: 2 count: " + (numWords + 2) + ") = " + numWords + " and: [" +
                        "(words at: 1) = 0 and: [(words at: 2) = 16r20002 and: [(words at: " + (numWords + 1) + ") = (" + (numWords + 1) + " * 16r10001) and: [" +
                        "(words at: " + (numWords + 2) + ") = 0 and: [f primAtEnd: id]]]]]] ensure: [f primClose: id]");
        /* Reading or writing zero elements fails like for bytes if the handle does not allow it. */
        for (final String empty : new String[]{"(WordArray new: 0)", "(ByteArray new: 0)"}) {
            assertTrueWithStream("| id | id := f primOpen: " + path("words.bin") + " writable: false. " +
                            "[(f primRead: id into: " + empty + " startingAt: 1 count: 0) = 0 and: [" +
                            "[f primWrite: id from: " + empty + " startingAt: 1 count: 0. false] on: Error do: [:e | true]]] ensure: [f primClose: id]");
            assertTrueWithStream("| id | id := f primOpen: " + path("words.bin") + " writable: true. " +
                            "[(f primWrite: id from: " + empty + " startingAt: 1 count: 0) = 0] ensure: [f primClose: id]");
            assertTrueWithStream("| id | id := f primOpen: " + path("words.bin") + " writable: true. f primClose: id. " +
                            "([f primRead: id into: " + empty + " startingAt: 1 count: 0. false] on: Error do: [:e | true]) and: [" +
                            "[f primWrite: id from: " + empty + " startingAt: 1 count: 0. false] on: Error do: [:e | true]]");
        }
    }

    @Test
    public void testDirectoryLookup() throws IOException {
        final int numFiles = 50;
        for (int i = 1; i <= numFiles; i++) {
            Files.createFile(directory.resolve("file" + i));
        }
        final String lookup = "(FileDirectory default primLookupEntryIn: " + path("") + " index: ";
        final String allNames = "(((1 to: " + numFiles + ") collect: [:i | " + lookup + "i) first]) asSet = ((1 to: " + numFiles + ") collect: [:i | 'file', i printString]) asSet)";
        /* Consecutive lookups, twice to start over. */
        assertEquals(true, evaluate(allNames + " and: [" + lookup + (numFiles + 1) + ") isNil and: [" + lookup + (numFiles + 2) + ") isNil and: [" + allNames + "]]]"));
        /* Lookups in arbitrary order and interleaved with another directory. */
        assertEquals(true, evaluate("(((" + numFiles + " to: 1 by: -1) collect: [:i | (FileDirectory default primLookupEntryIn: '" + directory.getParent() + "' index: 2). " +
                        lookup + "i) first]) asSet size = " + numFiles + ") and: [" + lookup + "0) isNil]"));
        /* Files that are deleted or created during a listing do not end it or show up twice. */
        assertEquals(true, evaluate("| names | names := Set new. 1 to: 10 do: [:i | names add: " + lookup + "i) first]. names size = 10"));
        for (int i = 1; i <= numFiles; i += 2) {
            Files.delete(directory.resolve("file" + i));
        }
        Files.createFile(directory.resolve("new"));
        assertEquals(true, evaluate("| names entry index | names := Bag new. index := 10. [(entry := " + lookup + "(index := index + 1))) notNil] whileTrue: [names add: entry first]. " +
                        "names notEmpty and: [names asSet size = names size and: [names allSatisfy: [:name | (name allButFirst: 4) asInteger even]]]"));
        assertEquals((long) numFiles / 2 + 1, evaluate("(FileDirectory on: " + path("") + ") entries size"));
        assertEquals(true, evaluate(lookup.replace(path(""), path("missing")) + "1) == #badDirectoryPath"));
    }

    /** Small writes are buffered like in stdio and must be visible after flushing or closing. */
    @Test
    public void testBufferedWrites() throws IOException {
        final Path file = directory.resolve("buffered.txt");
        assertTrueWithStream("| id | id := f primOpen: " + path("buffered.txt") + " writable: true. " +
                        "[1 to: 3000 do: [:i | f primWrite: id from: 'ab' startingAt: 1 count: 2]. " +
                        "(f primGetPosition: id) = 6000 and: [(f primSize: id) = 6000 and: [(f primAtEnd: id) and: [" +
                        "f primSetPosition: id to: 5998. ((f primRead: id into: (ByteArray new: 4) startingAt: 1 count: 4) = 2) and: [" +
                        "f primSetPosition: id to: 1. f primWrite: id from: 'XY' startingAt: 1 count: 2. f primFlush: id. true]]]]] ensure: [f primClose: id]");
        final String contents = Files.readString(file);
        assertEquals(6000, contents.length());
        assertTrue(contents.startsWith("aXYbab") && contents.endsWith("abab"));
        assertTrueWithStream("| id | id := f primOpen: " + path("buffered.txt") + " writable: true. " +
                        "f primSetPosition: id to: 6000. f primWrite: id from: 'end' startingAt: 1 count: 3. f primClose: id. true");
        assertTrue(Files.readString(file).endsWith("abend"));
    }

    @Test
    public void testBufferedFileChannel() throws IOException {
        final Path expectedFile = directory.resolve("expected.bin");
        final Path actualFile = directory.resolve("actual.bin");
        final Random random = new Random(42);
        final StandardOpenOption[] options = {StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE};
        try (FileChannel expected = FileChannel.open(expectedFile, options); BufferedFileChannel actual = (BufferedFileChannel) BufferedFileChannel.wrap(FileChannel.open(actualFile, options), true)) {
            for (int i = 0; i < 20_000; i++) {
                switch (random.nextInt(12)) {
                    case 0, 1, 2, 3, 4, 5 -> {
                        final byte[] bytes = new byte[random.nextInt(8) == 0 ? random.nextInt(10_000) : random.nextInt(64)];
                        random.nextBytes(bytes);
                        assertEquals(expected.write(ByteBuffer.wrap(bytes)), actual.write(ByteBuffer.wrap(bytes)));
                    }
                    case 6, 7 -> {
                        final long position = random.nextInt((int) expected.size() + 100);
                        expected.position(position);
                        actual.position(position);
                    }
                    case 8, 9 -> {
                        final ByteBuffer expectedBytes = ByteBuffer.allocate(random.nextInt(6000));
                        final ByteBuffer actualBytes = ByteBuffer.allocate(expectedBytes.capacity());
                        assertEquals(expected.read(expectedBytes), actual.read(actualBytes));
                        assertArrayEquals(expectedBytes.array(), actualBytes.array());
                    }
                    case 10 -> {
                        assertEquals(0, actual.write(ByteBuffer.allocate(0)));
                        assertThrows(IllegalArgumentException.class, () -> actual.truncate(-1));
                        final long size = random.nextInt((int) expected.size() + 1);
                        expected.truncate(size);
                        actual.truncate(size);
                    }
                    default -> actual.flush();
                }
                assertEquals(expected.position(), actual.position());
                assertEquals(expected.size(), actual.size());
            }
        }
        assertArrayEquals(Files.readAllBytes(expectedFile), Files.readAllBytes(actualFile));
    }

    /** As documented in the image, renaming fails if a file with the new name exists. */
    @Test
    public void testRename() throws IOException {
        final Path oldFile = Files.writeString(directory.resolve("old.txt"), "old");
        final Path existingFile = Files.writeString(directory.resolve("existing.txt"), "existing");
        assertTrueWithStream("(FileDirectory default primRename: " + path("old.txt") + " to: " + path("existing.txt") + ") isNil");
        assertTrueWithStream("(FileDirectory default primRename: " + path("missing.txt") + " to: " + path("new.txt") + ") isNil");
        assertEquals("old", Files.readString(oldFile));
        assertEquals("existing", Files.readString(existingFile));
        assertTrueWithStream("(FileDirectory default primRename: " + path("old.txt") + " to: " + path("new.txt") + ") notNil");
        assertFalse(Files.exists(oldFile));
        assertEquals("old", Files.readString(directory.resolve("new.txt")));
    }

    /** OSProcess flushes files with its own primitive. */
    @Test
    public void testOSProcessFlush() {
        patchMethod("Object", "tsSQFileFlush:", "tsSQFileFlush: aHandle <primitive: ''primitiveSQFileFlush'' module: ''UnixOSProcessPlugin''> ^ #failed");
        assertTrueWithStream("| id reader before result after | id := f primOpen: " + path("flush.txt") + " writable: true. " +
                        "f primWrite: id from: 'abc' startingAt: 1 count: 3. reader := f primOpen: " + path("flush.txt") + " writable: false. " +
                        "before := f primSize: reader. result := nil tsSQFileFlush: id. after := f primSize: reader. " +
                        "f primClose: reader. f primClose: id. before = 0 and: [result = 0 and: [after = 3]]");
    }

    /** A listing of a relative path starts over when the working directory changes. */
    @Test
    public void testDirectoryLookupAfterChangingWorkingDirectory() throws IOException {
        for (final String name : new String[]{"a", "b"}) {
            final Path subdirectory = Files.createDirectory(directory.resolve(name));
            for (int i = 1; i <= 3; i++) {
                Files.createFile(subdirectory.resolve(name + i));
            }
        }
        patchWorkingDirectoryMethods();
        final String original = ((NativeObject) evaluate("nil tsGetWorkingDirectory")).asStringFromUtf8Unsafe();
        try {
            assertEquals(true, evaluate("| names | names := OrderedCollection new. nil tsSetWorkingDirectory: " + path("a") + ". " +
                            "1 to: 2 do: [:i | names add: (FileDirectory default primLookupEntryIn: '.' index: i) first]. " +
                            "nil tsSetWorkingDirectory: " + path("b") + ". " +
                            "names add: ((FileDirectory default primLookupEntryIn: '.' index: 3) ifNotNil: [:entry | entry first]). " +
                            "(names first: 2) asSet size = 2 and: [((names first: 2) allSatisfy: [:name | name first = $a]) and: [names last first = $b]]"));
        } finally {
            evaluate("nil tsSetWorkingDirectory: '" + original + "'");
        }
    }

    /** Named pipes cannot be sought and must not be buffered. */
    @Test
    public void testNamedPipe() throws IOException, InterruptedException {
        assumeFalse("No named pipes in the file system on Windows", OS.isWindows());
        final Path pipe = directory.resolve("pipe");
        assumeTrue("mkfifo is required", new ProcessBuilder("mkfifo", pipe.toString()).start().waitFor() == 0);
        /* Read what another thread writes. Opening a pipe blocks until both ends are open. */
        final Thread writer = new Thread(() -> {
            try {
                Files.write(pipe, new byte[]{'h', 'e', 'l', 'l', 'o'});
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        writer.setDaemon(true);
        writer.start();
        assertTrueWithStream("| id bytes | id := f primOpen: " + path("pipe") + " writable: false. bytes := ByteArray new: 5. " +
                        "[(f primRead: id into: bytes startingAt: 1 count: 5) = 5 and: [bytes asString = 'hello']] ensure: [f primClose: id]");
        writer.join(10_000);
        assertFalse(writer.isAlive());
        /* What is written is available to the reading end right away. */
        assertTrueWithStream("| id bytes | id := f primOpen: " + path("pipe") + " writable: true. bytes := ByteArray new: 3. " +
                        "[(f primWrite: id from: 'abc' startingAt: 1 count: 3) = 3 and: [" +
                        "(f primRead: id into: bytes startingAt: 1 count: 3) = 3 and: [bytes asString = 'abc']]] ensure: [f primClose: id]");
    }
}
