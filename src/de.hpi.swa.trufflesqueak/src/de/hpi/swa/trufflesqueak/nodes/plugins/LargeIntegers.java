/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.RespecializeException;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.nodes.primitives.impl.ArithmeticPrimitives.AbstractArithmeticPrimitiveNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.ReflectionUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

public final class LargeIntegers extends AbstractPrimitiveFactoryHolder {
    /* Larger results are left to BigInteger, which rejects what it cannot represent. */
    private static final int MAX_SHIFT_RESULT_BYTES = 1 << 24;
    private static final Field BIG_INTEGER_MAG_FIELD = ReflectionUtils.lookupField(BigInteger.class, "mag");
    private static final Constructor<?> BIG_INTEGER_INT_ARRAY_INT_CTOR = ReflectionUtils.lookupConstructor(BigInteger.class, int[].class, int.class);

    private static final BigInteger ONE_SHIFTED_BY_64 = BigInteger.ONE.shiftLeft(64);
    @CompilationFinal(dimensions = 1) public static final byte[] LONG_MIN_OVERFLOW_RESULT_BYTES = toByteArray(BigInteger.valueOf(Long.MIN_VALUE).abs());

    private static final ArithmeticException LARGE_INTEGER_OUT_OF_INT_RANGE = new ArithmeticException("Large integer out of int range");
    private static final ArithmeticException LARGE_INTEGER_OUT_OF_LONG_RANGE = new ArithmeticException("Large integer out of long range");
    private static final String MODULE_NAME = "LargeIntegers v2.0 (TruffleSqueak)";

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primAnyBitFromTo")
    protected abstract static class PrimAnyBitFromToNode extends AbstractArithmeticPrimitiveNode implements Primitive2WithFallback {
        /* Tests bits of the magnitude, like for LargeIntegers, even for negative receivers. */
        @Specialization(guards = {"start >= 1", "stopArg >= 1"})
        protected static final boolean doLong(final long receiver, final long start, final long stopArg) {
            /* Math.abs(Long.MIN_VALUE) stays negative, but its unsigned value is the magnitude. */
            final long magnitude = Math.abs(receiver);
            final long stop = Math.min(stopArg, Long.SIZE);
            if (start > stop) {
                return BooleanObject.FALSE;
            }
            final long mask = (-1L >>> (Long.SIZE - (stop - start + 1))) << (start - 1);
            return BooleanObject.wrap((magnitude & mask) != 0);
        }

        @Specialization(guards = {"image.isLargeInteger(receiver)", "start >= 1", "stopArg >= 1"}, rewriteOn = {ArithmeticException.class})
        protected static final boolean doLargeIntegerAsLong(final NativeObject receiver, final long start, final long stopArg,
                        @SuppressWarnings("unused") @Bind final SqueakImageContext image) {
            return doLong(longValueExact(receiver), start, stopArg);
        }

