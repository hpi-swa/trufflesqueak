/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import com.oracle.truffle.api.CompilerDirectives;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

/**
 * Helpers for boxed floats (BoxedFloat64), which are {@link NativeObject}s of class {@code Float}
 * with two 32-bit words. The words are in memory order (least significant word first), just like
 * in image files and in the OpenSmalltalk VM on little-endian platforms. Boxed floats can
 * therefore be read, written, copied, and accessed like any other words object. Only
 * {@code Float>>#basicAt:} and {@code Float>>#basicAt:put:} (primitives 38 and 39) present them
 * to the image in big-endian order.
 */
public final class BoxedFloat {
    public static final int PRECISION = 53;
    public static final int WORD_LENGTH = 2;
    public static final int LOW_INDEX = 0;
    public static final int HIGH_INDEX = 1;

    private BoxedFloat() {
    }

    /**
     * Only finite doubles that are not subnormal are unboxed (SmallFloat64). Like in Spur, NaN,
     * infinities, and subnormal doubles are always boxed (BoxedFloat64), because images may rely
     * on this (e.g., {@code Float>>#isDenormalized} in Cuis).
     */
    public static boolean isUnboxable(final double value) {
        /* Shift out the sign bit, exponent bits are then the 11 most significant bits. */
        final long bits = Double.doubleToRawLongBits(value) << 1;
        /* Exponent bits are neither all zero (zero, subnormal) nor all one (NaN, infinity). */
        return Long.compareUnsigned(bits - (1L << 53), 0x7FEL << 53) < 0 || bits == 0;
    }

    public static Object boxIfNecessary(final SqueakImageContext image, final double value) {
        return isUnboxable(value) ? (Object) value : valueOf(image, value);
    }

    public static NativeObject valueOf(final SqueakImageContext image, final double value) {
        final int[] words = new int[WORD_LENGTH];
        if (UnsafeUtils.canAccessIntsAsDouble()) {
            UnsafeUtils.putDouble(words, 0, value);
        } else {
            final long bits = Double.doubleToRawLongBits(value);
            words[LOW_INDEX] = (int) bits;
            words[HIGH_INDEX] = (int) (bits >> 32);
        }
        return NativeObject.newNativeInts(image.floatClass, words);
    }

    public static Object newFrom(final SqueakImageChunk chunk) {
        assert chunk.getBytes().length == Long.BYTES;
        final double value = Double.longBitsToDouble(VarHandleUtils.getLong(chunk.getBytes(), 0));
        if (isUnboxable(value)) {
            final Object object = value;
            chunk.setObject(object);
            return object;
        } else {
            return NativeObject.newNativeInts(chunk);
        }
    }

    public static NativeObject copy(final NativeObject original) {
        return new NativeObject(original, getWords(original).clone());
    }

    /**
     * Reads both words at once if possible. Compiled code then needs a single read, and the
     * compiler can use the value of a boxed float from {@link #valueOf} directly if it does not
     * have to allocate the boxed float (e.g., an intermediate result).
     */
    public static double getValue(final NativeObject object) {
        final int[] words = getWords(object);
        if (UnsafeUtils.canAccessIntsAsDouble()) {
            return UnsafeUtils.getDouble(words, 0);
        } else {
            return Double.longBitsToDouble((long) words[HIGH_INDEX] << 32 | Integer.toUnsignedLong(words[LOW_INDEX]));
        }
    }

    /** Sets the word at {@link #LOW_INDEX} or {@link #HIGH_INDEX}. */
    public static void setWord(final NativeObject object, final int index, final int value) {
        getWords(object)[index] = value;
    }

    /**
     * Answers the words of a boxed float. The null check is more than an assertion: it tells the
     * compiler that the storage is non-null (and it usually is free, as the access that follows
     * traps for null). Without it, an unsafe access keeps its path for a null object (an off-heap
     * access at the given offset), which crashed compiled code on Native Image.
     */
    private static int[] getWords(final NativeObject object) {
        final int[] words = object.getIntStorage();
        if (words == null) {
            throw CompilerDirectives.shouldNotReachHere("Boxed floats must have words");
        }
        assert words.length == WORD_LENGTH;
        return words;
    }

    public static long getBits(final NativeObject object) {
        return Double.doubleToRawLongBits(getValue(object));
    }

}
