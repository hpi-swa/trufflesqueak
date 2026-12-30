/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * Vector API loops of the float array plugins. The storage of a FloatArray is an {@code int[]} and
 * the storage of a Float64Array is a {@code long[]}. Each loop computes element by element what its
 * scalar tail computes. Sums are not computed here: adding in another order rounds differently.
 * Float64Array divisions are not either: vectors of two doubles do not divide faster.
 * Float and double vectors are not converted into each other because the Graal compiler does not
 * compile these conversions to SIMD code on all platforms, and one such operation keeps all vector
 * operations of a compilation unit from being compiled to SIMD code.
 */
final class FloatVectors {
    private static final VectorSpecies<Integer> INTS = IntVector.SPECIES_PREFERRED;
    private static final VectorSpecies<Float> FLOATS = FloatVector.SPECIES_PREFERRED;
    private static final VectorSpecies<Long> LONGS = LongVector.SPECIES_PREFERRED;
    private static final VectorSpecies<Double> DOUBLES = DoubleVector.SPECIES_PREFERRED;

    private FloatVectors() {
    }

    private static FloatVector floats(final int[] ints, final int i) {
        return IntVector.fromArray(INTS, ints, i).reinterpretAsFloats();
    }

    private static DoubleVector doubles(final long[] longs, final int i) {
        return LongVector.fromArray(LONGS, longs, i).reinterpretAsDoubles();
    }

    /* FloatArray */