        @Specialization(guards = {"image.isLargeInteger(receiver)", "start >= 1", "stopArg >= 1"})
        protected static final boolean doLargeInteger(final NativeObject receiver, final long start, final long stopArg,
                        @SuppressWarnings("unused") @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Cached final InlinedBranchProfile startLargerThanStopProfile,
                        @Cached final InlinedConditionProfile firstAndLastDigitIndexIdenticalProfile,
                        @Cached final InlinedBranchProfile firstDigitNonZeroProfile,
                        @Cached final InlinedBranchProfile middleDigitsNonZeroProfile,
                        @Cached final InlinedBranchProfile lastDigitProfile) {
            final long stop = Math.min(stopArg, highBitOfLargeInt(receiver));
            if (start > stop) {
                startLargerThanStopProfile.enter(node);
                return BooleanObject.FALSE;
            }
            final byte[] bytes = receiver.getByteStorage();
            final int firstDigitIndex = ((int) start - 1) / 8 + 1;
            final int lastDigitIndex = ((int) stop - 1) / 8 + 1;
            final int firstMask = 0xFF << ((int) start - 1) % 8 & 0xFF;
            final int lastMask = 0xFF >>> (7 - ((int) stop - 1) % 8);
            if (firstAndLastDigitIndexIdenticalProfile.profile(node, firstDigitIndex == lastDigitIndex)) {
                final int mask = firstMask & lastMask;
                final byte digit = bytes[firstDigitIndex - 1];
                return BooleanObject.wrap((digit & mask) != 0);
            } else {
                if ((bytes[firstDigitIndex - 1] & firstMask) != 0) {
                    firstDigitNonZeroProfile.enter(node);
                    return BooleanObject.TRUE;
                }
                for (int i = firstDigitIndex + 1; i < lastDigitIndex; i++) {
                    if (bytes[i - 1] != 0) {
                        middleDigitsNonZeroProfile.enter(node);
                        return BooleanObject.TRUE;
                    }
                }
                lastDigitProfile.enter(node);
                return BooleanObject.wrap((bytes[lastDigitIndex - 1] & lastMask) != 0);
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitAdd")
    protected abstract static class PrimDigitAddNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(rewriteOn = ArithmeticException.class)
        protected static final long doLong(final long lhs, final long rhs,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile sameSignProfile) {
            return Math.addExact(lhs, rhsNegatedOnDifferentSign(lhs, rhs, sameSignProfile, node));
        }

        @Specialization(replaces = "doLong")
        protected static final Object doLongWithOverflow(final long lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return add(image, lhs, rhs);
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return add(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(rhs)")
        protected static final Object doLongLargeInteger(final long lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return add(image, rhs, lhs);
        }

        @Specialization(guards = "image.isLargeInteger(lhs)")
        protected static final Object doLargeIntegerLong(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return add(image, lhs, rhs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitSubtract")
    protected abstract static class PrimDigitSubtractNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(rewriteOn = ArithmeticException.class)
        protected static final long doLong(final long lhs, final long rhs,
                        @Bind final Node node,
                        @Shared("sameSignProfile") @Cached final InlinedConditionProfile sameSignProfile) {
            return Math.subtractExact(lhs, rhsNegatedOnDifferentSign(lhs, rhs, sameSignProfile, node));
        }

        @Specialization(replaces = "doLong")
        protected static final Object doLongWithOverflow(final long lhs, final long rhs,
                        @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Shared("sameSignProfile") @Cached final InlinedConditionProfile sameSignProfile) {
            return subtract(image, lhs, rhsNegatedOnDifferentSign(lhs, rhs, sameSignProfile, node));
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return subtract(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(rhs)")
        protected static final Object doLongLargeInteger(final long lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return subtract(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(lhs)")
        protected static final Object doLargeIntegerLong(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return subtract(image, lhs, rhs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitMultiplyNegative")
    protected abstract static class PrimDigitMultiplyNegativeNode extends AbstractArithmeticPrimitiveNode implements Primitive2WithFallback {
        @Specialization(rewriteOn = ArithmeticException.class)
        protected static final long doLong(final long lhs, final long rhs, @SuppressWarnings("unused") final boolean neg) {
            return Math.multiplyExact(lhs, rhs);
        }

        @Specialization(replaces = "doLong")
        protected static final Object doLongWithOverflow(final long lhs, final long rhs, @SuppressWarnings("unused") final boolean neg,
                        @Bind final SqueakImageContext image) {
            return multiply(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(rhs)")
        protected static final Object doLongLargeInteger(final long lhs, final NativeObject rhs, @SuppressWarnings("unused") final boolean neg,
                        @Bind final SqueakImageContext image) {
            return multiply(image, rhs, lhs);
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs, @SuppressWarnings("unused") final boolean neg,
                        @Bind final SqueakImageContext image) {
            return multiply(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(lhs)")
        protected static final Object doLargeIntegerLong(final NativeObject lhs, final long rhs, @SuppressWarnings("unused") final boolean neg,
                        @Bind final SqueakImageContext image) {
            return multiply(image, lhs, rhs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitBitAnd")
    public abstract static class PrimDigitBitAndNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        public static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return and(image, lhs, rhs);
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)"})
        public static final Object doLargeInteger(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return and(image, lhs, rhs);
        }

        @Specialization(guards = {"image.isLargeInteger(rhs)"})
        public static final Object doLong(final long lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return and(image, rhs, lhs);
        }

        @Specialization(guards = {"lhs >= 0", "rhs >= 0"})
        protected static final long doLong(final long lhs, final long rhs) {
            return lhs & rhs;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitBitOr")
    public abstract static class PrimDigitBitOrNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        public static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return or(image, lhs, rhs);
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)"})
        public static final Object doLargeInteger(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return or(image, rhs, lhs);
        }

        @Specialization(guards = {"image.isLargeInteger(rhs)"})
        public static final Object doLong(final long lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return or(image, lhs, rhs);
        }

        @Specialization(guards = {"lhs >= 0", "rhs >= 0"})
        protected static final long doLong(final long lhs, final long rhs) {
            return lhs | rhs;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitBitShiftMagnitude")
    public abstract static class PrimDigitBitShiftMagnitudeNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "image.isLargeInteger(lhs)")
        protected static final Object doLargeInteger(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile isNotRepresentableProfile) {
            if (isNotRepresentableProfile.profile(node, rhs > Integer.MAX_VALUE)) {
                throw PrimitiveFailed.GENERIC_ERROR;
            } else {
                /* A magnitude cannot have more than Integer.MAX_VALUE bits, so smaller counts shift everything out. */
                return shiftLeft(image, lhs, (int) Math.max(rhs, -Integer.MAX_VALUE));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitBitXor")
    protected abstract static class PrimBitXorNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final Object doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return xor(image, lhs, rhs);
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)"})
        protected static final Object doLargeInteger(final NativeObject lhs, final long rhs,
                        @Bind final SqueakImageContext image) {
            return xor(image, rhs, lhs);
        }

        @Specialization(guards = {"lhs >= 0", "image.isLargeInteger(rhs)"})
        protected static final Object doLong(final long lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return xor(image, lhs, rhs);
        }

        @Specialization(guards = {"lhs >= 0", "rhs >= 0"})
        protected static final long doLong(final long lhs, final long rhs) {
            return lhs ^ rhs;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitCompare")
    protected abstract static class PrimDigitCompareNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected static final long doLong(final long lhs, final long rhs,
                        @Bind final Node node,
                        @Exclusive @Cached final InlinedConditionProfile smallerProfile,
                        @Exclusive @Cached final InlinedConditionProfile equalProfile) {
            if (smallerProfile.profile(node, lhs < rhs)) {
                return -1L;
            } else if (equalProfile.profile(node, lhs == rhs)) {
                return 0L;
            } else {
                return +1L;
            }
        }

        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final long doLargeInteger(final NativeObject lhs, final NativeObject rhs,
                        @Bind final SqueakImageContext image) {
            return compareTo(image, lhs, rhs);
        }

        @Specialization(guards = "image.isLargeInteger(rhs)")
        protected static final long doLongLargeInteger(final long lhs, final NativeObject rhs,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Shared("fitsIntoLongProfile") @Cached final InlinedConditionProfile fitsIntoLongProfile) {
            if (fitsIntoLongProfile.profile(node, fitsIntoLong(rhs))) {
                final long value = longValue(rhs);
                return value == lhs ? 0L : value < lhs ? 1L : -1L;
            } else {
                return image.isLargeNegativeInteger(rhs) ? 1L : -1L;
            }
        }

        @Specialization(guards = "image.isLargeInteger(lhs)")
        protected static final long doLargeIntegerLong(final NativeObject lhs, final long rhs,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Shared("fitsIntoLongProfile") @Cached final InlinedConditionProfile fitsIntoLongProfile) {
            if (fitsIntoLongProfile.profile(node, fitsIntoLong(lhs))) {
                final long value = longValue(lhs);
                return value == rhs ? 0L : value < rhs ? -1L : 1L;
            } else {
                return image.isLargeNegativeInteger(lhs) ? -1L : 1L;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primDigitDivNegative")
    protected abstract static class PrimDigitDivNegativeNode extends AbstractArithmeticPrimitiveNode implements Primitive2WithFallback {
        @TruffleBoundary
        @Specialization(guards = {"image.isLargeInteger(lhs)", "image.isLargeInteger(rhs)"})
        protected static final ArrayObject doLargeInteger(final NativeObject lhs, final NativeObject rhs, final boolean negative,
                        @Bind final SqueakImageContext image) {
            final BigInteger divisor = toBigInteger(image, rhs);
            if (divisor.signum() == 0) {
                throw PrimitiveFailed.BAD_ARGUMENT; // not normalized
            }
            final BigInteger[] divide = toBigInteger(image, lhs).divideAndRemainder(divisor);
            final Object[] result = digitDivNegative(negative, image, divide);
            if (divide[1].bitLength() < Long.SIZE) {
                result[1] = divide[1].longValue();
            } else {
                result[1] = toNativeObject(image, divide[1]);
            }
            return image.asArrayOfObjects(result);
        }

        @TruffleBoundary
        @Specialization(guards = {"image.isLargeInteger(lhs)", "rhs != 0"})
        protected static final ArrayObject doLargeIntegerLong(final NativeObject lhs, final long rhs, final boolean negative,
                        @Bind final SqueakImageContext image) {
            final BigInteger[] divide = toBigInteger(image, lhs).divideAndRemainder(BigInteger.valueOf(rhs));
            final Object[] result = digitDivNegative(negative, image, divide);
            result[1] = divide[1].longValue();
            return image.asArrayOfObjects(result);
        }

        @Specialization(guards = {"image.isLargeInteger(rhs)", "!isZero(rhs)"})
        protected static final ArrayObject doLongLargeInteger(final long lhs, final NativeObject rhs, @SuppressWarnings("unused") final boolean negative,
                        @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Shared("signProfile") @Cached final InlinedBranchProfile signProfile) {
            if (LargeIntegers.fitsIntoLong(rhs)) {
                return doLong(lhs, LargeIntegers.longValue(rhs), negative, image, node, signProfile);
            } else {
                return image.asArrayOfLongs(0L, lhs);
            }
        }

        @Specialization(guards = "rhs != 0")
        protected static final ArrayObject doLong(final long lhs, final long rhs, final boolean negative,
                        @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Shared("signProfile") @Cached final InlinedBranchProfile signProfile) {
            long divide = lhs / rhs;
            if (negative && divide >= 0 || !negative && divide < 0) {
                signProfile.enter(node);
                if (divide == Long.MIN_VALUE) {
                    return image.asArrayOfObjects(createLongMinOverflowResult(image), lhs % rhs);
                }
                divide = -divide;
            }
            return image.asArrayOfLongs(divide, lhs % rhs);
        }

        /** A large integer that is not normalized can be zero. */
        protected static final boolean isZero(final NativeObject value) {
            return LargeIntegers.fitsIntoLong(value) && LargeIntegers.longValue(value) == 0;
        }

        private static Object[] digitDivNegative(final boolean negative, final SqueakImageContext image, final BigInteger[] divide) {
            final Object[] result = new Object[2];
            if (negative != divide[0].signum() < 0) {
                if (divide[0].bitLength() < Long.SIZE) {
                    final long longValue = divide[0].longValue();
                    if (longValue == Long.MIN_VALUE) {
                        result[0] = createLongMinOverflowResult(image);
                    } else {
                        result[0] = -longValue;
                    }
                } else {
                    result[0] = toNativeObject(image, divide[0].negate());
                }
            } else {
                if (divide[0].bitLength() < Long.SIZE) {
                    result[0] = divide[0].longValue();
                } else {
                    result[0] = toNativeObject(image, divide[0]);
                }
            }
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primGetModuleName")
    protected abstract static class PrimGetModuleNameNode extends AbstractArithmeticPrimitiveNode implements Primitive0 {
        @Specialization
        protected final Object doGet(@SuppressWarnings("unused") final Object receiver) {
            return getContext().asByteString(MODULE_NAME);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primMontgomeryDigitLength")
    protected abstract static class PrimMontgomeryDigitLengthNode extends AbstractArithmeticPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doDigitLength(@SuppressWarnings("unused") final Object receiver) {
            return 32L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primMontgomeryTimesModulo")
    protected abstract static class PrimMontgomeryTimesModuloNode extends AbstractArithmeticPrimitiveNode implements Primitive3 {
        /* Words and their 64-bit products are unsigned, even when their Java values are negative. */
        private static final long LONG_MASK = 0xFFFFFFFFL;

        /*
         * Optimized version of montgomeryTimesModulo for integer-sized arguments.
         */
        @Specialization(rewriteOn = {RespecializeException.class})
        protected static final long doLongQuick(final long receiver, final long a, final long m, final long mInv) throws RespecializeException {
            if (!(fitsInOneWord(receiver) && fitsInOneWord(a) && fitsInOneWord(m))) {
                throw RespecializeException.transferToInterpreterInvalidateAndThrow();
            }
            final long accum3 = receiver * a;
            final long u = accum3 * mInv & LONG_MASK;
            final long accum2 = u * m;
            long accum = (accum2 & LONG_MASK) + (accum3 & LONG_MASK);
            accum = (accum >>> 32) + (accum2 >>> 32) + (accum3 >>> 32);
            long result = accum & LONG_MASK;
            if (!(accum >> 32 == 0 && result < m)) {
                result = result - m & LONG_MASK;
            }
            return result;
        }

        @Specialization(replaces = "doLongQuick")
        protected static final Object doGeneric(final Object receiver, final Object a, final Object m, final Object mInv,
                        @Bind final SqueakImageContext image,
                        @Bind final Node node,
                        @Cached final ToIntsNode receiverToIntsNode,
                        @Cached final ToIntsNode aToIntsNode,
                        @Cached final ToIntsNode mToIntsNode,
                        @Cached final ToExactLongNode toExactLongNode) {
            return doLargeInteger(image, receiverToIntsNode.execute(node, receiver), aToIntsNode.execute(node, a), mToIntsNode.execute(node, m), toExactLongNode.execute(node, mInv));
        }

        private static boolean fitsInOneWord(final long value) {
            return value <= NativeObject.INTEGER_MAX;
        }

        private static Object doLargeInteger(final SqueakImageContext image, final int[] firstInts, final int[] secondInts, final int[] thirdInts, final long mInv) {
            final int firstLen = firstInts.length;
            final int secondLen = secondInts.length;
            final int thirdLen = thirdInts.length;
            if (thirdLen == 0 || firstLen > thirdLen || secondLen > thirdLen) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            if (firstLen == 0 || secondLen == 0) {
                return 0L;
            }
            final int limit1 = firstLen - 1;
            final int limit2 = secondLen - 1;
            final int limit3 = thirdLen - 1;
            final int[] result = new int[thirdLen];

            long accum;
            long accum2;
            int lastDigit = 0;
            for (int i = 0; i <= limit1; i++) {
                long accum3 = firstInts[i] & LONG_MASK;
                accum3 = accum3 * (secondInts[0] & LONG_MASK) + (result[0] & LONG_MASK);
                final long u = accum3 * mInv & LONG_MASK;
                accum2 = u * (thirdInts[0] & LONG_MASK);
                accum = (accum2 & LONG_MASK) + (accum3 & LONG_MASK);
                accum = (accum >>> 32) + (accum2 >>> 32) + (accum3 >>> 32);
                for (int k = 1; k <= limit2; k++) {
                    accum3 = firstInts[i] & LONG_MASK;
                    accum3 = accum3 * (secondInts[k] & LONG_MASK) + (result[k] & LONG_MASK);
                    accum2 = u * (thirdInts[k] & LONG_MASK);
                    accum = accum + (accum2 & LONG_MASK) + (accum3 & LONG_MASK);
                    result[k - 1] = (int) (accum & LONG_MASK);
                    accum = (accum >>> 32) + (accum2 >>> 32) + (accum3 >>> 32);
                }
                for (int k = secondLen; k <= limit3; k++) {
                    accum2 = u * (thirdInts[k] & LONG_MASK);
                    accum = accum + (result[k] & LONG_MASK) + (accum2 & LONG_MASK);
                    result[k - 1] = (int) (accum & LONG_MASK);
                    accum = (accum >>> 32) + (accum2 >>> 32);
                }
                accum += lastDigit;
                result[limit3] = (int) (accum & LONG_MASK);
                lastDigit = (int) (accum >> 32);
            }
            for (int i = firstLen; i <= limit3; i++) {
                accum = result[0] & LONG_MASK;
                final long u = accum * mInv & LONG_MASK;
                accum += u * (thirdInts[0] & LONG_MASK);
                accum = accum >>> 32;
                for (int k = 1; k <= limit3; k++) {
                    accum2 = u * (thirdInts[k] & LONG_MASK);
                    accum = accum + (result[k] & LONG_MASK) + (accum2 & LONG_MASK);
                    result[k - 1] = (int) (accum & LONG_MASK);
                    accum = (accum >>> 32) + (accum2 >>> 32);
                }
                accum += lastDigit;
                result[limit3] = (int) (accum & LONG_MASK);
                lastDigit = (int) (accum >> 32);
            }
            if (!(lastDigit == 0 && cDigitComparewithlen(thirdInts, result, thirdLen) == 1)) {
                accum = 0;
                for (int i = 0; i <= limit3; i++) {
                    accum = accum + (result[i] & LONG_MASK) - (thirdInts[i] & LONG_MASK);
                    result[i] = (int) (accum & LONG_MASK);
                    /* Propagate a borrow as -1 to the next unsigned word. */
                    accum >>= 32;
                }
            }
            return normalize(image, UnsafeUtils.toBytes(result), false);
        }

        private static int cDigitComparewithlen(final int[] first, final int[] second, final int len) {
            int firstDigit;
            int secondDigit;
            int index = len - 1;
            while (index >= 0) {
                if ((secondDigit = second[index]) != (firstDigit = first[index])) {
                    return Integer.compareUnsigned(firstDigit, secondDigit);
                }
                --index;
            }
            return 0;
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class ToIntsNode extends AbstractNode {
            protected abstract int[] execute(Node inliningTarget, Object value);

            @Specialization(guards = "image.isLargeInteger(value)")
            protected static final int[] doLargeInteger(final NativeObject value,
                            @SuppressWarnings("unused") @Bind final SqueakImageContext image) {
                return UnsafeUtils.toIntsExact(value.getByteStorage());
            }

            @Specialization
            protected static final int[] doLong(final long value) {
                if (fitsInOneWord(value)) {
                    return new int[]{(int) value};
                } else {
                    return new int[]{(int) value, (int) (value >> 32)};
                }
            }

            @Fallback
            protected static final int[] doFallback(@SuppressWarnings("unused") final Object value) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class ToExactLongNode extends AbstractNode {
            protected abstract long execute(Node inliningTarget, Object value);

            @Specialization
            protected static final long doLong(final long value) {
                return value;
            }

            @Specialization(guards = "image.isLargeInteger(value)")
            protected static final long doLargeInteger(final NativeObject value,
                            @SuppressWarnings("unused") @Bind final SqueakImageContext image) {
                if (fitsIntoLong(value)) {
                    return longValue(value);
                } else {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
            }

            @Fallback
            protected static final long doFallback(@SuppressWarnings("unused") final Object value) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primNormalizePositive")
    protected abstract static class PrimNormalizePositiveNode extends AbstractArithmeticPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = {"image.isLargePositiveInteger(receiver)"})
        protected static final Object doNativeObject(final NativeObject receiver,
                        @Bind final SqueakImageContext image) {
            return normalize(image, receiver.getByteStorage(), false);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primNormalizeNegative")
    protected abstract static class PrimNormalizeNegativeNode extends AbstractArithmeticPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = {"image.isLargeNegativeInteger(receiver)"})
        protected static final Object doNativeObject(final NativeObject receiver,
                        @Bind final SqueakImageContext image) {
            return normalize(image, receiver.getByteStorage(), true);
        }
    }

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return LargeIntegersFactory.getFactories();
    }

    /*
     * Arithmetic Operations
     */

    public static Object add(final SqueakImageContext image, final long lhs, final long rhs) {
        /* Inlined version of Math.addExact(x, y) with large integer fallback. */
        final long result = lhs + rhs;
        // HD 2-12 Overflow iff both arguments have the opposite sign of the result
        if (((lhs ^ result) & (rhs ^ result)) < 0) {
            return addLarge(image, lhs, rhs);
        }
        return result;
    }

    @TruffleBoundary
    public static Object addLarge(final SqueakImageContext image, final long lhs, final long rhs) {
        return add(image, BigInteger.valueOf(lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object add(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return add(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object add(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return add(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    private static Object add(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.add(rhs));
    }

    public static Object subtract(final SqueakImageContext image, final long lhs, final long rhs) {
        /* Inlined version of Math.subtractExact(x, y) with large integer fallback. */
        final long result = lhs - rhs;
        // HD 2-12 Overflow iff the arguments have different signs and
        // the sign of the result is different than the sign of x
        if (((lhs ^ rhs) & (lhs ^ result)) < 0) {
            return subtractLarge(image, lhs, rhs);
        }
        return result;
    }

    @TruffleBoundary
    public static Object subtractLarge(final SqueakImageContext image, final long lhs, final long rhs) {
        return subtract(image, BigInteger.valueOf(lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object subtract(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return subtract(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object subtract(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return subtract(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object subtract(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        return subtract(image, BigInteger.valueOf(lhs), toBigInteger(image, rhs));
    }

    private static Object subtract(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.subtract(rhs));
    }

    public static Object multiply(final SqueakImageContext image, final long lhs, final long rhs) {
        /* Inlined version of Math.multiplyExact(x, y) with large integer fallback. */
        final long result = lhs * rhs;
        final long ax = Math.abs(lhs);
        final long ay = Math.abs(rhs);
        if ((ax | ay) >>> 31 != 0) {
            // Some bits greater than 2^31 that might cause overflow
            // Check the result using the divide operator
            // and check for the special case of Long.MIN_VALUE * -1
            if (rhs != 0 && result / rhs != lhs || lhs == Long.MIN_VALUE && rhs == -1) {
                return multiplyLarge(image, lhs, rhs);
            }
        }
        return result;
    }

    @TruffleBoundary
    public static Object multiplyLarge(final SqueakImageContext image, final long lhs, final long rhs) {
        return multiply(image, BigInteger.valueOf(lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object multiply(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return multiply(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object multiply(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return multiply(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    private static Object multiply(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.multiply(rhs));
    }

    @TruffleBoundary
    public static Object[] divideAndRemainder(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return divideAndRemainder(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object[] divideAndRemainder(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return divideAndRemainder(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    private static Object[] divideAndRemainder(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        final BigInteger[] divideAndRemainder = lhs.divideAndRemainder(rhs);
        return new Object[]{normalize(image, divideAndRemainder[0]), normalize(image, divideAndRemainder[1])};
    }

    @TruffleBoundary
    public static Object divide(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return divide(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object divide(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return divide(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    private static Object divide(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.divide(rhs));
    }

    public static Object divide(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        if (lhs == Long.MIN_VALUE || fitsIntoLong(rhs)) {
            /* The magnitude of rhs may not be larger than the one of lhs (e.g. if rhs is not normalized). */
            return divideSlow(image, lhs, rhs);
        } else {
            return 0L;
        }
    }

    @TruffleBoundary
    private static Object divideSlow(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        return divide(image, BigInteger.valueOf(lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object floorDivide(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return normalize(image, floorDivide(toBigInteger(image, lhs), toBigInteger(image, rhs)));
    }

    @TruffleBoundary
    public static Object floorDivide(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return normalize(image, floorDivide(toBigInteger(image, lhs), BigInteger.valueOf(rhs)));
    }

    private static BigInteger floorDivide(final BigInteger x, final BigInteger y) {
        final BigInteger[] r = x.divideAndRemainder(y);
        /* if the signs are different and modulo not zero, round down */
        if (x.signum() != y.signum() && r[1].signum() != 0) {
            return r[0].subtract(BigInteger.ONE);
        } else {
            return r[0];
        }
    }

    public static Object floorDivide(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        if (lhs == Long.MIN_VALUE || fitsIntoLong(rhs)) {
            /* The magnitude of rhs may not be larger than the one of lhs (e.g. if rhs is not normalized). */
            return floorDivideSlow(image, lhs, rhs);
        } else if (lhs != 0 && lhs < 0 ^ image.isLargeNegativeInteger(rhs)) {
            return -1L;
        } else {
            return 0L;
        }
    }

    @TruffleBoundary
    private static Object floorDivideSlow(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        return normalize(image, floorDivide(BigInteger.valueOf(lhs), toBigInteger(image, rhs)));
    }

    @TruffleBoundary
    public static Object floorMod(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return floorMod(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object floorMod(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        return floorMod(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    @TruffleBoundary
    public static Object floorMod(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        return floorMod(image, BigInteger.valueOf(lhs), toBigInteger(image, rhs));
    }

    private static Object floorMod(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        final BigInteger remainder = lhs.remainder(rhs);
        /* A nonzero floor remainder must have the divisor's sign. */
        return normalize(image, remainder.signum() != 0 && remainder.signum() != rhs.signum() ? remainder.add(rhs) : remainder);
    }

    @TruffleBoundary
    public static long remainder(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        /* remainder must fit into long */
        return toBigInteger(image, lhs).remainder(BigInteger.valueOf(rhs)).longValue();
    }

    @TruffleBoundary
    public static Object remainder(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return normalize(image, toBigInteger(image, lhs).remainder(toBigInteger(image, rhs)));
    }

    /*
     * Comparison
     */

    @TruffleBoundary
    public static int compareTo(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        final byte[] lhsBytes = lhs.getByteStorage();
        final byte[] rhsBytes = rhs.getByteStorage();
        final int lhsLength = magnitudeLength(lhsBytes);
        final int rhsLength = magnitudeLength(rhsBytes);
        final boolean lhsNegative = image.isLargeNegativeInteger(lhs);
        final int result;
        if (lhsNegative != image.isLargeNegativeInteger(rhs)) {
            result = lhsLength == 0 && rhsLength == 0 ? 0 : lhsNegative ? -1 : 1;
        } else {
            final int magnitudeResult = compareMagnitudes(lhsBytes, lhsLength, rhsBytes, rhsLength);
            result = lhsNegative ? -magnitudeResult : magnitudeResult;
        }
        assert result == toBigInteger(image, lhs).compareTo(toBigInteger(image, rhs));
        return result;
    }

    /** The number of bytes without the leading zero bytes of a large integer that is not normalized. */
    private static int magnitudeLength(final byte[] bytes) {
        int length = bytes.length;
        while (length > 0 && bytes[length - 1] == 0) {
            length--;
        }
        return length;
    }

    private static int compareMagnitudes(final byte[] lhs, final int lhsLength, final byte[] rhs, final int rhsLength) {
        if (lhsLength != rhsLength) {
            return lhsLength < rhsLength ? -1 : 1;
        }
        for (int i = lhsLength - 1; i >= 0; i--) {
            final int difference = (lhs[i] & 0xFF) - (rhs[i] & 0xFF);
            if (difference != 0) {
                return difference < 0 ? -1 : 1;
            }
        }
        return 0;
    }

    /** The lowest 64 bits of the magnitude. */
    private static long lowMagnitudeBits(final byte[] bytes) {
        long result = 0;
        for (int i = Math.min(bytes.length, Long.BYTES) - 1; i >= 0; i--) {
            result = result << Byte.SIZE | bytes[i] & 0xFF;
        }
        return result;
    }

    /**
     * Combines the lowest 64 bits of a large positive integer with a non-negative long on a copy of
     * its bytes ({@code isXor}: xor, otherwise or). No two's complement is involved for these
     * signs, so there is no need for a BigInteger.
     */
    private static Object xorOrOrWithNonNegative(final SqueakImageContext image, final long lhs, final NativeObject rhs, final boolean isXor) {
        assert lhs >= 0 && image.isLargePositiveInteger(rhs);
        final byte[] rhsBytes = rhs.getByteStorage();
        final byte[] bytes = Arrays.copyOf(rhsBytes, Math.max(rhsBytes.length, Long.BYTES));
        final long low = lowMagnitudeBits(rhsBytes);
        VarHandleUtils.putLong(bytes, 0, isXor ? low ^ lhs : low | lhs);
        return normalize(image, bytes, false);
    }

    public static int compareTo(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        if (fitsIntoLong(lhs)) { // not normalized
            final long magnitude = longValue(lhs);
            return Long.compare(image.isLargeNegativeInteger(lhs) ? -magnitude : magnitude, rhs);
        } else if (image.isLargeNegativeInteger(lhs)) {
            /* Only a large negative integer that is not normalized can be equal to Long.MIN_VALUE. */
            return rhs == Long.MIN_VALUE && lessThanOneShiftedBy64(lhs) && longValue(lhs) == Long.MIN_VALUE ? 0 : -1;
        } else {
            return 1;
        }
    }

    public static boolean lessThanOneShiftedBy64(final NativeObject value) {
        return highBitOfLargeInt(value) <= Long.SIZE;
    }

    public static boolean inRange(final NativeObject value, final long minValue, final long maxValue) {
        if (fitsIntoLong(value)) {
            final long longValueExact = longValue(value);
            return minValue <= longValueExact && longValueExact <= maxValue;
        } else {
            return false;
        }
    }

    /*
     * Bit operations
     */

    @TruffleBoundary
    public static Object and(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return and(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object and(final SqueakImageContext image, final NativeObject lhs, final long rhs) {
        if (rhs >= 0 && image.isLargePositiveInteger(lhs)) {
            final long result = lowMagnitudeBits(lhs.getByteStorage()) & rhs;
            assert and(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs)).equals(result);
            return result;
        }
        return and(image, toBigInteger(image, lhs), BigInteger.valueOf(rhs));
    }

    private static Object and(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.and(rhs));
    }

    @TruffleBoundary
    public static Object or(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        if (lhs >= 0 && image.isLargePositiveInteger(rhs)) {
            final Object result = xorOrOrWithNonNegative(image, lhs, rhs, false);
            assert sameInteger(image, result, toBigInteger(image, rhs).or(BigInteger.valueOf(lhs)));
            return result;
        }
        return or(image, BigInteger.valueOf(lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object or(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return or(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    private static Object or(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.or(rhs));
    }

    @TruffleBoundary
    public static Object xor(final SqueakImageContext image, final long lhs, final NativeObject rhs) {
        if (lhs >= 0 && image.isLargePositiveInteger(rhs)) {
            final Object result = xorOrOrWithNonNegative(image, lhs, rhs, true);
            assert sameInteger(image, result, toBigInteger(image, rhs).xor(BigInteger.valueOf(lhs)));
            return result;
        }
        return xor(image, BigInteger.valueOf(lhs), toBigInteger(image, rhs));
    }

    @TruffleBoundary
    public static Object xor(final SqueakImageContext image, final NativeObject lhs, final NativeObject rhs) {
        return xor(image, toBigInteger(image, lhs), toBigInteger(image, rhs));
    }

    private static Object xor(final SqueakImageContext image, final BigInteger lhs, final BigInteger rhs) {
        return normalize(image, lhs.xor(rhs));
    }

    /**
     * Shifts the magnitude by {@code shiftCount} bits (to the right if negative) and keeps the sign.
     * Works on the bytes directly, a BigInteger would be created only to be converted back.
     */
    @TruffleBoundary
    public static Object shiftLeft(final SqueakImageContext image, final NativeObject value, final int shiftCount) {
        final byte[] bytes = value.getByteStorage();
        final int length = magnitudeLength(bytes);
        final boolean isNegative = image.isLargeNegativeInteger(value);
        final Object result;
        if (length == 0 || shiftCount == 0) {
            result = normalize(image, bytes.clone(), isNegative);
        } else if (shiftCount > 0) {
            final int byteShift = shiftCount >>> 3;
            final int bitShift = shiftCount & 7;
            final long newLength = (long) length + byteShift + (bitShift != 0 ? 1 : 0);
            if (newLength > MAX_SHIFT_RESULT_BYTES) {
                return shiftLeftSlow(image, value, shiftCount); // fails if not representable
            }
            final byte[] shifted = new byte[(int) newLength];
            if (bitShift == 0) {
                System.arraycopy(bytes, 0, shifted, byteShift, length);
            } else {
                int carry = 0;
                for (int i = 0; i < length; i++) {
                    final int bits = (bytes[i] & 0xFF) << bitShift | carry;
                    shifted[i + byteShift] = (byte) bits;
                    carry = bits >>> Byte.SIZE;
                }
                shifted[length + byteShift] = (byte) carry;
            }
            result = normalize(image, shifted, isNegative);
        } else {
            final long rightShift = -(long) shiftCount;
            final long byteShift = rightShift >>> 3;
            final int bitShift = (int) (rightShift & 7);
            if (byteShift >= length) {
                result = 0L;
            } else {
                final int offset = (int) byteShift;
                final byte[] shifted = new byte[length - offset];
                for (int i = 0; i < shifted.length; i++) {
                    final int low = (bytes[i + offset] & 0xFF) >>> bitShift;
                    final int high = i + offset + 1 < length ? (bytes[i + offset + 1] & 0xFF) << Byte.SIZE - bitShift : 0;
                    shifted[i] = (byte) (low | high);
                }
                result = normalize(image, shifted, isNegative);
            }
        }
        assert sameInteger(image, result, shiftLeftSlow(image, value, shiftCount));
        return result;
    }

    private static boolean sameInteger(final SqueakImageContext image, final Object actual, final Object expected) {
        final BigInteger actualInteger = actual instanceof final Long l ? BigInteger.valueOf(l) : toBigInteger(image, (NativeObject) actual);
        final BigInteger expectedInteger = expected instanceof final BigInteger b ? b : expected instanceof final Long l ? BigInteger.valueOf(l) : toBigInteger(image, (NativeObject) expected);
        return actualInteger.equals(expectedInteger) && (actual instanceof Long) == actualInteger.bitLength() < Long.SIZE;
    }

    private static Object shiftLeftSlow(final SqueakImageContext image, final NativeObject value, final int shiftCount) {
        final BigInteger integer = toBigInteger(image, value);
        final BigInteger result;
        try {
            if (integer.signum() < 0 && shiftCount < 0) {
                result = integer.abs().shiftLeft(shiftCount).negate();
            } else {
                result = integer.shiftLeft(shiftCount);
            }
        } catch (final ArithmeticException e) {
            throw PrimitiveFailed.GENERIC_ERROR; // result is not representable
        }
        return normalize(image, result);
    }

    @TruffleBoundary
    public static Object shiftLeftPositive(final SqueakImageContext image, final long lhs, final int rhs) {
        assert rhs >= 0 : "This method must be used with a positive 'b' argument";
        try {
            return normalize(image, BigInteger.valueOf(lhs).shiftLeft(rhs));
        } catch (final ArithmeticException e) {
            throw PrimitiveFailed.GENERIC_ERROR; // result is not representable
        }
    }

    /*
     * Checks
     */

    public static boolean sameSign(final NativeObject lhs, final NativeObject rhs) {
        return lhs.getSqueakClass() == rhs.getSqueakClass();
    }

    public static boolean sameSign(final long lhs, final long rhs) {
        return (lhs ^ rhs) >= 0;
    }

    private static long rhsNegatedOnDifferentSign(final long lhs, final long rhs, final InlinedConditionProfile sameSignProfile, final Node node) {
        return sameSignProfile.profile(node, sameSign(lhs, rhs)) ? rhs : -rhs;
    }

    public static boolean fitsIntoInt(final NativeObject value) {
        return magnitudeFitsInto(value.getByteStorage(), Integer.BYTES);
    }

    public static boolean fitsIntoLong(final NativeObject value) {
        return magnitudeFitsInto(value.getByteStorage(), Long.BYTES);
    }

    /** Optimized version of 'highBitOfLargeInt(value) < numBytes * Byte.SIZE'. */
    private static boolean magnitudeFitsInto(final byte[] bytes, final int numBytes) {
        final int bytesLength = bytes.length;
        if (bytesLength < numBytes) {
            return true;
        } else if (bytes[bytesLength - 1] != 0) { // normalized
            return bytesLength == numBytes && bytes[numBytes - 1] > 0;
        } else {
            return magnitudeWithLeadingZerosFitsInto(bytes, numBytes);
        }
    }

    /** Large integers created by the image are not necessarily normalized. */
    private static boolean magnitudeWithLeadingZerosFitsInto(final byte[] bytes, final int numBytes) {
        for (int i = bytes.length - 1; i >= numBytes; i--) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[numBytes - 1] >= 0;
    }

    public static boolean isZero(final NativeObject value) {
        final byte[] bytes = value.getByteStorage();
        final int bytesLength = bytes.length;
        /* The most significant byte of a normalized large integer is not zero. */
        return bytesLength == 0 || bytes[bytesLength - 1] == 0 && ArrayUtils.isAllZero(bytes);
    }

    public static boolean isZeroOrPositive(final SqueakImageContext image, final NativeObject value) {
        return isZero(value) || image.isLargePositiveInteger(value);
    }

    /* Utilities */

    public static NativeObject createLongMinOverflowResult(final SqueakImageContext image) {
        return NativeObject.newNativeBytes(image.largePositiveIntegerClass, LONG_MIN_OVERFLOW_RESULT_BYTES.clone());
    }

    private static int highBitOfLargeInt(final NativeObject value) {
        final byte[] storage = value.getByteStorage();
        return cDigitHighBitLen(storage, Math.ceilDiv(storage.length, Integer.BYTES));
    }

    private static int cDigitHighBitLen(final byte[] bytes, final int len) {
        int realLength = len;
        long lastDigit;
        do {
            if (realLength == 0) {
                return 0;
            }
        } while ((lastDigit = cDigitOfAt(bytes, --realLength)) == 0);
        return cHighBit32(lastDigit) + (32 * realLength);
    }

    private static int cHighBit32(final long value) {
        return Long.SIZE - Long.numberOfLeadingZeros(value);
    }

    /*
     * BigInteger conversion
     */

    public static Object normalize(final SqueakImageContext image, final BigInteger value) {
        if (value.bitLength() < Long.SIZE) {
            return value.longValue();
        } else {
            return toNativeObject(image, value);
        }
    }

    public static Object normalize(final SqueakImageChunk chunk, final boolean isNegative) {
        final Object object = normalize(chunk.getImage(), chunk.getBytes(), isNegative);
        if (object instanceof final NativeObject o) {
            o.initializeFrom(chunk);
        } else {
            chunk.setObject(object);
        }
        return object;
    }

    private static Object normalize(final SqueakImageContext image, final byte[] bytes, final boolean isNegative) {
        final int byteSize = bytes.length;
        // Compute number of 32-bit digits (rounding up)
        int digitLen = (byteSize + 3) / 4;
        // Strip leading zero words
        while (digitLen != 0 && cDigitOfAt(bytes, digitLen - 1) == 0) {
            digitLen--;
        }
        if (digitLen == 0) {
            return 0L;
        }
        long val = cDigitOfAt(bytes, digitLen - 1);
        if (digitLen <= 2) {
            long val2 = val;
            if (digitLen > 1) {
                val2 = (val2 << 32) + cDigitOfAt(bytes, 0);
            }
            if (val2 >= 0) {
                return isNegative ? -val2 : val2;
            } else if (val2 == Long.MIN_VALUE && isNegative) {
                return Long.MIN_VALUE;
            }
        }

        // Return shortened copy if possible
        int byteLen = digitLen * 4;
        if (val <= 0xFFFF) {
            byteLen -= 2;
        } else {
            val >>= 16;
        }
        if (val <= 0xFF) {
            byteLen--;
        }

        final ClassObject squeakClass = isNegative ? image.largeNegativeIntegerClass : image.largePositiveIntegerClass;
        final byte[] result = byteLen < byteSize ? largeIntGrowTo(bytes, byteLen) : bytes;
        return NativeObject.newNativeBytes(squeakClass, result);
    }

    /**
     * Reads a 32-bit word from the byte array in **little-endian** order. Word index 0 is the least
     * significant 4 bytes.
     */
    private static long cDigitOfAt(final byte[] bytes, final int wordIndex) {
        final int byteIndex = wordIndex * Integer.BYTES;
        final int remainingBytes = bytes.length - byteIndex;
        if (remainingBytes <= 0) {
            return 0L;
        } else if (remainingBytes >= Integer.BYTES) {
            return VarHandleUtils.getInt(bytes, wordIndex) & 0xFFFFFFFFL;
        } else if (remainingBytes == 1) {
            return bytes[byteIndex] & 0xFFL;
        } else if (remainingBytes == 2) {
            return bytes[byteIndex] & 0xFFL | (bytes[byteIndex + 1] & 0xFFL) << 8;
        } else {
            return bytes[byteIndex] & 0xFFL | (bytes[byteIndex + 1] & 0xFFL) << 8 | (bytes[byteIndex + 2] & 0xFFL) << 16;
        }
    }

    private static byte[] largeIntGrowTo(final byte[] bytes, final int byteLen) {
        final byte[] newBytes = new byte[byteLen];
        System.arraycopy(bytes, 0, newBytes, 0, Math.min(bytes.length, byteLen));
        return newBytes;
    }

    public static int intValue(final SqueakImageContext image, final NativeObject value) {
        final int signum = image.largePositiveIntegerClass == value.getSqueakClass() ? 1 : -1;
        return signum * (int) cDigitOfAt(value.getByteStorage(), 0);
    }

    public static int intValueExact(final SqueakImageContext image, final NativeObject value) {
        if (fitsIntoInt(value)) {
            return intValue(image, value);
        } else {
            throw LARGE_INTEGER_OUT_OF_INT_RANGE;
        }
    }

    public static long longValue(final NativeObject value) {
        final byte[] bytes = value.getByteStorage();
        final int digitLen = (bytes.length + 3) / 4;
        final long firstInt = cDigitOfAt(bytes, 0);
        if (digitLen > 1) {
            return firstInt + (cDigitOfAt(bytes, 1) << 32);
        } else {
            return firstInt;
        }
    }

    public static long longValueExact(final NativeObject value) {
        if (fitsIntoLong(value)) {
            return longValue(value);
        } else {
            throw LARGE_INTEGER_OUT_OF_LONG_RANGE;
        }
    }

    public static long toSignedLong(final SqueakImageContext image, final NativeObject value) {
        assert image.isLargePositiveInteger(value) && highBitOfLargeInt(value) <= Long.SIZE;
        return longValue(value);
    }

    @TruffleBoundary
    public static NativeObject toUnsigned(final SqueakImageContext image, final long value) {
        assert value < 0;
        return toNativeObject(image, BigInteger.valueOf(value).add(ONE_SHIFTED_BY_64));
    }

    @TruffleBoundary
    public static BigInteger toBigInteger(final SqueakImageContext image, final NativeObject value) {
        final byte[] bytes = value.getByteStorage();
        final int byteLen = bytes.length;
        final int remainingBytes = byteLen % Integer.BYTES;
        final int digitLen = (byteLen + 3) / Integer.BYTES;
        final int[] magnitude = new int[digitLen];
        final int offset = digitLen - 1;
        final int limit = offset - (remainingBytes == 0 ? 0 : 1);
        for (int i = 0; i <= limit; i++) {
            magnitude[offset - i] = VarHandleUtils.getInt(bytes, i);
        }
        if (remainingBytes == 1) {
            magnitude[0] = bytes[byteLen - 1] & 0xFF;
        } else if (remainingBytes == 2) {
            magnitude[0] = bytes[byteLen - 2] & 0xFF | (bytes[byteLen - 1] & 0xFF) << 8;
        } else if (remainingBytes == 3) {
            magnitude[0] = bytes[byteLen - 3] & 0xFF | (bytes[byteLen - 2] & 0xFF) << 8 | (bytes[byteLen - 1] & 0xFF) << 16;
        }
        return toBigInteger(magnitude, image.isLargeNegativeInteger(value) ? -1 : 1);
    }

    private static BigInteger toBigInteger(final int[] magnitudeWithLeadingZeros, final int signum) {
        int[] magnitude = magnitudeWithLeadingZeros;
        if (magnitude.length > 0 && magnitude[0] == 0) {
            /* Not normalized, but BigInteger does not expect any leading zeros. */
            int numLeadingZeros = 1;
            while (numLeadingZeros < magnitude.length && magnitude[numLeadingZeros] == 0) {
                numLeadingZeros++;
            }
            magnitude = Arrays.copyOfRange(magnitude, numLeadingZeros, magnitude.length);
        }
        try {
            return (BigInteger) BIG_INTEGER_INT_ARRAY_INT_CTOR.newInstance(magnitude, signum);
        } catch (InstantiationException e) {
            throw new RuntimeException(e);
        } catch (final IllegalAccessException | InvocationTargetException e) {
            throw SqueakException.create("Error constructing BigInteger", e);
        }
    }

    public static NativeObject toNativeObject(final SqueakImageContext image, final BigInteger result) {
        return NativeObject.newNativeBytes(result.signum() >= 0 ? image.largePositiveIntegerClass : image.largeNegativeIntegerClass, toByteArray(result));
    }

    @TruffleBoundary
    private static byte[] toByteArray(final BigInteger value) {
        final int byteLen = (value.abs().bitLength() + 7) / 8;
        final byte[] byteArray = new byte[byteLen];

        final int[] mag = getMagnitude(value);
        final int magLen = mag.length;

        for (int i = 0, bytesCopied = 4, nextInt = 0, intIndex = 0; i <= byteLen - 1; i++) {
            if (bytesCopied == 4) {
                nextInt = mag[magLen - intIndex++ - 1];
                bytesCopied = 1;
            } else {
                nextInt >>>= 8;
                bytesCopied++;
            }
            byteArray[i] = (byte) nextInt;
        }
        return byteArray;
    }

    private static int[] getMagnitude(final BigInteger value) {
        try {
            return (int[]) BIG_INTEGER_MAG_FIELD.get(value);
        } catch (final IllegalAccessException e) {
            throw SqueakException.create("Error accessing magnitude", e);
        }
    }
}
