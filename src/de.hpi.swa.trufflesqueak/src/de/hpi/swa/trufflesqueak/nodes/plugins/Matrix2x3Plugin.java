/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.util.List;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.POINT;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

public class Matrix2x3Plugin extends AbstractPrimitiveFactoryHolder {

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return Matrix2x3PluginFactory.getFactories();
    }

    protected abstract static class AbstractMatrix2x3PrimitiveNode extends AbstractPrimitiveNode {
        protected static final int MATRIX_SIZE = 6;
        /** 2^63, the smallest double that no longer fits into a long. */
        private static final double LONG_RANGE_END = 0x1p63;

        protected static final boolean isMatrix(final NativeObject object) {
            return object.isIntType() && object.getIntLength() == MATRIX_SIZE;
        }

        /** Reads a matrix element as 32-bit float without copying the underlying words. */
        protected static final float at(final int[] m, final int index) {
            return Float.intBitsToFloat(m[index]);
        }

        protected final PointersObject loadArgumentPoint(final Object object, final InlinedBranchProfile errorProfile, final Node node) {
            if (object instanceof final PointersObject point && isPoint(point)) {
                return point;
            }
            errorProfile.enter(node);
            throw PrimitiveFailed.GENERIC_ERROR;
        }

        protected static final double loadArgumentPointX(final PointersObject point, final AbstractPointersObjectReadNode readNode, final InlinedBranchProfile errorProfile, final Node node) {
            return loadArgumentPointAt(point, POINT.X, readNode, errorProfile, node);
        }

        protected static final double loadArgumentPointY(final PointersObject point, final AbstractPointersObjectReadNode readNode, final InlinedBranchProfile errorProfile, final Node node) {
            return loadArgumentPointAt(point, POINT.Y, readNode, errorProfile, node);
        }

        private static double loadArgumentPointAt(final PointersObject point, final long index, final AbstractPointersObjectReadNode readNode, final InlinedBranchProfile errorProfile,
                        final Node node) {
            final Object value = readNode.execute(point, index);
            if (value instanceof final Long longValue) {
                return longValue;
            } else if (value instanceof final Double doubleValue) {
                return doubleValue;
            } else if (value instanceof final FloatObject floatObject) {
                return floatObject.getValue();
            }
            errorProfile.enter(node);
            throw PrimitiveFailed.GENERIC_ERROR;
        }

        /** Answers the reciprocal of the determinant, which all inverted points of a matrix share. */
        protected static final double matrix2x3InvertedDeterminant(final int[] m, final InlinedBranchProfile errorProfile, final Node node) {
            final double det = at(m, 0) * at(m, 4) - at(m, 1) * at(m, 3);
            if (det == 0.0) {
                /* "Matrix is singular." */
                errorProfile.enter(node);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return 1.0 / det;
        }

        protected static final double matrix2x3InvertPointX(final int[] m, final double invertedDet, final double m23ArgX, final double m23ArgY) {
            final double x = m23ArgX - at(m, 2);
            final double y = m23ArgY - at(m, 5);
            return (x * at(m, 4) - at(m, 1) * y) * invertedDet;
        }

        protected static final double matrix2x3InvertPointY(final int[] m, final double invertedDet, final double m23ArgX, final double m23ArgY) {
            final double x = m23ArgX - at(m, 2);
            final double y = m23ArgY - at(m, 5);
            return (at(m, 0) * y - x * at(m, 3)) * invertedDet;
        }

        protected static final double matrix2x3TransformPointX(final int[] m, final double m23ArgX, final double m23ArgY) {
            return m23ArgX * at(m, 0) + m23ArgY * at(m, 1) + at(m, 2);
        }

        protected static final double matrix2x3TransformPointY(final int[] m, final double m23ArgX, final double m23ArgY) {
            return m23ArgX * at(m, 3) + m23ArgY * at(m, 4) + at(m, 5);
        }

        protected final PointersObject roundAndStoreResultPoint(final double m23ResultXValue, final double m23ResultYValue,
                        final AbstractPointersObjectWriteNode writeNode, final InlinedBranchProfile errorProfile, final Node node) {
            final double m23ResultX = m23ResultXValue + 0.5;
            final double m23ResultY = m23ResultYValue + 0.5;
            if (!(okayIntValue(m23ResultX) && okayIntValue(m23ResultY))) {
                errorProfile.enter(node);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return getContext().asPoint(writeNode, (long) m23ResultX, (long) m23ResultY);
        }

        protected final PointersObject roundAndStoreResultRect(final PointersObject dstRect, final double x0, final double y0, final double x1, final double y1,
                        final AbstractPointersObjectWriteNode writeNode, final InlinedBranchProfile errorProfile, final Node node) {
            final double minX = x0 + 0.5;
            final double maxX = x1 + 0.5;
            final double minY = y0 + 0.5;
            final double maxY = y1 + 0.5;
            if (!(okayIntValue(minX) && okayIntValue(maxX) && okayIntValue(minY) && okayIntValue(maxY))) {
                errorProfile.enter(node);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            final SqueakImageContext image = getContext();
            final PointersObject origin = image.asPoint(writeNode, (long) minX, (long) minY);
            final PointersObject corner = image.asPoint(writeNode, (long) maxX, (long) maxY);
            writeNode.execute(dstRect, 0, origin);
            writeNode.execute(dstRect, 1, corner);
            return dstRect;
        }

        /* (double) Long.MAX_VALUE is 2^63, which a cast to long would silently saturate. */
        private static boolean okayIntValue(final double value) {
            return Long.MIN_VALUE <= value && value < LONG_RANGE_END;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveComposeMatrix")
    protected abstract static class PrimComposeMatrixNode extends AbstractMatrix2x3PrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"isMatrix(receiver)", "isMatrix(aTransformation)", "isMatrix(result)"})
        protected static final Object doCompose(final NativeObject receiver, final NativeObject aTransformation, final NativeObject result) {
            final int[] m1 = receiver.getIntStorage();
            final int[] m2 = aTransformation.getIntStorage();
            final int[] m3 = result.getIntStorage();
            /* Compute all elements before storing any: result may be one of the operands. */
            final float a11 = at(m1, 0) * at(m2, 0) + at(m1, 1) * at(m2, 3);
            final float a12 = at(m1, 0) * at(m2, 1) + at(m1, 1) * at(m2, 4);
            final float a13 = at(m1, 0) * at(m2, 2) + at(m1, 1) * at(m2, 5) + at(m1, 2);
            final float a21 = at(m1, 3) * at(m2, 0) + at(m1, 4) * at(m2, 3);
            final float a22 = at(m1, 3) * at(m2, 1) + at(m1, 4) * at(m2, 4);
            final float a23 = at(m1, 3) * at(m2, 2) + at(m1, 4) * at(m2, 5) + at(m1, 5);
            m3[0] = Float.floatToRawIntBits(a11);
            m3[1] = Float.floatToRawIntBits(a12);
            m3[2] = Float.floatToRawIntBits(a13);
            m3[3] = Float.floatToRawIntBits(a21);
            m3[4] = Float.floatToRawIntBits(a22);
            m3[5] = Float.floatToRawIntBits(a23);
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveInvertPoint")
    protected abstract static class PrimInvertPointNode extends AbstractMatrix2x3PrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"isMatrix(receiver)", "isPoint(point)"})
        protected final PointersObject doInvert(final NativeObject receiver, final PointersObject point,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode,
                        @Cached final InlinedBranchProfile errorProfile) {
            final double m23ArgX = loadArgumentPointX(point, readNode, errorProfile, node);
            final double m23ArgY = loadArgumentPointY(point, readNode, errorProfile, node);
            final int[] m = receiver.getIntStorage();
            final double invertedDet = matrix2x3InvertedDeterminant(m, errorProfile, node);
            return roundAndStoreResultPoint(matrix2x3InvertPointX(m, invertedDet, m23ArgX, m23ArgY), matrix2x3InvertPointY(m, invertedDet, m23ArgX, m23ArgY), writeNode, errorProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveInvertRectInto")
    protected abstract static class PrimInvertRectIntoNode extends AbstractMatrix2x3PrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"isMatrix(receiver)", "srcRect.getSqueakClass() == dstRect.getSqueakClass()", "srcRect.size() == 2"})
        protected final PointersObject doInvert(final NativeObject receiver, final PointersObject srcRect, final PointersObject dstRect,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readPointNode,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode,
                        @Cached final InlinedBranchProfile errorProfile) {
            final int[] m = receiver.getIntStorage();

            /* Load top-left point */
            final PointersObject originPoint = loadArgumentPoint(readPointNode.execute(srcRect, 0), errorProfile, node);
            final double originX = loadArgumentPointX(originPoint, readNode, errorProfile, node);
            final double originY = loadArgumentPointY(originPoint, readNode, errorProfile, node);
            final double invertedDet = matrix2x3InvertedDeterminant(m, errorProfile, node);
            double minX = matrix2x3InvertPointX(m, invertedDet, originX, originY);
            double maxX = minX;
            double minY = matrix2x3InvertPointY(m, invertedDet, originX, originY);
            double maxY = minY;

            /* Load bottom-right point */
            final PointersObject cornerPoint = loadArgumentPoint(readPointNode.execute(srcRect, 1), errorProfile, node);
            final double cornerX = loadArgumentPointX(cornerPoint, readNode, errorProfile, node);
            final double cornerY = loadArgumentPointY(cornerPoint, readNode, errorProfile, node);
            final double m23ResultX1 = matrix2x3InvertPointX(m, invertedDet, cornerX, cornerY);
            final double m23ResultY1 = matrix2x3InvertPointY(m, invertedDet, cornerX, cornerY);
            minX = Math.min(minX, m23ResultX1);
            maxX = Math.max(maxX, m23ResultX1);
            minY = Math.min(minY, m23ResultY1);
            maxY = Math.max(maxY, m23ResultY1);

            /* Load top-right point */
            final double m23ResultX2 = matrix2x3InvertPointX(m, invertedDet, cornerX, originY);
            final double m23ResultY2 = matrix2x3InvertPointY(m, invertedDet, cornerX, originY);
            minX = Math.min(minX, m23ResultX2);
            maxX = Math.max(maxX, m23ResultX2);
            minY = Math.min(minY, m23ResultY2);
            maxY = Math.max(maxY, m23ResultY2);

            /* Load bottom-left point */
            final double m23ResultX3 = matrix2x3InvertPointX(m, invertedDet, originX, cornerY);
            final double m23ResultY3 = matrix2x3InvertPointY(m, invertedDet, originX, cornerY);
            minX = Math.min(minX, m23ResultX3);
            maxX = Math.max(maxX, m23ResultX3);
            minY = Math.min(minY, m23ResultY3);
            maxY = Math.max(maxY, m23ResultY3);

            return roundAndStoreResultRect(dstRect, minX, minY, maxX, maxY, writeNode, errorProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveIsIdentity")
    protected abstract static class PrimIsIdentityNode extends AbstractMatrix2x3PrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "isMatrix(receiver)")
        protected static final boolean doIdentity(final NativeObject receiver) {
            final int[] m = receiver.getIntStorage();
            /* Compare as floats, so that negative zero counts as zero. */
            return BooleanObject.wrap(at(m, 0) == 1.0f && at(m, 1) == 0.0f && at(m, 2) == 0.0f && at(m, 3) == 0.0f && at(m, 4) == 1.0f && at(m, 5) == 0.0f);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveIsPureTranslation")
    protected abstract static class PrimIsPureTranslationNode extends AbstractMatrix2x3PrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "isMatrix(receiver)")
        protected static final boolean doPure(final NativeObject receiver) {
            final int[] m = receiver.getIntStorage();
            /* Compare as floats, so that negative zero counts as zero. */
            return BooleanObject.wrap(at(m, 0) == 1.0f && at(m, 1) == 0.0f && at(m, 3) == 0.0f && at(m, 4) == 1.0f);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveTransformPoint")
    protected abstract static class PrimTransformPointNode extends AbstractMatrix2x3PrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"isMatrix(receiver)", "isPoint(point)"})
        protected final PointersObject doTransform(final NativeObject receiver, final PointersObject point,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode,
                        @Cached final InlinedBranchProfile errorProfile) {
            final double m23ArgX = loadArgumentPointX(point, readNode, errorProfile, node);
            final double m23ArgY = loadArgumentPointY(point, readNode, errorProfile, node);
            final int[] m = receiver.getIntStorage();
            return roundAndStoreResultPoint(matrix2x3TransformPointX(m, m23ArgX, m23ArgY), matrix2x3TransformPointY(m, m23ArgX, m23ArgY), writeNode, errorProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveTransformRectInto")
    protected abstract static class PrimTransformRectIntoNode extends AbstractMatrix2x3PrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"isMatrix(receiver)", "srcRect.getSqueakClass() == dstRect.getSqueakClass()", "srcRect.size() == 2"})
        protected final PointersObject doTransform(final NativeObject receiver, final PointersObject srcRect, final PointersObject dstRect,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readPointNode,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode,
                        @Cached final InlinedBranchProfile errorProfile) {
            final int[] m = receiver.getIntStorage();

            /* Load top-left point */
            final PointersObject point0 = loadArgumentPoint(readPointNode.execute(srcRect, 0), errorProfile, node);
            final double originX = loadArgumentPointX(point0, readNode, errorProfile, node);
            final double originY = loadArgumentPointY(point0, readNode, errorProfile, node);
            double minX = matrix2x3TransformPointX(m, originX, originY);
            double maxX = minX;
            double minY = matrix2x3TransformPointY(m, originX, originY);
            double maxY = minY;

            /* Load bottom-right point */
            final PointersObject point1 = loadArgumentPoint(readPointNode.execute(srcRect, 1), errorProfile, node);
            final double cornerX = loadArgumentPointX(point1, readNode, errorProfile, node);
            final double cornerY = loadArgumentPointY(point1, readNode, errorProfile, node);
            final double m23ResultX1 = matrix2x3TransformPointX(m, cornerX, cornerY);
            final double m23ResultY1 = matrix2x3TransformPointY(m, cornerX, cornerY);
            minX = Math.min(minX, m23ResultX1);
            maxX = Math.max(maxX, m23ResultX1);
            minY = Math.min(minY, m23ResultY1);
            maxY = Math.max(maxY, m23ResultY1);

            /* Load top-right point */
            final double m23ResultX2 = matrix2x3TransformPointX(m, cornerX, originY);
            final double m23ResultY2 = matrix2x3TransformPointY(m, cornerX, originY);
            minX = Math.min(minX, m23ResultX2);
            maxX = Math.max(maxX, m23ResultX2);
            minY = Math.min(minY, m23ResultY2);
            maxY = Math.max(maxY, m23ResultY2);

            /* Load bottom-left point */
            final double m23ResultX3 = matrix2x3TransformPointX(m, originX, cornerY);
            final double m23ResultY3 = matrix2x3TransformPointY(m, originX, cornerY);
            minX = Math.min(minX, m23ResultX3);
            maxX = Math.max(maxX, m23ResultX3);
            minY = Math.min(minY, m23ResultY3);
            maxY = Math.max(maxY, m23ResultY3);

            return roundAndStoreResultRect(dstRect, minX, minY, maxX, maxY, writeNode, errorProfile, node);
        }
    }
}
