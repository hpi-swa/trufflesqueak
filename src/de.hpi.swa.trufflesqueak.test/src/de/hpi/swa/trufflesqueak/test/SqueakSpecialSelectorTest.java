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
    public void testArrayAt() {
        assertEvaluatesToTrue("| a | a := Array new: 3. (a at: 1) isNil and: [(a at: 3) isNil]");
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2 with: 3. (a at: 1) = 1 and: [(a at: 3) = 3]");
        assertEvaluatesToTrue("| a | a := Array new: 3. a at: 2 put: 7. (a at: 1) isNil and: [(a at: 2) = 7]");
        assertEvaluatesToTrue("| a | a := Array with: 1.5 with: 2.5. (a at: 1) = 1.5 and: [(a at: 2) = 2.5]");
        assertEvaluatesToTrue("| a | a := Array new: 3. a at: 2 put: 7.5. (a at: 1) isNil and: [(a at: 2) = 7.5]");
        assertEvaluatesToTrue("| a | a := Array with: true with: false. (a at: 1) & (a at: 2) not");
        assertEvaluatesToTrue("| a | a := Array new: 3. a at: 2 put: false. (a at: 1) isNil and: [(a at: 2) == false]");
        assertEvaluatesToTrue("| a | a := Array with: $a with: $b. (a at: 1) == $a and: [(a at: 2) == $b]");
        assertEvaluatesToTrue("| a | a := Array new: 3. a at: 2 put: $c. (a at: 1) isNil and: [(a at: 2) == $c]");
        assertEvaluatesToTrue("| a | a := Array with: #a with: 'b' with: nil. (a at: 1) == #a and: [(a at: 2) = 'b' and: [(a at: 3) isNil]]");
        assertEvaluatesToTrue("#(0 4 -1) allSatisfy: [:i | [(Array new: 3) at: i. false] on: Error do: [:e | true]]");
        assertEvaluatesToTrue("#(0 4 -1) allSatisfy: [:i | [(Array with: 1 with: 2 with: 3) at: i. false] on: Error do: [:e | true]]");
        assertEvaluatesToTrue("[(Array new: 3) at: nil. false] on: Error do: [:e | true]");
        assertEquals(7L, evaluate("(Array with: 7) at: 1.0"));
    }

    @Test
    public void testArrayAtPut() {
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2. (a at: 1 put: 5) = 5 and: [a = #(5 2)]");
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2. (a at: 1 put: 'x') = 'x' and: [a = #('x' 2)]");
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2. a at: 2 put: nil. a = #(1 nil)");
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2. a at: 2 put: -9223372036854775766. a = #(1 -9223372036854775766)");
        assertEvaluatesToTrue("| a | a := Array with: 1.5 with: 2.5. a at: 1 put: 3.5. a = #(3.5 2.5)");
        assertEvaluatesToTrue("| a | a := Array with: 1.5 with: 2.5. a at: 1 put: 3. a = #(3 2.5)");
        assertEvaluatesToTrue("| a | a := Array with: 1.5 with: 2.5. a at: 1 put: Float nan. (a at: 1) isNaN and: [(a at: 2) = 2.5]");
        assertEvaluatesToTrue("| a | a := Array with: true with: false. a at: 1 put: false. a = #(false false)");
        assertEvaluatesToTrue("| a | a := Array with: true with: false. a at: 1 put: 1. a = #(1 false)");
        assertEvaluatesToTrue("| a | a := Array with: $a with: $b. a at: 2 put: $c. a = #($a $c)");
        assertEvaluatesToTrue("| a | a := Array with: $a with: $b. a at: 2 put: (Character value: 65534). (a at: 2) = (Character value: 65534) and: [(a at: 1) == $a]");
        assertEvaluatesToTrue("| a | a := Array with: #a with: #b. a at: 2 put: 3. a = #(#a 3)");
        assertEvaluatesToTrue("| a | a := Array with: 1 with: 2. #(0 3 -1) allSatisfy: [:i | [a at: i put: 9. false] on: Error do: [:e | a = #(1 2)]]");
    }

    @Test
    public void testByteAndWordAccess() {
        assertEvaluatesToTrue("| s | s := 'abc' copy. (s at: 1) == $a and: [(s at: 3 put: $d) == $d and: [s = 'abd']]");
        assertEvaluatesToTrue("| s | s := 'abc' copy. #(0 4 -1) allSatisfy: [:i | [s at: i. false] on: Error do: [:e | true]]");
        assertEvaluatesToTrue("| s | s := 'abc' copy. #(0 4 -1) allSatisfy: [:i | [s at: i put: $x. false] on: Error do: [:e | s = 'abc']]");
        assertEvaluatesToTrue("| s | s := 'abc' copy. [s at: 1 put: 65. false] on: Error do: [:e | s = 'abc']");
        assertEvaluatesToTrue("| s | s := 'abc' copy. s at: 1 put: (Character value: 955). s isWideString and: [(s at: 1) = (Character value: 955) and: [(s at: 2) == $b]]");
        assertEvaluatesToTrue("(#abc at: 2) == $b and: [[#abc at: 2 put: $x. false] on: Error do: [:e | #abc size = 3 and: [(#abc at: 2) == $b]]]");
        assertEvaluatesToTrue("| b | b := #[1 2 255] copy. (b at: 3) = 255 and: [(b at: 1 put: 200) = 200 and: [b = #[200 2 255]]]");
        assertEvaluatesToTrue("| b | b := #[1 2 3] copy. #(256 -1 nil 1.0) allSatisfy: [:v | [b at: 1 put: v. false] on: Error do: [:e | b = #[1 2 3]]]");
        assertEvaluatesToTrue("| b | b := #[1 2 3] copy. #(0 4) allSatisfy: [:i | [b at: i. false] on: Error do: [:e | true]]");
        assertEvaluatesToTrue("| w | w := WordArray new: 2. (w at: 1) = 0 and: [(w at: 2 put: 4294967295) = 4294967295 and: [(w at: 2) = 4294967295]]");
        assertEvaluatesToTrue("| w | w := WordArray new: 2. #(4294967296 -1 nil) allSatisfy: [:v | [w at: 1 put: v. false] on: Error do: [:e | (w at: 1) = 0]]");
        assertEvaluatesToTrue("| w | w := Bitmap new: 2. w at: 1 put: 16rFF00FF00. (w at: 1) = 16rFF00FF00 and: [(w at: 2) = 0]");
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

    /** Subclasses of Array and Array itself can override the accessors. */
    @Test
    public void testArrayAccessorOverrides() {
        evaluate("Array variableSubclass: #TSSpecialSelectorTestArray instanceVariableNames: '' classVariableNames: '' poolDictionaries: '' category: 'TruffleSqueak-Tests'");
        patchMethod("TSSpecialSelectorTestArray", "at:", "at: index ^ #at");
        patchMethod("TSSpecialSelectorTestArray", "at:put:", "at: index put: value ^ #atPut");
        patchMethod("TSSpecialSelectorTestArray", "size", "size ^ 42");
        assertEvaluatesToTrue("| a | a := TSSpecialSelectorTestArray new: 3. (a at: 1) == #at and: [(a at: 1 put: 2) == #atPut and: [a size = 42 and: [(a basicAt: 1) isNil]]]");

        final String probe = "| a sum r | a := Array with: 1 with: 2. sum := 0. 1 to: 10 do: [:i | sum := sum + (a at: 2). a at: 1 put: i]. r := {sum. a at: 1. Smalltalk at: #TSSpecialSelectorTestCount}. ";
        evaluate("Smalltalk at: #TSSpecialSelectorTestCount put: 0");
        assertEvaluatesToTrue(probe + "r = #(20 10 0)");
        try {
            /* The overrides must not send at: or at:put: to Arrays themselves. */
            patchMethod("Array", "at:", "at: index TSSpecialSelectorTestCount := TSSpecialSelectorTestCount + 1. ^ self basicAt: index");
            patchMethod("Array", "at:put:", "at: index put: value TSSpecialSelectorTestCount := TSSpecialSelectorTestCount + 100. ^ self basicAt: index put: value");
            evaluate("Smalltalk at: #TSSpecialSelectorTestCount put: 0");
            /* The probe itself sends at: eleven times and at:put: ten times; other code may add to that. */
            assertEvaluatesToTrue(probe + "(r first: 2) = #(20 10) and: [r last >= 1011]");
        } finally {
            evaluate("Array removeSelectorSilently: #at:; removeSelectorSilently: #at:put:");
        }
        evaluate("Smalltalk at: #TSSpecialSelectorTestCount put: 0");
        assertEvaluatesToTrue(probe + "r = #(20 10 0)");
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
