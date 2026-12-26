/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.FloatArrayPlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

@SuppressWarnings("static-method")
public final class FloatArrayPluginTest extends AbstractSqueakTestCaseWithDummyImage {
    @Test
    public void testDotProductAccumulatesInDoublePrecision() {
        final Primitive1 primitive = (Primitive1) newPrimitive("primitiveDotProduct");
        /* 1.0 + 1.0e-4f * 1.0e-4f is not representable as a 32-bit float. */
        final float[] values = {1.0f, 1.0e-4f};
        assertEquals(1.0 + (double) 1.0e-4f * 1.0e-4f, (double) primitive.execute(null, floatArray(values), floatArray(values)), 0);
        assertEquals(26.0, (double) primitive.execute(null, floatArray(4.0f, 6.0f), floatArray(2.0f, 3.0f)), 0);
        assertEquals(0.0, (double) primitive.execute(null, floatArray(), floatArray()), 0);
    }

    @Test
    public void testDotProductMatchesDoubleArithmetic() {
        final Primitive1 primitive = (Primitive1) newPrimitive("primitiveDotProduct");
        final Random random = new Random(42);
        for (int round = 0; round < 1000; round++) {
            final float[] a = new float[random.nextInt(1, 32)];
            final float[] b = new float[a.length];
            double expected = 0;
            for (int i = 0; i < a.length; i++) {
                /* Raw bit patterns cover subnormals and widely differing exponents. */
                a[i] = finiteFloat(random);
                b[i] = finiteFloat(random);
                expected += (double) a[i] * b[i];
            }
            final double actual = (double) primitive.execute(null, floatArray(a), floatArray(b));
            assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
        }
    }

    @Test
    public void testNormalizeComputesInDoublePrecision() {
        final Primitive0 primitive = (Primitive0) newPrimitive("primitiveNormalize");
        /* The sum of squares of the last case overflows a 32-bit float but not a double. */
        final float[][] cases = {{1.0f, 1.0e-4f, -3.5f, 1.0e10f, 7.0f}, {0.1f, 0.2f, 0.3f}, {3.0e30f, 4.0e30f}};
        for (final float[] values : cases) {
            final NativeObject receiver = floatArray(values);
            assertSame(receiver, primitive.execute(null, receiver));
            assertArrayEquals(toBits(normalized(values)), receiver.getIntStorage());
        }
        assertArrayEquals(new float[]{0.6f, 0.8f}, normalized(3.0e30f, 4.0e30f), 1.0e-7f);
        assertSame(PrimitiveFailed.BAD_RECEIVER, assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, floatArray(0.0f, 0.0f))));
    }

    @Test
    public void testSumAndDotProductBoxResultsThatAreNotSmallFloats() {
        final Primitive0 sum = (Primitive0) newPrimitive("primitiveSum");
        assertEquals(3.5, sum.execute(null, floatArray(1.0f, 2.5f)));
        assertTrue(sum.execute(null, floatArray(1.0f, Float.NaN)) instanceof final FloatObject f && f.isNaN());
        assertTrue(sum.execute(null, floatArray(1.0f, Float.POSITIVE_INFINITY)) instanceof final FloatObject f && f.isPositiveInfinity());
        final Primitive1 dotProduct = (Primitive1) newPrimitive("primitiveDotProduct");
        assertTrue(dotProduct.execute(null, floatArray(1.0f, Float.NaN), floatArray(1.0f, 1.0f)) instanceof final FloatObject f && f.isNaN());
        assertTrue(dotProduct.execute(null, floatArray(Float.NEGATIVE_INFINITY), floatArray(2.0f)) instanceof final FloatObject f && f.isNegativeInfinity());
    }

    @Test
    public void testEqualComparesFloatValues() {
        final Primitive1 equal = (Primitive1) newPrimitive("primitiveEqual");
        assertEquals(true, equal.execute(null, floatArray(1.0f, 2.5f), floatArray(1.0f, 2.5f)));
        assertEquals(true, equal.execute(null, floatArray(0.0f, 2.5f), floatArray(-0.0f, 2.5f)));
        assertEquals(false, equal.execute(null, floatArray(1.0f, 2.5f), floatArray(1.0f, 2.0f)));
        assertEquals(false, equal.execute(null, floatArray(1.0f, 2.5f), floatArray(1.0f)));
        assertEquals(false, equal.execute(null, floatArray(Float.NaN), floatArray(Float.NaN)));
    }

    @Test
    public void testAtPutAnswersArgument() {
        final Primitive2 atPut = (Primitive2) newPrimitive("primitiveAtPut");
        final NativeObject receiver = floatArray(0.0f, 0.0f);
        assertEquals(3L, atPut.execute(null, receiver, 1L, 3L));
        final FloatObject nan = FloatObject.valueOf(Double.NaN);
        assertSame(nan, atPut.execute(null, receiver, 2L, nan));
        assertArrayEquals(toBits(3.0f, Float.NaN), receiver.getIntStorage());
    }

    /* Mirrors FloatArrayPlugin>>primitiveNormalize of the OpenSmalltalk VM. */
    private static float[] normalized(final float... values) {
        double length = 0;
        for (final float value : values) {
            length += (double) value * value;
        }
        length = Math.sqrt(length);
        final float[] result = new float[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = (float) (values[i] / length);
        }
        return result;
    }

    private static float finiteFloat(final Random random) {
        float value;
        do {
            value = Float.intBitsToFloat(random.nextInt());
        } while (!Float.isFinite(value));
        return value;
    }

    private static int[] toBits(final float... values) {
        final int[] bits = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            bits[i] = Float.floatToRawIntBits(values[i]);
        }
        return bits;
    }

    private static NativeObject floatArray(final float... values) {
        return NativeObject.newNativeInts(image.bitmapClass, toBits(values));
    }

    private static AbstractPrimitiveNode newPrimitive(final String name) {
        return new FloatArrayPlugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains(
                        name)).findFirst().orElseThrow().createNode();
    }
}
