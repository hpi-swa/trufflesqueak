/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.BooleanObject;

@SuppressWarnings("static-method")
public final class ObjectAccessPrimitivesWithImageTest extends AbstractSqueakTestCaseWithImage {

    @After
    public void cleanUpBecomeMap() {
        if (image.objectGraphUtils.isUnfollowNeeded()) {
            image.objectGraphUtils.unfollow();
        }
    }

    @Test
    public void testBecomeForwardFailsForImmediateSources() {
        assertFails("3 becomeForward: 'abc'");
        assertFails("3 becomeForward: 4");
        assertFails("$a becomeForward: $b");
        assertFails("1.5 becomeForward: 'abc'");
        assertFails("nil becomeForward: 'abc'");
        assertFails("true becomeForward: false");
        assertFails("false becomeForward: true");
        assertFails("(Array with: 'x' copy with: 3) elementsForwardIdentityTo: (Array with: 'y' copy with: 'z' copy)");
        /* Hashes can only be copied to objects that have one. */
        assertFails("'abc' copy becomeForward: 42 copyHash: true");
        assertFails("'abc' copy becomeForward: nil copyHash: true");
        assertTrue("| a | [3 becomeForward: 'abc'] on: Error do: [:e | ]. a := Array with: 3 with: 1 + 2. a first = 3 and: [a second = 3]");
        assertTrue("[nil becomeForward: 'abc'] on: Error do: [:e | ]. (Array new: 1) first isNil and: [nil isNil]");
        assertTrue("[true becomeForward: false] on: Error do: [:e | ]. (3 > 2) == true and: [(Array with: true) first]");
    }

    @Test
    public void testBecomeForwardToImmediates() {
        assertTrue("| a b | a := 'abc' copy. b := Array with: a with: #x. a becomeForward: 42. b first = 42 and: [b second == #x]");
        assertTrue("| a b | a := 'abc' copy. b := Array with: a with: #x. a becomeForward: nil. b first isNil and: [b second == #x]");
        assertTrue("| a b | a := 'abc' copy. b := Array with: a with: #x. a becomeForward: $c. b first == $c");
        assertTrue("| a b | a := 'abc' copy. b := Array with: a with: #x. a becomeForward: true. b first == true");
        assertTrue("| a b | a := 'abc' copy. b := Array with: a with: #x. a becomeForward: 'def'. b first = 'def'");
    }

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
