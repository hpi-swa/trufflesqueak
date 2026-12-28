/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

public final class FloatObject extends AbstractSqueakObjectWithHash {
    public static final int PRECISION = 53;
    public static final int WORD_LENGTH = 2;
    private double doubleValue;

    public FloatObject() {
        super();
    }

    public FloatObject(final SqueakImageChunk chunk, final double doubleValue) {
        super(chunk);
        this.doubleValue = doubleValue;
    }

    public FloatObject(final double doubleValue) {
        super();
        this.doubleValue = doubleValue;
    }

    public FloatObject(final FloatObject original) {
        super(original);
        doubleValue = original.doubleValue;
    }

    @Override
    public void fillin(final SqueakImageChunk chunk) {
        // Nothing to do.
    }

    @Override
    public ClassObject getSqueakClass() {
        return getSqueakClass(SqueakImageContext.getSlow());
    }

    @Override
    public ClassObject getSqueakClass(final SqueakImageContext image) {
        return image.floatClass;
    }

    @Override
    protected AbstractSqueakObjectWithHash getForwardingPointer() {
        return this; // FloatObject cannot be forwarded
    }

    @Override
    public AbstractSqueakObjectWithHash resolveForwardingPointer() {
        return this; // FloatObject cannot be forwarded
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        // Nothing to do
    }

    /**
     * Only finite doubles that are not subnormal are unboxed (SmallFloat64). Like in Spur, NaN,
     * infinities, and subnormal doubles are always represented as {@link FloatObject}
     * (BoxedFloat64), because images may rely on this (e.g., {@code Float>>#isDenormalized} in
     * Cuis).
     */
    public static boolean isUnboxable(final double value) {
        /* Shift out the sign bit, exponent bits are then the 11 most significant bits. */
        final long bits = Double.doubleToRawLongBits(value) << 1;
        /*
         * Exponent bits are neither all zero (zero, subnormal) nor all one (NaN, infinity). Most
         * values are normal: without the probability, the compiler assumes that every other value
         * needs the check for zero.
         */
        return CompilerDirectives.injectBranchProbability(CompilerDirectives.LIKELY_PROBABILITY, Long.compareUnsigned(bits - (1L << 53), 0x7FEL << 53) < 0) || bits == 0;
    }

    public static Object boxIfNecessary(final double value) {
        return isUnboxable(value) ? (Object) value : new FloatObject(value);
    }

    public static FloatObject valueOf(final double value) {
        return new FloatObject(value);
    }

    public static Object newFrom(final SqueakImageChunk chunk) {
        assert chunk.getBytes().length == 2 * Integer.BYTES;
        final long lowValue = Integer.toUnsignedLong(VarHandleUtils.getInt(chunk.getBytes(), 0));
        final long highValue = Integer.toUnsignedLong(VarHandleUtils.getInt(chunk.getBytes(), 1));
        final double value = Double.longBitsToDouble(highValue << 32 | lowValue);
        if (isUnboxable(value)) {
            final Object object = value;
            chunk.setObject(object);
            return object;
        } else {
            return new FloatObject(chunk, value);
        }
    }

    public void become(final FloatObject other) {
        final double otherValue = other.doubleValue;
        other.doubleValue = doubleValue;
        doubleValue = otherValue;
    }

    public long getHigh() {
        return Integer.toUnsignedLong((int) (Double.doubleToRawLongBits(doubleValue) >> 32));
    }

    public long getLow() {
        return Integer.toUnsignedLong((int) Double.doubleToRawLongBits(doubleValue));
    }

    public void setHigh(final long value) {
        assert 0 <= value && value <= NativeObject.INTEGER_MAX;
        setWords(value, getLow());
    }

    public void setLow(final long value) {
        assert 0 <= value && value <= NativeObject.INTEGER_MAX;
        setWords(getHigh(), value);
    }

    private void setWords(final long high, final long low) {
        doubleValue = Double.longBitsToDouble(high << 32 | low);
    }

    public byte[] getBytes() {
        return getBytes(doubleValue);
    }

    public static byte[] getBytes(final double value) {
        final long bits = Double.doubleToRawLongBits(value);
        return new byte[]{(byte) (bits >> 56), (byte) (bits >> 48), (byte) (bits >> 40), (byte) (bits >> 32),
                        (byte) (bits >> 24), (byte) (bits >> 16), (byte) (bits >> 8), (byte) bits};
    }

    public boolean isFinite() {
        return Double.isFinite(doubleValue);
    }

    public boolean isInfinite() {
        return Double.isInfinite(doubleValue);
    }

    public boolean isNaN() {
        return Double.isNaN(doubleValue);
    }

    public boolean isPositive() {
        return doubleValue >= 0;
    }

    public boolean isPositiveInfinity() {
        return doubleValue == Double.POSITIVE_INFINITY;
    }

    public boolean isNegativeInfinity() {
        return doubleValue == Double.NEGATIVE_INFINITY;
    }

    public boolean isZero() {
        return doubleValue == 0;
    }

    @Override
    public int getNumSlots() {
        return 1; /* FIXME: inconsistent with size (not counting in header for some reason) */
    }

    @Override
    public int instsize() {
        return 0;
    }

    @Override
    public int size() {
        return WORD_LENGTH;
    }

    public double getValue() {
        return doubleValue;
    }

    @Override
    public void write(final SqueakImageWriter writer) {
        writer.writeObjectHeader(getNumSlots(), getSqueakHash(), getSqueakClass(), 0);
        writer.writeLong(Double.doubleToRawLongBits(doubleValue));
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return Double.toString(doubleValue);
    }
}
