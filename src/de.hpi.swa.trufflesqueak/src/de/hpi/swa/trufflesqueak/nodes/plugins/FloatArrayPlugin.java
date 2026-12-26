/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.util.Arrays;
import java.util.List;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes;
import de.hpi.swa.trufflesqueak.nodes.accessing.FloatObjectNodes.FloatObjectNormalizeNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

public class FloatArrayPlugin extends AbstractPrimitiveFactoryHolder {

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return FloatArrayPluginFactory.getFactories();
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveAddFloatArray")
    public abstract static class PrimAddFloatArrayNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "floatArray.isIntType()",
                        "receiver.getIntLength() == floatArray.getIntLength()"})
        protected static final NativeObject doAdd(final NativeObject receiver, final NativeObject floatArray,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints1 = receiver.getIntStorage();
            final int[] ints2 = floatArray.getIntStorage();
            for (int i = 0; i < ints1.length; i++) {
                ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) + Float.intBitsToFloat(ints2[i]));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveAddScalar")
    public abstract static class PrimAddScalarNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final NativeObject doAdd(final NativeObject receiver, final double scalarValue,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            for (int i = 0; i < ints.length; i++) {
                ints[i] = Float.floatToRawIntBits((float) (Float.intBitsToFloat(ints[i]) + scalarValue));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveAt")
    public abstract static class PrimFloatArrayAtNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final Object doAt(final NativeObject receiver, final long index,
                        @Bind final Node node,
                        @Cached final FloatObjectNormalizeNode normalizeNode) {
            return normalizeNode.execute(node, Float.intBitsToFloat(receiver.getInt(index - 1)));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveAtPut")
    public abstract static class PrimFloatArrayAtPutNode extends AbstractPrimitiveNode implements Primitive2 {

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final double doDouble(final NativeObject receiver, final long index, final double value) {
            receiver.setInt(index - 1, Float.floatToRawIntBits((float) value));
            return value;
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final FloatObject doFloat(final NativeObject receiver, final long index, final FloatObject value) {
            return FloatObject.valueOf(doDouble(receiver, index, value.getValue()));
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final double doFloat(final NativeObject receiver, final long index, final long value) {
            return doDouble(receiver, index, value);
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())", "isFraction(value, node)"})
        protected static final double doFraction(final NativeObject receiver, final long index, final PointersObject value,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectNodes.AbstractPointersObjectReadNode readNode) {
            return doDouble(receiver, index, SqueakImageContext.fromFractionOrPrimFail(value, readNode, node));
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "isFallback(node, receiver, index, value)")
        protected static final Object doFail(final NativeObject receiver, final long index, final Object value,
                        @Bind final Node node) {
            throw PrimitiveFailed.GENERIC_ERROR;
        }

        protected static final boolean isFallback(final Node node, final NativeObject receiver, final long index, final Object value) {
            return !(receiver.isIntType() && SqueakGuards.inBounds1(index, receiver.getIntLength()) && (value instanceof Double || value instanceof FloatObject || value instanceof Long ||
                            (value instanceof PointersObject pointersObject && SqueakGuards.isFraction(pointersObject, node))));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDivFloatArray")
    public abstract static class PrimDivFloatArrayNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "floatArray.isIntType()",
                        "receiver.getIntLength() == floatArray.getIntLength()"})
        protected static final NativeObject doDiv(final NativeObject receiver, final NativeObject floatArray,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints1 = receiver.getIntStorage();
            final int[] ints2 = floatArray.getIntStorage();
            /* "Check if any of the argument's values is zero". */
            for (final int value : ints2) {
                if (Float.intBitsToFloat(value) == 0) {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
            }
            for (int i = 0; i < ints1.length; i++) {
                ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) / Float.intBitsToFloat(ints2[i]));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDivScalar")
    public abstract static class PrimDivScalarNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final NativeObject doDiv(final NativeObject receiver, final double scalarValue,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            /* Like the OpenSmalltalk VM, multiply by the reciprocal. */
            final double inverse = 1.0 / scalarValue;
            for (int i = 0; i < ints.length; i++) {
                ints[i] = Float.floatToRawIntBits((float) (Float.intBitsToFloat(ints[i]) * inverse));
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDotProduct")
    public abstract static class PrimDotProductNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "aFloatVector.isIntType()", "receiver.getIntLength() == aFloatVector.getIntLength()"})
        protected static final double doDot64bit(final NativeObject receiver, final NativeObject aFloatVector,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints1 = receiver.getIntStorage();
            final int[] ints2 = aFloatVector.getIntStorage();
            double result = 0;
            for (int i = 0; i < ints1.length; i++) {
                result += (double) Float.intBitsToFloat(ints1[i]) * Float.intBitsToFloat(ints2[i]);
            }
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveEqual")
    public abstract static class PrimFloatArrayEqualNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "other.isIntType()"})
        protected static final boolean doEqual(final NativeObject receiver, final NativeObject other) {
            return BooleanObject.wrap(Arrays.equals(receiver.getIntStorage(), other.getIntStorage()));
        }

        /*
         * Specialization for quick nil checks.
         */
        @SuppressWarnings("unused")
        @Specialization
        protected static final boolean doNilCase(final NativeObject receiver, final NilObject other) {
            return BooleanObject.FALSE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFromFloat64Array")
    public abstract static class PrimFromFloat64ArrayNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "other.isLongType()", "receiver.getIntLength() == other.getLongLength()"})
        protected static final NativeObject doFromFloat64Array(final NativeObject receiver, final NativeObject other,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            final long[] longs = other.getLongStorage();
            for (int i = 0; i < ints.length; i++) {
                ints[i] = Float.floatToRawIntBits((float) Double.longBitsToDouble(longs[i]));
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveHashArray")
    public abstract static class PrimHashArrayNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        @Specialization(guards = "receiver.isIntType()")
        protected static final long doHash(final NativeObject receiver,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] words = receiver.getIntStorage();
            long hash = 0;
            for (final int word : words) {
                hash += word;
            }
            return hash & 0x1fffffff;
        }
    }

    // primitiveLength: no Implementation because it is not used in Squeak.

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveMulFloatArray")
    public abstract static class PrimMulFloatArrayNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "floatArray.isIntType()",
                        "receiver.getIntLength() == floatArray.getIntLength()"})
        protected static final NativeObject doMul(final NativeObject receiver, final NativeObject floatArray,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints1 = receiver.getIntStorage();
            final int[] ints2 = floatArray.getIntStorage();

            for (int i = 0; i < ints1.length; i++) {
                ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) * Float.intBitsToFloat(ints2[i]));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveMulScalar")
    public abstract static class PrimMulScalarNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final NativeObject doMul(final NativeObject receiver, final double scalarValue,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            for (int i = 0; i < ints.length; i++) {
                ints[i] = Float.floatToRawIntBits((float) (Float.intBitsToFloat(ints[i]) * scalarValue));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveNormalize")
    public abstract static class PrimFloatArrayNormalizeNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final NativeObject doNormalize(final NativeObject receiver,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            final int length = ints.length;
            double len = 0.0D;
            for (int anInt : ints) {
                final double value = Float.intBitsToFloat(anInt);
                len += value * value;
            }
            if (len <= 0.0D) {
                throw PrimitiveFailed.BAD_RECEIVER;
            }
            final double sqrtLen = Math.sqrt(len);
            for (int i = 0; i < length; i++) {
                ints[i] = Float.floatToRawIntBits((float) (Float.intBitsToFloat(ints[i]) / sqrtLen));
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSubFloatArray")
    public abstract static class PrimSubFloatArrayNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "floatArray.isIntType()",
                        "receiver.getIntLength() == floatArray.getIntLength()"})
        protected static final NativeObject doSub(final NativeObject receiver, final NativeObject floatArray,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints1 = receiver.getIntStorage();
            final int[] ints2 = floatArray.getIntStorage();

            for (int i = 0; i < ints1.length; i++) {
                ints1[i] = Float.floatToRawIntBits(Float.intBitsToFloat(ints1[i]) - Float.intBitsToFloat(ints2[i]));
            }
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSubScalar")
    public abstract static class PrimSubScalarNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final NativeObject doSub(final NativeObject receiver, final double scalarValue,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] ints = receiver.getIntStorage();
            for (int i = 0; i < ints.length; i++) {
                ints[i] = Float.floatToRawIntBits((float) (Float.intBitsToFloat(ints[i]) - scalarValue));
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSum")
    public abstract static class PrimFloatArraySumNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        @Specialization(guards = {"receiver.isIntType()"})
        protected static final double doSum(final NativeObject receiver,
                        @Bind final Node node) {
            reportLoopCount(node, receiver.getIntLength());
            final int[] words = receiver.getIntStorage();
            double sum = 0;
            for (final int word : words) {
                sum += Float.intBitsToFloat(word);
            }
            return sum;
        }
    }
}
