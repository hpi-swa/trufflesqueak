/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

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
}
