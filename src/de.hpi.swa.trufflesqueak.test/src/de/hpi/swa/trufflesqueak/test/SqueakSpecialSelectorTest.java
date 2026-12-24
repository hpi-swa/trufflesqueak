/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Tests for the special selector bytecodes that the interpreters execute without a send. */
@SuppressWarnings("static-method")
public final class SqueakSpecialSelectorTest extends AbstractSqueakTestCaseWithImage {
    private static void assertEvaluatesToTrue(final String expression) {
        assertTrue(expression, (boolean) evaluate(expression));
    }

    @Test
    public void testDivide() {
        assertEquals(4L, evaluate("12 / 3"));
        assertEquals(-4L, evaluate("12 / -3"));
        assertEvaluatesToTrue("(7 / 2) isFraction");
        assertEvaluatesToTrue("(-9223372036854775808 / -1) = 9223372036854775808");
        assertEvaluatesToTrue("[1 / 0. false] on: ZeroDivide do: [:e | true]");
        assertEquals(1.5, (double) evaluate("3.0 / 2.0"), 0.0);
        assertEvaluatesToTrue("(1.0e-200 / 1.0e200) = 0.0");
        assertEvaluatesToTrue("[1.0 / 0.0. false] on: ZeroDivide do: [:e | true]");
        assertEvaluatesToTrue("(Float infinity / 2.0) = Float infinity");
    }

    @Test
    public void testMod() {
        assertEquals(1L, evaluate("7 \\\\ 3"));
        assertEquals(2L, evaluate("-7 \\\\ 3"));
        assertEquals(-2L, evaluate("7 \\\\ -3"));
        assertEquals(-1L, evaluate("-7 \\\\ -3"));
        assertEquals(0L, evaluate("-9223372036854775808 \\\\ -1"));
        assertEvaluatesToTrue("[1 \\\\ 0. false] on: ZeroDivide do: [:e | true]");
        assertEvaluatesToTrue("(7.5 \\\\ 2) = 1.5");
    }

    @Test
    public void testBitShift() {
        assertEquals(1L << 62, evaluate("1 bitShift: 62"));
        assertEquals(Long.MIN_VALUE, evaluate("-1 bitShift: 63"));
        assertEquals(0L, evaluate("0 bitShift: 200"));
        assertEvaluatesToTrue("(1 bitShift: 63) = 9223372036854775808");
        assertEvaluatesToTrue("(3 bitShift: 64) = 55340232221128654848");
        assertEquals(-4L, evaluate("-8 bitShift: -1"));
        assertEquals(-1L, evaluate("-8 bitShift: -63"));
        assertEquals(-1L, evaluate("-8 bitShift: -64"));
        assertEquals(-1L, evaluate("-8 bitShift: -200"));
        assertEquals(0L, evaluate("8 bitShift: -200"));
        assertEvaluatesToTrue("((1 bitShift: 100) bitShift: -99) = 2");
    }

    @Test
    public void testFloatMultiply() {
        assertEquals(3.0, (double) evaluate("1.5 * 2.0"), 0.0);
        assertEvaluatesToTrue("(1.0e200 * 1.0e200) = Float infinity");
        assertEvaluatesToTrue("(1.0e-200 * 1.0e-200) = 0.0");
        assertEvaluatesToTrue("(Float nan * 2.0) isNaN");
        assertEquals(3.0, (double) evaluate("1.5 * 2"), 0.0);
    }

    @Test
    public void testArraySize() {
        assertEquals(3L, evaluate("(Array new: 3) size"));
        assertEquals(0L, evaluate("(Array new: 0) size"));
        assertEquals(2L, evaluate("(Array with: 1 with: 2) size"));
        assertEquals(2L, evaluate("(Array with: 1.5 with: 2.5) size"));
        assertEquals(2L, evaluate("(Array with: true with: false) size"));
        assertEquals(2L, evaluate("(Array with: $a with: $b) size"));
        assertEquals(2L, evaluate("(Array with: #a with: 'b') size"));
    }

    /** Comparisons that are followed by a conditional jump and comparisons whose result is used. */
    @Test
    public void testComparisonsAndJumps() {
        assertEquals(1184L, evaluate("| n | n := 0. 1 to: 10 do: [:i | i < 5 ifTrue: [n := n + 1]. i >= 9 ifFalse: [n := n + 10]. i == 3 ifTrue: [n := n + 100]. i ~~ 3 ifFalse: [n := n + 1000]]. n"));
        assertEquals(1184L, evaluate(
                        "| n | n := 0. 1.0 to: 10.0 do: [:i | i < 5.0 ifTrue: [n := n + 1]. i >= 9.0 ifFalse: [n := n + 10]. i = 3.0 ifTrue: [n := n + 100]. i ~= 3.0 ifFalse: [n := n + 1000]]. n"));
        assertEquals(55L, evaluate("| n i | n := 0. i := 0. [i <= 9] whileTrue: [i := i + 1. n := n + i]. n"));
        assertEquals(55L, evaluate("| n i | n := 0. i := 10. [i > 0] whileTrue: [n := n + i. i := i - 1]. n"));
        assertEvaluatesToTrue("| b | b := 3 < 4. b and: [(4 < 3) not and: [(3 = 3) & (3 ~= 4) & (3 <= 3) & (4 >= 3) & (4 > 3)]]");
        assertEvaluatesToTrue("| b | b := 3.0 < 4.0. b and: [(4.0 < 3.0) not and: [(3.0 = 3.0) & (3.0 ~= 4.0) & (3.0 <= 3.0) & (4.0 >= 3.0) & (4.0 > 3.0)]]");
        assertEvaluatesToTrue("| b | b := nil == nil. b and: [(nil ~~ nil) not and: [(#a == #a) & (#a ~~ #b)]]");
        assertEvaluatesToTrue("| t | t := 0. 3 < 4 ifTrue: [t := t + 1. t := t * 2. t := t + 3. t := t * 4. t := t + 5. t := t * 6. t := t + 7. t := t * 8]. t = 1256");
        assertEvaluatesToTrue("| t | t := 0. 3 >= 4 ifFalse: [t := t + 1. t := t * 2. t := t + 3. t := t * 4. t := t + 5. t := t * 6. t := t + 7. t := t * 8]. t = 1256");
        assertEvaluatesToTrue("('abc' < 'abd') & ((1 / 2) < (2 / 3)) and: [(1 bitShift: 100) > 1 ifTrue: [true] ifFalse: [false]]");
        assertEvaluatesToTrue("[nil < 5 ifTrue: [1] ifFalse: [2]. false] on: MessageNotUnderstood do: [:e | true]");
    }
}