    static void add(final int[] ints1, final int[] ints2) {
        final int length = ints1.length;
        final int bound = INTS.loopBound(length);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints1, i).add(floats(ints2, i)).reinterpretAsInts().intoArray(ints1, i);
        }
        for (; i < length; i++) {
            ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) + Float.intBitsToFloat(ints2[i]));
        }
    }

    static void sub(final int[] ints1, final int[] ints2) {
        final int length = ints1.length;
        final int bound = INTS.loopBound(length);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints1, i).sub(floats(ints2, i)).reinterpretAsInts().intoArray(ints1, i);
        }
        for (; i < length; i++) {
            ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) - Float.intBitsToFloat(ints2[i]));
        }
    }

    static void mul(final int[] ints1, final int[] ints2) {
        final int length = ints1.length;
        final int bound = INTS.loopBound(length);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints1, i).mul(floats(ints2, i)).reinterpretAsInts().intoArray(ints1, i);
        }
        for (; i < length; i++) {
            ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) * Float.intBitsToFloat(ints2[i]));
        }
    }

    static void div(final int[] ints1, final int[] ints2) {
        final int length = ints1.length;
        final int bound = INTS.loopBound(length);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints1, i).div(floats(ints2, i)).reinterpretAsInts().intoArray(ints1, i);
        }
        for (; i < length; i++) {
            ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) / Float.intBitsToFloat(ints2[i]));
        }
    }

    static void add(final int[] ints, final float scalar) {
        final int length = ints.length;
        final int bound = INTS.loopBound(length);
        final FloatVector scalars = FloatVector.broadcast(FLOATS, scalar);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints, i).add(scalars).reinterpretAsInts().intoArray(ints, i);
        }
        for (; i < length; i++) {
            ints[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints[i]) + scalar);
        }
    }

    static void sub(final int[] ints, final float scalar) {
        final int length = ints.length;
        final int bound = INTS.loopBound(length);
        final FloatVector scalars = FloatVector.broadcast(FLOATS, scalar);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints, i).sub(scalars).reinterpretAsInts().intoArray(ints, i);
        }
        for (; i < length; i++) {
            ints[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints[i]) - scalar);
        }
    }

    static void mul(final int[] ints, final float scalar) {
        final int length = ints.length;
        final int bound = INTS.loopBound(length);
        final FloatVector scalars = FloatVector.broadcast(FLOATS, scalar);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            floats(ints, i).mul(scalars).reinterpretAsInts().intoArray(ints, i);
        }
        for (; i < length; i++) {
            ints[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints[i]) * scalar);
        }
    }

    /** Answer whether an element is 0.0 or -0.0. */
    static boolean anyZero(final int[] ints) {
        final int length = ints.length;
        final int bound = INTS.loopBound(length);
        final FloatVector zero = FloatVector.zero(FLOATS);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            if (floats(ints, i).compare(VectorOperators.EQ, zero).anyTrue()) {
                return true;
            }
        }
        for (; i < length; i++) {
            if (Float.intBitsToFloat(ints[i]) == 0) {
                return true;
            }
        }
        return false;
    }

    /** Compare the values, not their bits: 0.0 equals -0.0, and NaN does not equal NaN. */
    static boolean equal(final int[] ints1, final int[] ints2) {
        final int length = ints1.length;
        final int bound = INTS.loopBound(length);
        int i = 0;
        for (; i < bound; i += INTS.length()) {
            if (floats(ints1, i).compare(VectorOperators.NE, floats(ints2, i)).anyTrue()) {
                return false;
            }
        }
        for (; i < length; i++) {
            if (Float.intBitsToFloat(ints1[i]) != Float.intBitsToFloat(ints2[i])) {
                return false;
            }
        }
        return true;
    }

    /* Float64Array */

    static void add(final long[] longs1, final long[] longs2) {
        final int length = longs1.length;
        final int bound = LONGS.loopBound(length);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs1, i).add(doubles(longs2, i)).reinterpretAsLongs().intoArray(longs1, i);
        }
        for (; i < length; i++) {
            longs1[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs1[i]) + Double.longBitsToDouble(longs2[i]));
        }
    }

    static void sub(final long[] longs1, final long[] longs2) {
        final int length = longs1.length;
        final int bound = LONGS.loopBound(length);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs1, i).sub(doubles(longs2, i)).reinterpretAsLongs().intoArray(longs1, i);
        }
        for (; i < length; i++) {
            longs1[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs1[i]) - Double.longBitsToDouble(longs2[i]));
        }
    }

    static void mul(final long[] longs1, final long[] longs2) {
        final int length = longs1.length;
        final int bound = LONGS.loopBound(length);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs1, i).mul(doubles(longs2, i)).reinterpretAsLongs().intoArray(longs1, i);
        }
        for (; i < length; i++) {
            longs1[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs1[i]) * Double.longBitsToDouble(longs2[i]));
        }
    }


    static void add(final long[] longs, final double scalar) {
        final int length = longs.length;
        final int bound = LONGS.loopBound(length);
        final DoubleVector scalars = DoubleVector.broadcast(DOUBLES, scalar);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs, i).add(scalars).reinterpretAsLongs().intoArray(longs, i);
        }
        for (; i < length; i++) {
            longs[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs[i]) + scalar);
        }
    }

    static void sub(final long[] longs, final double scalar) {
        final int length = longs.length;
        final int bound = LONGS.loopBound(length);
        final DoubleVector scalars = DoubleVector.broadcast(DOUBLES, scalar);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs, i).sub(scalars).reinterpretAsLongs().intoArray(longs, i);
        }
        for (; i < length; i++) {
            longs[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs[i]) - scalar);
        }
    }

    static void mul(final long[] longs, final double scalar) {
        final int length = longs.length;
        final int bound = LONGS.loopBound(length);
        final DoubleVector scalars = DoubleVector.broadcast(DOUBLES, scalar);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            doubles(longs, i).mul(scalars).reinterpretAsLongs().intoArray(longs, i);
        }
        for (; i < length; i++) {
            longs[i] = Double.doubleToRawLongBits(Double.longBitsToDouble(longs[i]) * scalar);
        }
    }


    /** Answer whether an element is 0.0 or -0.0. */
    static boolean anyZero(final long[] longs) {
        final int length = longs.length;
        final int bound = LONGS.loopBound(length);
        final DoubleVector zero = DoubleVector.zero(DOUBLES);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            if (doubles(longs, i).compare(VectorOperators.EQ, zero).anyTrue()) {
                return true;
            }
        }
        for (; i < length; i++) {
            if (Double.longBitsToDouble(longs[i]) == 0) {
                return true;
            }
        }
        return false;
    }

    /** Compare the values, not their bits: 0.0 equals -0.0, and NaN does not equal NaN. */
    static boolean equal(final long[] longs1, final long[] longs2) {
        final int length = longs1.length;
        final int bound = LONGS.loopBound(length);
        int i = 0;
        for (; i < bound; i += LONGS.length()) {
            if (doubles(longs1, i).compare(VectorOperators.NE, doubles(longs2, i)).anyTrue()) {
                return false;
            }
        }
        for (; i < length; i++) {
            if (Double.longBitsToDouble(longs1[i]) != Double.longBitsToDouble(longs2[i])) {
                return false;
            }
        }
        return true;
    }
}
