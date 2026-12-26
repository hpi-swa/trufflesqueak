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
import de.hpi.swa.trufflesqueak.model.NativeObject;

@SuppressWarnings("static-method")
public final class ObjectAccessPrimitivesWithImageTest extends AbstractSqueakTestCaseWithImage {

    @After
    public void cleanUpBecomeMap() {
        if (image.objectGraphUtils.isUnfollowNeeded()) {
            image.objectGraphUtils.unfollow();
        }
    }

    @Test
    public void testBecomeWithItself() {
        assertTrue("| a b | a := 'abc' copy. b := Array with: a. a become: a. b first == a and: [a = 'abc']");
        assertTrue("| a | a := Array with: 'abc' copy with: Object new. (a elementsExchangeIdentityWith: a) == a");
    }

    @Test
    public void testBecomeFailsForImmediates() {
        assertFails("3 become: 4");
        assertFails("'abc' copy become: 4");
        assertFails("3 become: 'abc' copy");
        assertFails("nil become: 'abc' copy");
        assertFails("'abc' copy become: nil");
        assertFails("true become: false");
        assertFails("$a become: $b");
        assertFails("1.5 become: 2.5");
        assertFails("(2 raisedTo: 1023) asFloat become: 'abc' copy");
        assertFails("(Array with: 'x' copy with: 3) elementsExchangeIdentityWith: (Array with: 'y' copy with: 4)");
        /* Objects before a pair that cannot be exchanged must not be exchanged either. */
        assertTrue("""
                        | a b |
                        a := 'abc' copy.
                        b := 'defg' copy.
                        [(Array with: a with: 3) elementsExchangeIdentityWith: (Array with: b with: Object new)] on: Error do: [:e | ].
                        a = 'abc' and: [b = 'defg']""");
    }

