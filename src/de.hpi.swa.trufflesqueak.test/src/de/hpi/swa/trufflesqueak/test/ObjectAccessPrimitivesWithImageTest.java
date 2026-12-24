/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.BooleanObject;

@SuppressWarnings("static-method")
public final class ObjectAccessPrimitivesWithImageTest extends AbstractSqueakTestCaseWithImage {

    @Test
    public void testIndexOfCharacterThatIsNotAByte() {
        assertTrue("('abc' indexOf: (Character value: 97 + 256)) = 0");
        assertTrue("('abc' indexOf: (Character value: 98 + 65536)) = 0");
        assertTrue("('abc' indexOf: $b) = 2");
        assertTrue("(String indexOfAscii: 97 + 256 inString: 'abc' startingAt: 1) = 0");
        assertTrue("(String indexOfAscii: 99 inString: 'abc' startingAt: 1) = 3");
    }

    @Test
    public void testObjectAtPutOfMethodHeader() {
        assertFails("| m | m := (Object >> #->) copy. m objectAt: 1 put: m header + 1");
        assertFails("| m | m := (Object >> #->) copy. m objectAt: 1 put: 0");
        assertFails("| m | m := (Object >> #->) copy. m objectAt: 1 put: (1 bitShift: 62)");
        assertFails("| m | m := (Object >> #->) copy. m objectAt: 1 put: #foo");
        assertTrue("| m h | m := (Object >> #->) copy. h := m header. [m objectAt: 1 put: h + 1] on: Error do: [:e | ]. m header = h and: [(m valueWithReceiver: 3 arguments: #(4)) = (3 -> 4)]");
        assertTrue("""
                        | m h |
                        m := (Object >> #->) copy.
                        h := m header bitXor: (1 bitShift: 29).
                        m objectAt: 1 put: h.
                        m header = h and: [m numLiterals = (Object >> #->) numLiterals and: [(m valueWithReceiver: 3 arguments: #(4)) = (3 -> 4)]]""");
    }

    @Test
    public void testCopyFromBetweenObjectsWithDifferentLayouts() {
        assertTrue("""
                        | a b |
                        a := Association new.
                        a instVarAt: 1 put: 42; instVarAt: 2 put: 'value'.
                        b := Association new.
                        b instVarAt: 1 put: 'key'; instVarAt: 2 put: 43.
                        b copyFrom: a.
                        (b instVarAt: 1) = 42 and: [(b instVarAt: 2) = 'value' and: [(a instVarAt: 1) = 42]]""");
    }

    private static void assertTrue(final String expression) {
        assertEquals(expression, BooleanObject.TRUE, evaluate("[" + expression + "] on: Error do: [:e | e description]"));
    }

    private static void assertFails(final String expression) {
        assertEquals(expression, BooleanObject.TRUE, evaluate("[" + expression + ". false] on: Error do: [:e | true]"));
    }
}
