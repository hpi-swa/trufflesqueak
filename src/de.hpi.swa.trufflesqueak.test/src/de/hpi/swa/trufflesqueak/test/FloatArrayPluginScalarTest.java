/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertSame;

import java.util.Arrays;
import java.util.function.DoubleBinaryOperator;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.FloatArrayPlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

@SuppressWarnings("static-method")
public final class FloatArrayPluginScalarTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final float[] VALUES = {1.0f, 0.1f, -3.5f, 1.0e10f, 7.0f, 1.0e-3f, 123456.79f, 0.0f};
    /* Most of these are not representable as 32-bit floats. */
    private static final double[] SCALARS = {0.1, 1.0 / 3.0, 3.0, -7.25, 1.0e-3, 123456.789, Math.PI};

    @Test
    public void testAddScalarComputesInDoublePrecision() {
        assertScalarPrimitive("primitiveAddScalar", (value, scalar) -> value + scalar);
    }

    @Test
    public void testSubScalarComputesInDoublePrecision() {
        assertScalarPrimitive("primitiveSubScalar", (value, scalar) -> value - scalar);
    }

    @Test
    public void testMulScalarComputesInDoublePrecision() {
        assertScalarPrimitive("primitiveMulScalar", (value, scalar) -> value * scalar);
    }

    @Test
    public void testDivScalarMultipliesByReciprocal() {
        assertScalarPrimitive("primitiveDivScalar", (value, scalar) -> value * (1.0 / scalar));
        /*
         * Recorded on the OpenSmalltalk VM: the exact quotient is halfway between two floats and
         * would round to 0x38498BC0, the product with the reciprocal rounds to 0x38498BC1.
         */
        final NativeObject receiver = NativeObject.newNativeInts(image.bitmapClass, new int[]{0x35C17BEC});
        ((Primitive1) newPrimitive("primitiveDivScalar")).execute(null, receiver, 0.3 * 0.1);
        assertArrayEquals(new int[]{0x38498BC1}, receiver.getIntStorage());
    }

    private static void assertScalarPrimitive(final String name, final DoubleBinaryOperator reference) {
        final Primitive1 primitive = (Primitive1) newPrimitive(name);
        for (final double scalar : SCALARS) {
            final int[] expected = new int[VALUES.length];
            for (int i = 0; i < VALUES.length; i++) {
                expected[i] = Float.floatToRawIntBits((float) reference.applyAsDouble(VALUES[i], scalar));
            }
            final NativeObject receiver = floatArray(VALUES);
            assertSame(receiver, primitive.execute(null, receiver, scalar));
            assertArrayEquals(name + " with " + scalar, expected, receiver.getIntStorage());
        }
    }

    private static NativeObject floatArray(final float... values) {
        final int[] bits = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            bits[i] = Float.floatToRawIntBits(values[i]);
        }
        return NativeObject.newNativeInts(image.bitmapClass, bits);
    }

    private static AbstractPrimitiveNode newPrimitive(final String name) {
        return new FloatArrayPlugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains(
                        name)).findFirst().orElseThrow().createNode();
    }
}