    @Test
    public void testBecomeOfFloatObjects() {
        assertTrue("""
                        | f1 f2 v1 v2 a |
                        f1 := BoxedFloat64 basicNew: 2.
                        f1 basicAt: 1 put: 16r7FE00000.
                        f2 := BoxedFloat64 basicNew: 2.
                        f2 basicAt: 1 put: 16r7FD00000.
                        v1 := f1 + 0.
                        v2 := f2 + 0.
                        a := Array with: f1 with: f2.
                        f1 become: f2.
                        v1 ~= v2 and: [f1 = v2 and: [f2 = v1 and: [a first = v2 and: [a second = v1]]]]""");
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
    public void testNewClosuresHaveNilSlots() {
        assertTrue("""
                        | c |
                        c := BlockClosure basicNew: 2.
                        {c basicSize = 2. (c instVarAt: 1) isNil. (c instVarAt: 2) isNil. (c instVarAt: 3) isNil. (c basicAt: 1) isNil. (c basicAt: 2) isNil.
                            c numArgs isNil. c outerContext isNil. c startpc isNil. c printString notEmpty. c instVarsInclude: nil. (c instVarsInclude: 0) not.
                            c copy numArgs isNil. (c copy basicAt: 2) isNil} allSatisfy: [:each | each == true]""");
        assertTrue("""
                        | c |
                        c := FullBlockClosure basicNew: 2.
                        {c basicSize = 2. (c instVarAt: 1) isNil. (c instVarAt: 2) isNil. (c instVarAt: 3) isNil. (c instVarAt: 4) isNil. (c basicAt: 1) isNil.
                            (c basicAt: 2) isNil. c numArgs isNil. c outerContext isNil. c receiver isNil. c method isNil. c printString notEmpty.
                            c instVarsInclude: nil. (c instVarsInclude: 0) not. c copy numArgs isNil. (c copy basicAt: 2) isNil} allSatisfy: [:each | each == true]""");
        assertTrue("| c | c := BlockClosure basicNew: 1. c basicAt: 1 put: 42. c instVarAt: 3 put: nil. c instVarAt: 2 put: nil. (c basicAt: 1) = 42 and: [c numArgs isNil]");
    }

    @Test
    public void testNewClosuresCannotBeEvaluated() {
        for (final String closureClass : new String[]{"BlockClosure", "FullBlockClosure"}) {
            assertFails("(" + closureClass + " basicNew: 0) value");
            assertFails("(" + closureClass + " basicNew: 2) value");
            assertFails("(" + closureClass + " basicNew: 0) value: 1");
            assertFails("(" + closureClass + " basicNew: 0) value: 1 value: 2");
            assertFails("(" + closureClass + " basicNew: 0) value: 1 value: 2 value: 3");
            assertFails("(" + closureClass + " basicNew: 0) value: 1 value: 2 value: 3 value: 4");
            assertFails("(" + closureClass + " basicNew: 0) value: 1 value: 2 value: 3 value: 4 value: 5");
            assertFails("(" + closureClass + " basicNew: 0) valueWithArguments: #()");
            assertFails("(" + closureClass + " basicNew: 0) valueWithArguments: #(1)");
            assertFails("(" + closureClass + " basicNew: 0) valueNoContextSwitch");
            assertFails("(" + closureClass + " basicNew: 0) valueNoContextSwitch: 1");
            assertFails("(" + closureClass + " basicNew: 0) ensure: []");
            assertFails("(" + closureClass + " basicNew: 0) on: ZeroDivide do: [:e | ]");
        }
        /* A closure that has been evaluated before must not be confused with a new one. */
        assertTrue("""
                        | blocks |
                        blocks := {[3]. FullBlockClosure basicNew: 0. [4]. BlockClosure basicNew: 0}.
                        (blocks collect: [:each | [each value] on: Error do: [:e | #failed]]) = #(3 #failed 4 #failed)""");
        assertTrue("""
                        | blocks |
                        blocks := {[:x | x + 1]. FullBlockClosure basicNew: 0. [:x | x + 2]. BlockClosure basicNew: 0}.
                        (blocks collect: [:each | [each value: 1] on: Error do: [:e | #failed]]) = #(2 #failed 3 #failed)""");
    }

    @Test
    public void testNewClosuresCanBeInitialized() {
        assertTrue("""
                        | b c |
                        b := [:x | x + 1].
                        c := b class basicNew: b basicSize.
                        1 to: b class instSize + b basicSize do: [:i | c instVarAt: i put: (b instVarAt: i)].
                        (c value: 41) = 42 and: [c numArgs = 1 and: [c outerContext == b outerContext]]""");
        assertTrue("""
                        | b c |
                        b := [:x | x + 1].
                        c := b class basicNew: b basicSize.
                        b class instSize + b basicSize to: 1 by: -1 do: [:i | c instVarAt: i put: (b instVarAt: i)].
                        (c value: 41) = 42""");
        assertTrue("""
                        | b c ctx |
                        c := FullBlockClosure basicNew: 0.
                        ctx := thisContext copy.
                        ctx instVarAt: 5 put: c.
                        (ctx instVarAt: 5) == c""");
    }

    @Test
    public void testStoresOfUnsupportedValuesIntoClosuresFail() {
        assertFails("[:x | x] copy instVarAt: 3 put: #bad");
        assertFails("[:x | x] copy instVarAt: 3 put: nil");
        assertFails("[:x | x] copy instVarAt: 3 put: -1");
        assertFails("[:x | x] copy instVarAt: 3 put: (1 bitShift: 32)");
        assertFails("[:x | x] copy instVarAt: 2 put: 'bad'");
        assertFails("[:x | x] copy instVarAt: 2 put: nil");
        assertFails("[:x | x] copy instVarAt: 1 put: 3");
        assertFails("thisContext object: [:x | x] copy instVarAt: 3 put: #bad");
        assertFails("(BlockClosure basicNew: 0) instVarAt: 2 put: 30");
        assertTrue("| c | c := [:x | x] copy. [c instVarAt: 3 put: #bad] on: Error do: [:e | ]. c numArgs = 1 and: [(c value: 3) = 3]");
    }

    @Test
    public void testStoresOfUnsupportedValuesIntoClassesFail() {
        assertFails("Object newSubclass instVarAt: 1 put: 3");
        assertFails("Object newSubclass instVarAt: 2 put: 3");
        assertFails("Object newSubclass instVarAt: 3 put: 'bad'");
        assertFails("thisContext object: Object newSubclass instVarAt: 3 put: 'bad'");
        assertTrue("| c | c := Object newSubclass. [c instVarAt: 3 put: 'bad'] on: Error do: [:e | ]. c format = Object format and: [c new class == c]");
    }

    @Test
    public void testAtPutRejectsCharactersInBitsObjects() {
        assertFails("(ByteArray new: 2) at: 1 put: $a");
        assertFails("(ByteArray new: 2) basicAt: 1 put: $a");
        assertFails("(ByteArray new: 2) instVarAt: 1 put: $a");
        assertFails("thisContext object: (ByteArray new: 2) instVarAt: 1 put: $a");
        assertFails("(ByteString new: 2) basicAt: 1 put: $a");
        assertFails("(ByteString new: 2) instVarAt: 1 put: $a");
        assertFails("(WideString new: 2) basicAt: 1 put: $a");
        assertFails("(WideString new: 2) basicAt: 1 put: (Character value: 16r1F600)");
        assertFails("(DoubleByteArray new: 2) at: 1 put: $a");
        assertFails("(WordArray new: 2) at: 1 put: $a");
        assertFails("(WordArray new: 2) at: 1 put: (Character value: 16r1F600)");
        assertFails("(DoubleWordArray new: 2) at: 1 put: $a");
        assertTrue("| a | a := ByteArray new: 2. [a at: 1 put: $a] on: Error do: [:e | ]. a = #[0 0]");
        /* Strings still accept characters, and bits objects integers. */
        assertTrue("((ByteString new: 2) at: 1 put: $a; yourself) first == $a");
        assertTrue("((WideString new: 2) at: 1 put: (Character value: 16r1F600); yourself) first asInteger = 16r1F600");
        assertTrue("((ByteString new: 2) basicAt: 1 put: 97; yourself) first == $a");
        assertTrue("((ByteArray new: 2) at: 1 put: 255; yourself) first = 255");
        assertTrue("((WordArray new: 2) at: 1 put: 16rFFFFFFFF; yourself) first = 16rFFFFFFFF");
    }

    @Test
    public void testAtPutChecksWordsOfFloats() {
        assertFails("(BoxedFloat64 basicNew: 2) basicAt: 1 put: -1");
        assertFails("(BoxedFloat64 basicNew: 2) basicAt: 1 put: 16r100000000");
        assertFails("(BoxedFloat64 basicNew: 2) basicAt: 1 put: $a");
        assertFails("(BoxedFloat64 basicNew: 2) basicAt: 1 put: 1.5");
        assertFails("(BoxedFloat64 basicNew: 2) basicAt: 1 put: nil");
        assertFails("(BoxedFloat64 basicNew: 2) instVarAt: 1 put: -1");
        assertFails("(BoxedFloat64 basicNew: 2) instVarAt: 2 put: 16r100000000");
        assertFails("thisContext object: (BoxedFloat64 basicNew: 2) instVarAt: 2 put: 16r100000000");
        assertTrue("| f | f := BoxedFloat64 basicNew: 2. f basicAt: 2 put: 7. [f basicAt: 2 put: 16r100000007] on: Error do: [:e | ]. (f basicAt: 2) = 7");
        assertTrue("| f | f := BoxedFloat64 basicNew: 2. f basicAt: 1 put: 16r3FF80000. f = 1.5");
        assertTrue("| f | f := BoxedFloat64 basicNew: 2. f basicAt: 1 put: 16rFFFFFFFF; basicAt: 2 put: 16rFFFFFFFF. f isNaN and: [(f basicAt: 1) = 16rFFFFFFFF]");
    }

    @Test
    public void testStringAtFailsForWordsThatAreNotCharacters() {
        assertFails("| w | w := WideString new: 1. w basicAt: 1 put: 16r40000000. w at: 1");
        assertFails("| w | w := WideString new: 1. w basicAt: 1 put: 16rFFFFFFFF. w at: 1");
        assertTrue("| w | w := WideString new: 1. w basicAt: 1 put: 16r3FFFFFFF. (w at: 1) asInteger = 16r3FFFFFFF");
        assertTrue("| w | w := WideString new: 1. w basicAt: 1 put: 16r1F600. (w at: 1) asInteger = 16r1F600");

        final NativeObject wideString = (NativeObject) evaluate("(WideString new: 3) basicAt: 1 put: 16rFFFFFFFF; basicAt: 2 put: 65; basicAt: 3 put: 16r110000; yourself");
        assertEquals("\uFFFDA\uFFFD", wideString.asStringFromWideString());
        assertEquals("\uFFFDA\uFFFD", wideString.toString());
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
    public void testAdoptInstanceOfWordsAsFloat() {
        /* A Float is not stored like other objects made of words and cannot adopt them. */
        assertFails("BoxedFloat64 adoptInstance: (WordArray new: 2)");
        assertFails("BoxedFloat64 adoptInstance: (WordArray new: 3)");
        assertFails("BoxedFloat64 adoptInstance: (ByteArray new: 8)");
        assertFails("(WordArray new: 2) primitiveChangeClassTo: (BoxedFloat64 basicNew: 2)");
        assertTrue("| w | w := WordArray with: 16r3FF80000 with: 0. [BoxedFloat64 adoptInstance: w] on: Error do: [:e | ]. w class == WordArray and: [w first = 16r3FF80000]");
        assertTrue("| w | w := WordArray new: 2. Bitmap adoptInstance: w. w class == Bitmap and: [w size = 2]");
        assertTrue("| b | b := ByteArray new: 8. ByteString adoptInstance: b. b class == ByteString and: [b size = 8]");
    }

    @Test
    public void testObjectPointsTo() {
        assertTrue("(Array with: 1000 with: #a) instVarsInclude: 1000");
        assertTrue("(Array with: (1 bitShift: 62) with: #a) instVarsInclude: (1 bitShift: 62)");
        assertTrue("(Array with: 1.5 with: #a) instVarsInclude: 1.5");
        assertTrue("(Array with: (Character value: 100000) with: #a) instVarsInclude: (Character value: 100000)");
        assertTrue("(1000 -> 2000) instVarsInclude: 2000");
        assertTrue("('abc' -> 1000) instVarsInclude: 1000");
        assertTrue("((WeakArray new: 2) at: 1 put: 1000; yourself) instVarsInclude: 1000");
        assertTrue("(#[1 2 3] instVarsInclude: 1) not");
        assertTrue("('abc' instVarsInclude: 97) not");
        assertTrue("((WordArray with: 5) instVarsInclude: 5) not");
        assertTrue("(3 instVarsInclude: 3) not");
        assertTrue("(Object new instVarsInclude: nil) not");
        assertTrue("[:x | x] instVarsInclude: 1");
        assertTrue("[:x | x] instVarsInclude: thisContext");
        assertTrue("([:x | x] instVarsInclude: 2) not");
        assertTrue("(Object instVarsInclude: Object superclass) and: [(Object instVarsInclude: Object format) and: [(Object instVarsInclude: 99) not]]");
        assertTrue("| m | m := Compiler evaluate: '[^ {1000000000000. 3.75e300. #sym}] method'. (m instVarsInclude: 1000000000000) and: [(m instVarsInclude: 3.75e300) and: [m instVarsInclude: #sym]]");
        assertTrue("| m | m := Compiler evaluate: '[^ {1000000000000. 3.75e300. #sym}] method'. (m instVarsInclude: m header) and: [(m instVarsInclude: 77) not]");
        assertTrue("| o | o := Object new. (thisContext instVarsInclude: thisContext sender) and: [(thisContext instVarsInclude: 12345678) not]");
        assertTrue("| a | a := Array with: 7 with: nil. (a instVarsInclude: nil) and: [(a instVarsInclude: 7) and: [(a instVarsInclude: 8) not]]");
    }

    @Test
    public void testInboundPointers() {
        assertTrue("Object new inboundPointers isEmpty");
        assertTrue("| o a | o := Object new. a := Array with: o. (o inboundPointersExcluding: #()) includes: a");
    }

    @Test
    public void testNextObject() {
        assertTrue("| o | o := Smalltalk someObject. 3 timesRepeat: [o := o nextObject]. o ~~ 0");
        assertTrue("nil nextObject == false and: [false nextObject == true and: [true nextObject ~~ 0]]");
        assertTrue("| o | o := Smalltalk someObject. o == nil ifTrue: [o nextObject == false] ifFalse: [true]");
    }

    @Test
    public void testSlotAccessOfImmediates() {
        assertFails("thisContext object: 3 instVarAt: 1");
        assertFails("thisContext object: $a instVarAt: 1");
        assertFails("thisContext object: 1.5 instVarAt: 1");
        assertFails("thisContext object: nil instVarAt: 1");
        assertFails("thisContext object: 3 instVarAt: 1 put: 2");
        assertFails("thisContext object: true instVarAt: 1 put: 2");
        assertFails("$a instVarAt: 1");
        assertFails("1.5 instVarAt: 1 put: 2");
        assertTrue("(thisContext object: 3 -> 4 instVarAt: 2) = 4");
        assertTrue("((Object >> #shallowCopy) valueWithReceiver: 3 arguments: #()) = 3");
        assertTrue("((Object >> #shallowCopy) valueWithReceiver: $a arguments: #()) == $a");
        assertTrue("((Object >> #shallowCopy) valueWithReceiver: 1.5 arguments: #()) = 1.5");
        assertFails("(Object >> #shallowCopy) valueWithReceiver: nil arguments: #()");
        assertFails("(Object >> #shallowCopy) valueWithReceiver: true arguments: #()");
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
    public void testAtPutChecksValuesStoredIntoMethodBytes() {
        assertFails("| m | m := (Object >> #->) copy. m basicAt: m initialPC put: 256");
        assertFails("| m | m := (Object >> #->) copy. m basicAt: m initialPC put: -1");
        assertFails("| m | m := (Object >> #->) copy. m basicAt: m initialPC put: $a");
        assertTrue("| m | m := (Object >> #->) copy. m basicAt: m size put: 255. (m basicAt: m size) = 255");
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
