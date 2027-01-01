/*
 * Copyright (c) 2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

@SuppressWarnings("static-method")
public final class Matrix2x3PluginTest extends AbstractSqueakTestCaseWithImage {
    private static final String MATRICES = String.join(" ",
                    "a := MatrixTransform2x3 new. a a11: 2.0; a12: 0.5; a13: 5.0; a21: -1.5; a22: 3.0; a23: 7.0.",
                    "b := MatrixTransform2x3 new. b a11: 0.25; a12: -4.0; a13: 1.0; a21: 6.0; a22: 0.75; a23: -2.0.",
                    "elements := [:m | {m a11. m a12. m a13. m a21. m a22. m a23}].");

    private static void assertEvaluatesToTrue(final String... lines) {
        /* Unhandled errors would open a debugger in the image and block the test. */
        assertTrue(String.join("\n", lines), (boolean) evaluate("[" + String.join(" ", lines) + "] on: Error do: [:e | false]"));
    }

    @Test
    public void testComposeMatrix() {
        assertEvaluatesToTrue("| a b elements r |", MATRICES,
                        "r := a composedWithLocal: b into: MatrixTransform2x3 new.",
                        "(elements value: r) = {3.5. -7.625. 6.0. 17.625. 8.25. -0.5}");
    }

    /** The result matrix may be one of the operands. */
    @Test
    public void testComposeMatrixIntoOperand() {
        assertEvaluatesToTrue("| a b elements expected r |", MATRICES,
                        "expected := elements value: (a composedWithLocal: b into: MatrixTransform2x3 new).",
                        "r := a copy. (r composedWithLocal: b into: r) == r and: [(elements value: r) = expected]");
        assertEvaluatesToTrue("| a b elements expected r |", MATRICES,
                        "expected := elements value: (a composedWithLocal: b into: MatrixTransform2x3 new).",
                        "r := b copy. (a composedWithLocal: r into: r) == r and: [(elements value: r) = expected]");
        assertEvaluatesToTrue("| a b elements expected r |", MATRICES,
                        "expected := elements value: (a composedWithLocal: a into: MatrixTransform2x3 new).",
                        "r := a copy. (r composedWithLocal: r into: r) == r and: [(elements value: r) = expected]");
    }

    /** Like the fallback code and the OpenSmalltalk VM, the primitives treat negative zero as zero. */
    @Test
    public void testIsIdentityWithNegativeZero() {
        assertEvaluatesToTrue("| m |",
                        "m := MatrixTransform2x3 identity. m a12: -0.0; a13: -0.0; a21: -0.0; a23: -0.0.",
                        "(m basicAt: 2) = 16r80000000 and: [m isIdentity and: [m isPureTranslation]]");
        assertEvaluatesToTrue("| m | m := MatrixTransform2x3 identity. m isIdentity and: [m isPureTranslation]");
        assertEvaluatesToTrue("| m | m := MatrixTransform2x3 withOffset: 3 @ 4. m isIdentity not and: [m isPureTranslation]");
        assertEvaluatesToTrue("| m | m := MatrixTransform2x3 withScale: 2 @ 2. m isIdentity not and: [m isPureTranslation not]");
    }

    @Test
    public void testTransformAndInvertPoint() {
        assertEvaluatesToTrue("| a b elements |", MATRICES,
                        "(a localPointToGlobal: 3 @ 4) = (13 @ 15) and: [(a localPointToGlobal: 3.5 @ 4.25) = (14 @ 15)]");
        assertEvaluatesToTrue("| a b elements |", MATRICES,
                        "(a globalPointToLocal: 13 @ 14.5) = (3 @ 4) and: [(a globalPointToLocal: (a localPointToGlobal: 20 @ 30)) = (20 @ 30)]");
        /* A singular matrix cannot be inverted by the primitive. */
        assertEvaluatesToTrue("[(MatrixTransform2x3 new) globalPointToLocal: 1 @ 2] on: Error do: [:e | nil]. true");
    }

    @Test
    public void testTransformAndInvertRect() {
        assertEvaluatesToTrue("| a b elements r dst |", MATRICES,
                        "dst := Rectangle new.",
                        "r := a localBounds: (1 @ 2 corner: 3 @ 4) toGlobal: dst.",
                        "r == dst and: [r = (8 @ 9 corner: 13 @ 18)]");
        assertEvaluatesToTrue("| a b elements r dst |", MATRICES,
                        "dst := Rectangle new.",
                        "r := (MatrixTransform2x3 withScale: 2 @ 4) globalBounds: (2 @ 8 corner: 6 @ 16) toLocal: dst.",
                        "r == dst and: [r = (1 @ 2 corner: 3 @ 4)]");
    }

    /** Rectangles without points must fail the primitives instead of raising a host exception. */
    @Test
    public void testRectPrimitivesWithoutPoints() {
        for (final String send : new String[]{"localBounds: src toGlobal: Rectangle new", "globalBounds: src toLocal: Rectangle new"}) {
            assertEvaluatesToTrue("| src |",
                            "src := Rectangle new.",
                            "[MatrixTransform2x3 identity " + send + ". false] on: Error do: [:e | true]");
            assertEvaluatesToTrue("| src |",
                            "src := Rectangle basicNew. src instVarAt: 1 put: 1 @ 2; instVarAt: 2 put: #(3 4).",
                            "[MatrixTransform2x3 identity " + send + ". false] on: Error do: [:e | true]");
        }
    }

    /** Results that do not fit into 64 bits must fail the primitive instead of being clamped. */
    @Test
    public void testResultsBeyondLongRange() {
        assertEvaluatesToTrue("(MatrixTransform2x3 identity localPointToGlobal: (2 raisedTo: 63) asFloat @ 0) x = (2 raisedTo: 63)");
        assertEvaluatesToTrue("(MatrixTransform2x3 identity globalPointToLocal: 0 @ (2 raisedTo: 63) asFloat) y = (2 raisedTo: 63)");
        assertEvaluatesToTrue("(MatrixTransform2x3 identity localPointToGlobal: (2 raisedTo: 62) @ (2 raisedTo: 62) negated) = ((2 raisedTo: 62) @ (2 raisedTo: 62) negated)");
    }

    /** Coordinates may be boxed floats. */
    @Test
    public void testBoxedFloatCoordinates() {
        assertEvaluatesToTrue("[MatrixTransform2x3 identity localPointToGlobal: Float nan @ 0] on: Error do: [:e | nil]. true");
        assertEvaluatesToTrue("[MatrixTransform2x3 identity localPointToGlobal: Float infinity @ 0] on: Error do: [:e | nil]. true");
        assertEvaluatesToTrue("(MatrixTransform2x3 identity localPointToGlobal: 1.0e-300 @ 2) = (0 @ 2)");
    }
}
