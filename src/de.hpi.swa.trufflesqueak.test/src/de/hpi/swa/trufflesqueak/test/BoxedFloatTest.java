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

import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.BoxedFloat;
import de.hpi.swa.trufflesqueak.model.NativeObject;

@SuppressWarnings("static-method")
public final class BoxedFloatTest extends AbstractSqueakTestCaseWithImage {

    private static void assertEvaluatesToTrue(final String expression) {
        assertEquals(BooleanObject.TRUE, evaluate(expression));
    }

    @Test
    public void testRepresentation() {
        for (final double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MIN_VALUE, -Double.MIN_VALUE}) {
            final NativeObject boxed = BoxedFloat.valueOf(image, value);
            assertTrue(image.isFloatObject(boxed));
            assertEquals(Double.doubleToRawLongBits(value), BoxedFloat.getBits(boxed));
            assertEquals(Double.doubleToRawLongBits(value), BoxedFloat.getBits(BoxedFloat.copy(boxed)));
            assertEquals(Double.toString(value), boxed.toString());
        }
        final Object infinity = evaluate("Float infinity");
        assertTrue(infinity instanceof final NativeObject o && image.isFloatObject(o) && BoxedFloat.getValue(o) == Double.POSITIVE_INFINITY);
    }

    @Test
    public void testWordAccess() {
        /* Float>>#basicAt: answers the most significant word first, ... */
        assertEvaluatesToTrue("""
                        | f |
                        f := Float infinity.
                        (f basicAt: 1) = 16r7FF00000 and: [(f basicAt: 2) = 0 and: [f size = 2]]
                        """);
        /* ... while the generic primitives access the words in memory order. */
        assertEvaluatesToTrue("""
                        | f |
                        f := Float infinity.
                        (f instVarAt: 1) = 0 and: [(f instVarAt: 2) = 16r7FF00000]
                        """);
        assertEvaluatesToTrue("""
                        | f |
                        f := BoxedFloat64 basicNew: 2.
                        f basicAt: 1 put: 16r7FF00000; basicAt: 2 put: 0.
                        f = Float infinity and: [f class == BoxedFloat64 and: [f printString = 'Infinity']]
                        """);
        assertEvaluatesToTrue("""
                        | f |
                        f := Float fminDenormalized shallowCopy.
                        f basicAt: 2 put: 3.
                        f = (Float fminDenormalized * 3) and: [Float fminDenormalized ~= f]
                        """);
        assertEvaluatesToTrue("[Float infinity shallowCopy basicAt: 1 put: -1. false] on: Error do: [:e | true]");
        assertEvaluatesToTrue("[Float infinity basicAt: 3. false] on: Error do: [:e | true]");
        assertEvaluatesToTrue("[BoxedFloat64 basicNew: 3. false] on: Error do: [:e | true]");
    }

    @Test
    public void testChangeClass() {
        assertEvaluatesToTrue("""
                        | f |
                        f := Float infinity shallowCopy.
                        Bitmap adoptInstance: f.
                        f class == Bitmap and: [f size = 2 and: [(f at: 1) = 0 and: [(f at: 2) = 16r7FF00000]]]
                        """);
        assertEvaluatesToTrue("""
                        | b |
                        b := Bitmap new: 2.
                        b at: 2 put: 16r7FF00000.
                        BoxedFloat64 adoptInstance: b.
                        b class == BoxedFloat64 and: [b = Float infinity and: [b - 1 = Float infinity]]
                        """);
        assertEvaluatesToTrue("""
                        | b |
                        b := ByteArray new: 8.
                        b at: 7 put: 16rF0; at: 8 put: 16r7F.
                        BoxedFloat64 adoptInstance: b.
                        b class == BoxedFloat64 and: [b = Float infinity]
                        """);
        assertEvaluatesToTrue("""
                        | f |
                        f := Float infinity shallowCopy.
                        ByteArray adoptInstance: f.
                        f = #[0 0 0 0 0 0 16rF0 16r7F]
                        """);
    }

    @Test
    public void testChangeClassRequiresTwoWords() {
        for (final String object : new String[]{"Bitmap new: 1", "Bitmap new: 3", "ByteArray new: 4", "ByteArray new: 16", "DoubleWordArray new: 2"}) {
            assertEvaluatesToTrue("""
                            | o |
                            o := %s.
                            ([BoxedFloat64 adoptInstance: o. false] on: Error do: [:e | true]) and: [o class ~~ BoxedFloat64]
                            """.formatted(object));
        }
    }

    @Test
    public void testBecome() {
        assertEvaluatesToTrue("""
                        | f g a |
                        f := Float infinity shallowCopy.
                        g := Float nan shallowCopy.
                        a := {f. g}.
                        f become: g.
                        a first isNaN and: [a second = Float infinity]
                        """);
        assertEvaluatesToTrue("""
                        | f s a |
                        f := Float infinity shallowCopy.
                        s := 'abc' copy.
                        a := {f}.
                        f becomeForward: s.
                        a first == s
                        """);
    }
}
