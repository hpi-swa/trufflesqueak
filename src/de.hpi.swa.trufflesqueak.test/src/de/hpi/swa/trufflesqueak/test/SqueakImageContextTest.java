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

@SuppressWarnings("static-method")
public final class SqueakImageContextTest extends AbstractSqueakTestCaseWithImage {
    /** Indices beyond the int range must fail primitive 105 instead of being truncated. */
    @Test
    public void testReplaceFromToWithLargeIndex() {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| target source |",
                        "target := Array with: Object new with: Object new.",
                        "source := Array with: #a with: #b.",
                        "[target replaceFrom: 1 to: 1 with: source startingAt: (2 raisedTo: 32) + 1. false] on: Error do: [:e | target first ~~ #a]")));
    }

    /** An inverse that does not fit into 64 bits must fail the primitive, not throw a host exception. */
    @Test
    public void testMontgomeryTimesModuloWithLargeInverse() {
        assertTrue((boolean) evaluate("[(1 bitShift: 70) montgomeryTimes: 3 modulo: (1 bitShift: 70) + 1 mInvModB: (1 bitShift: 70)] on: Error do: [:e | nil]. true"));
    }

    @Test
    public void testFloatSubtractLargeFraction() {
        assertEquals(1.0, (double) evaluate("1.0 - (1 / (1 bitShift: 100))"), 0.0);
        assertEquals(1.0 - 0x1.0p100 / 3.0, (double) evaluate("1.0 - ((1 bitShift: 100) / 3)"), 0.0);
    }

    @Test
    public void testFractionSignNormalizationAtLongMinValue() {
        assertTrue((boolean) evaluate("(-9223372036854775808 / -3) numerator = 9223372036854775808"));
        assertTrue((boolean) evaluate("(-9223372036854775808 / -6) numerator = 4611686018427387904"));
        assertTrue((boolean) evaluate("(1 / -9223372036854775808) numerator = -1"));
        assertTrue((boolean) evaluate("(1 / -9223372036854775808) denominator = 9223372036854775808"));
        assertTrue((boolean) evaluate("(2 / -9223372036854775808) denominator = 4611686018427387904"));
        assertTrue((boolean) evaluate("(-9223372036854775808 / 3) numerator = -9223372036854775808"));
    }

    /** Dividing a large integer by zero must fail in primDigitDivNegative instead of crashing. */
    @Test
    public void testLargeIntegerDivisionByZero() {
        for (final String receiver : new String[]{"(1 bitShift: 62)", "(1 bitShift: 64)", "(1 bitShift: 64) negated"}) {
            for (final String selector : new String[]{"\\\\", "//", "/", "rem:", "quo:"}) {
                assertTrue((boolean) evaluate("[" + receiver + " " + selector + " 0. false] on: ZeroDivide do: [:e | true]"));
            }
        }
        assertTrue((boolean) evaluate("[(1 bitShift: 64) digitDiv: 0 neg: false. false] on: ZeroDivide do: [:e | true]"));
    }

    /**
     * Restarting a handler context modifies a context that is active on the Truffle stack, which
     * forces the stack to the heap.
     */
    @Test
    public void testRetry() {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| tries results |",
                        "results := (1 to: 50) collect: [:i |",
                        "  tries := 0.",
                        "  [tries := tries + 1. tries < 3 ifTrue: [Error signal]. tries] on: Error do: [:e | e retry]].",
                        "(results allSatisfy: [:each | each = 3])",
                        "  and: [([Error signal. 1] on: Error do: [:e | e retryUsing: [2]]) = 2]")));
    }

    /**
     * The frame of a block context that answers a non-local return leaves the Truffle stack without
     * being unwound or terminated, so its context is not marked inactive. Modifying the context
     * afterwards must not unwind over and over again.
     */
    @Test
    public void testModifyContextAfterNonLocalReturn() {
        patchMethod("Object", "tsNonLocalReturnProbe:", "tsNonLocalReturnProbe: aBlock ^ [aBlock value: thisContext. ^ 1] value");
        assertTrue((boolean) evaluate(String.join(" ",
                        "| ctx result |",
                        "result := nil tsNonLocalReturnProbe: [:c | ctx := c].",
                        "ctx privRefresh.",
                        "result = 1 and: [ctx pc = ctx method initialPC]")));
    }

    /**
     * A return to a modified sender that is not on the Truffle stack resumes that sender, and the
     * senders it returns to, in place. Here, the frames of the recursion are forced to the heap by
     * a process switch, so the return skips one level and then returns through 98 contexts, more
     * than are resumed in place (the rest return through the top-level loop). Without the process
     * switch, the recursion is on the Truffle stack and the return unwinds to it.
     */
    @Test
    public void testReturnsToModifiedSenders() {
        patchMethod("Object", "tsModifiedSenderProbe:switch:", "tsModifiedSenderProbe: n switch: aBoolean " +
                        "n = 0 ifTrue: [aBoolean ifTrue: [[nil] forkAt: Processor activePriority. Processor yield]. thisContext privSender: thisContext sender sender. ^ 0]. " +
                        "^ (self tsModifiedSenderProbe: n - 1 switch: aBoolean) + 1");
        assertTrue((boolean) evaluate(String.join(" ",
                        "(nil tsModifiedSenderProbe: 100 switch: true) = 99",
                        "  and: [(nil tsModifiedSenderProbe: 100 switch: false) = 99",
                        "  and: [((1 to: 20) collect: [:i | nil tsModifiedSenderProbe: i switch: i odd]) = (0 to: 19) asArray]]")));
    }

    /**
     * A context that was suspended in a method must see changes to the method's bytecodes when it
     * is resumed, even if contexts of that method have been resumed before.
     */
    @Test
    public void testResumeAfterBytecodeChange() {
        patchMethod("Object", "tsResumeProbe:", "tsResumeProbe: sem | r | r := OrderedCollection new. sem == nil ifTrue: [^ 3 squared]. " +
                        "1 to: 3 do: [:i | sem wait. r add: 3 negated]. ^ r");
        assertTrue((boolean) evaluate(String.join(" ",
                        "| sem m sendNegated sendSquared positions out |",
                        "m := Object >> #tsResumeProbe:.",
                        "sendNegated := 16r80 + (m literals indexOf: #negated) - 1.",
                        "sendSquared := 16r80 + (m literals indexOf: #squared) - 1.",
                        "positions := (m initialPC to: m size) select: [:i | (m at: i) = sendNegated].",
                        "sem := Semaphore new.",
                        "[out := 3 tsResumeProbe: sem] fork.",
                        "Processor yield.",
                        "sem signal. Processor yield.",
                        "m at: positions first put: sendSquared.",
                        "sem signal. Processor yield.",
                        "sem signal. Processor yield.",
                        "positions size = 1 and: [out asArray = #(-3 9 9)]")));
    }

    /**
     * A context that was suspended off the Truffle stack must see objects forwarded by a lazy
     * one-way become on its operand stack when it is resumed. Here, the receiver of {@code ==} is
     * pushed before the context is suspended and popped after it is resumed.
     */
    @Test
    public void testResumeAfterBecomeForward() {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| sem obj out |",
                        "sem := Semaphore new.",
                        "obj := Array new: 3.",
                        "[| x | x := obj. out := x == (sem wait ifNotNil: [x])] fork.",
                        "Processor yield.",
                        "obj becomeForward: (Array new: 5).",
                        "sem signal. Processor yield.",
                        "out")));
    }

    @Test
    public void testParseEmptyFirstLine() {
        assertTrue(context.eval("smalltalk", "").isNull());
        assertEquals(3L, context.eval("smalltalk", "\n1 + 2").asLong());
        assertEquals(3L, context.eval("smalltalk", "\r\n1 + 2").asLong());
    }

    @Test
    public void testUnicodeSourceLiterals() {
        assertEquals(1L, context.eval("smalltalk", "'\u00e9' size").asLong());
        assertEquals(233L, context.eval("smalltalk", "'\u00e9' first asInteger").asLong());
        assertEquals(1L, context.eval("smalltalk", "'\u03bb' size").asLong());
        assertEquals(955L, context.eval("smalltalk", "'\u03bb' first asInteger").asLong());
        assertEquals(1L, context.eval("smalltalk", "'\ud83d\ude00' size").asLong());
        assertEquals(128512L, context.eval("smalltalk", "'\ud83d\ude00' first asInteger").asLong());
        assertEquals(3L, context.eval("smalltalk", "'abc' size").asLong());
    }
}
