/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.primitives.impl;

import static de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.STREAM.COLLECTION;
import static de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.STREAM.POSITION;
import static de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.STREAM.READ_LIMIT;
import static de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.STREAM.WRITE_LIMIT;

import java.util.List;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.RespecializeException;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.STREAM;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.FloatObjectNodes.FloatObjectNormalizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAtPut0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectInstSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.nodes.primitives.impl.ArithmeticPrimitives.AbstractArithmeticPrimitiveNode;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public final class ArrayStreamPrimitives extends AbstractPrimitiveFactoryHolder {

    @Override
    public List<NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return ArrayStreamPrimitivesFactory.getFactories();
    }

    protected abstract static class AbstractBasicAtOrAtPutNode extends AbstractPrimitiveNode {

        protected static final boolean inBoundsOfSqueakObject(final AbstractSqueakObject target, final int instSize, final long index, final SqueakObjectSizeNode sizeNode, final Node node) {
            return SqueakGuards.inBounds1(index, sizeNode.execute(node, target) - instSize);
        }

        protected static final Object basicAt(final AbstractSqueakObject receiver, final long index, final SqueakObjectSizeNode sizeNode, final SqueakObjectInstSizeNode instSizeNode,
                        final SqueakObjectAt0Node at0Node, final InlinedBranchProfile outOfBounceProfile, final Node node) {
            final int instSize = instSizeNode.execute(node, receiver);
            if (inBoundsOfSqueakObject(receiver, instSize, index, sizeNode, node)) {
                return at0Node.execute(node, receiver, index - 1 + instSize);
            } else {
                outOfBounceProfile.enter(node);
                throw PrimitiveFailed.BAD_INDEX;
            }
        }

        protected static final Object basicAtPut(final AbstractSqueakObject receiver, final long index, final Object value, final SqueakObjectSizeNode sizeNode,
                        final SqueakObjectInstSizeNode instSizeNode, final SqueakObjectAtPut0Node atput0Node, final InlinedBranchProfile outOfBounceProfile, final Node node) {
            final int instSize = instSizeNode.execute(node, receiver);
            if (inBoundsOfSqueakObject(receiver, instSize, index, sizeNode, node)) {
                atput0Node.execute(node, receiver, index - 1 + instSize, value);
                return value;
            } else {
                outOfBounceProfile.enter(node);
                throw PrimitiveFailed.BAD_INDEX;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 60)
    protected abstract static class PrimBasicAt2Node extends AbstractBasicAtOrAtPutNode implements Primitive1WithFallback {
        @Specialization
        protected static final Object doSqueakObject(final AbstractSqueakObject receiver, final long index,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAt0Node at0Node,
                        @Cached final InlinedBranchProfile outOfBounceProfile) {
            return basicAt(receiver, index, sizeNode, instSizeNode, at0Node, outOfBounceProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 60)
    protected abstract static class PrimBasicAt3Node extends AbstractBasicAtOrAtPutNode implements Primitive2WithFallback {
        @Specialization
        protected static final Object doSqueakObject(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAt0Node at0Node,
                        @Cached final InlinedBranchProfile outOfBounceProfile) {
            return basicAt(target, index, sizeNode, instSizeNode, at0Node, outOfBounceProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 61)
    protected abstract static class PrimBasicAtPut3Node extends AbstractBasicAtOrAtPutNode implements Primitive2WithFallback {
        @Specialization
        protected static final Object doSqueakObject(final AbstractSqueakObject receiver, final long index, final Object value,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAtPut0Node atput0Node,
                        @Cached final InlinedBranchProfile outOfBounceProfile) {
            return basicAtPut(receiver, index, value, sizeNode, instSizeNode, atput0Node, outOfBounceProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 61)
    protected abstract static class PrimBasicAtPut4Node extends AbstractBasicAtOrAtPutNode implements Primitive3WithFallback {
        @Specialization
        protected static final Object doSqueakObject(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index, final Object value,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAtPut0Node atput0Node,
                        @Cached final InlinedBranchProfile outOfBounceProfile) {
            return basicAtPut(target, index, value, sizeNode, instSizeNode, atput0Node, outOfBounceProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 62)
    protected abstract static class PrimSize1Node extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "isIndexable(receiver)")
        protected static final long doSqueakObject(final AbstractSqueakObject receiver,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode) {
            return sizeNode.execute(node, receiver) - instSizeNode.execute(node, receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 62)
    protected abstract static class PrimSize2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "isIndexable(target)")
        protected static final long doSqueakObject(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target,
                        @Bind final Node node,
                        @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectInstSizeNode instSizeNode) {
            return sizeNode.execute(node, target) - instSizeNode.execute(node, target);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 63)
    protected abstract static class PrimStringAtNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"obj.isByteType()", "inBounds1(index, obj.getByteLength())"})
        protected static final char doNativeObjectBytes(final NativeObject obj, final long index) {
            return (char) (obj.getByte(index - 1) & 0xFF);
        }

        @Specialization(guards = {"obj.isIntType()", "inBounds1(index, obj.getIntLength())"})
        protected static final Object doNativeObjectInts(final NativeObject obj, final long index,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile isImmediateProfile) {
            return CharacterObject.valueOf(obj.getInt(index - 1), isImmediateProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 64)
    protected abstract static class PrimStringAtPutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = {"obj.isByteType()", "inBounds1(index, obj.getByteLength())", "inByteRange(value)"})
        protected static final char doNativeObjectBytes(final NativeObject obj, final long index, final char value) {
            obj.setByte(index - 1, (byte) value);
            return value;
        }

        @Specialization(guards = {"obj.isIntType()", "inBounds1(index, obj.getIntLength())"})
        protected static final char doNativeObjectInts(final NativeObject obj, final long index, final char value) {
            obj.setInt(index - 1, value);
            return value;
        }

        @Specialization(guards = {"obj.isIntType()", "inBounds1(index, obj.getIntLength())"})
        protected static final CharacterObject doNativeObjectInts(final NativeObject obj, final long index, final CharacterObject value) {
            obj.setInt(index - 1, (int) value.getValue());
            return value;
        }

        protected static final boolean inByteRange(final char value) {
            return value <= NativeObject.BYTE_MAX;
        }
    }

    /*
     * Stream primitives (optional, see Object>>#whatIsAPrimitive). They only succeed for streams on
     * Arrays and ByteStrings (exact classes, so #at: and #at:put: are not overridden) with
     * SmallInteger positions within bounds. In this case, the fallback code of all methods with
     * these primitives (e.g., ReadStream>>#next, WriteStream>>#nextPut:, PositionableStream>>#atEnd,
     * StandardFileStream>>#basicNext) does the same. Otherwise, they fail before any side effect.
     */
    protected abstract static class AbstractStreamPrimitiveNode extends AbstractPrimitiveNode {
        protected static final boolean isArray(final SqueakImageContext image, final Object collection) {
            return collection instanceof final ArrayObject array && array.isNotForwarded() && array.hasSqueakClass(image.arrayClass);
        }

        protected static final boolean isByteString(final SqueakImageContext image, final Object collection) {
            return collection instanceof final NativeObject string && string.isNotForwarded() && string.hasSqueakClass(image.byteStringClass) && string.isByteType();
        }
    }

    @GenerateNodeFactory
    @ImportStatic(STREAM.class)
    @SqueakPrimitive(indices = 65)
    protected abstract static class PrimStreamNextNode extends AbstractStreamPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "receiver.instsize() > READ_LIMIT")
        protected static final Object doNext(final PointersObject receiver,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Cached final AbstractPointersObjectReadNode collectionReadNode,
                        @Cached final AbstractPointersObjectReadNode positionReadNode,
                        @Cached final AbstractPointersObjectReadNode limitReadNode,
                        @Cached final AbstractPointersObjectWriteNode positionWriteNode,
                        @Cached final ArrayObjectSizeNode arraySizeNode,
                        @Cached final ArrayObjectReadNode arrayReadNode) {
            if (positionReadNode.execute(receiver, POSITION) instanceof final Long position && limitReadNode.execute(receiver, READ_LIMIT) instanceof final Long limit &&
                            0 <= position && position < limit) {
                final Object collection = collectionReadNode.execute(receiver, COLLECTION);
                if (isArray(image, collection) && position < arraySizeNode.execute(node, (ArrayObject) collection)) {
                    final Object value = arrayReadNode.execute(node, (ArrayObject) collection, position);
                    positionWriteNode.execute(receiver, POSITION, position + 1);
                    return value;
                } else if (isByteString(image, collection) && position < ((NativeObject) collection).getByteLength()) {
                    final char value = (char) Byte.toUnsignedInt(((NativeObject) collection).getByte(position));
                    positionWriteNode.execute(receiver, POSITION, position + 1);
                    return value;
                }
            }
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @ImportStatic(STREAM.class)
    @SqueakPrimitive(indices = 66)
    protected abstract static class PrimStreamNextPutNode extends AbstractStreamPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "receiver.instsize() > WRITE_LIMIT")
        protected static final Object doNextPut(final PointersObject receiver, final Object value,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Cached final AbstractPointersObjectReadNode collectionReadNode,
                        @Cached final AbstractPointersObjectReadNode positionReadNode,
                        @Cached final AbstractPointersObjectReadNode limitReadNode,
                        @Cached final AbstractPointersObjectWriteNode positionWriteNode,
                        @Cached final ArrayObjectSizeNode arraySizeNode,
                        @Cached final ArrayObjectWriteNode arrayWriteNode) {
            if (positionReadNode.execute(receiver, POSITION) instanceof final Long position && limitReadNode.execute(receiver, WRITE_LIMIT) instanceof final Long limit &&
                            0 <= position && position < limit) {
                final Object collection = collectionReadNode.execute(receiver, COLLECTION);
                if (isArray(image, collection) && position < arraySizeNode.execute(node, (ArrayObject) collection)) {
                    positionWriteNode.execute(receiver, POSITION, position + 1);
                    arrayWriteNode.execute(node, (ArrayObject) collection, position, value);
                    return value;
                } else if (value instanceof final Character c && c <= NativeObject.BYTE_MAX && isByteString(image, collection) && position < ((NativeObject) collection).getByteLength()) {
                    positionWriteNode.execute(receiver, POSITION, position + 1);
                    ((NativeObject) collection).setByte(position, (byte) (char) c);
                    return value;
                }
            }
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @ImportStatic(STREAM.class)
    @SqueakPrimitive(indices = 67)
    protected abstract static class PrimStreamAtEndNode extends AbstractStreamPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "receiver.instsize() > READ_LIMIT")
        protected static final boolean doAtEnd(final PointersObject receiver,
                        @Cached final AbstractPointersObjectReadNode positionReadNode,
                        @Cached final AbstractPointersObjectReadNode limitReadNode) {
            if (positionReadNode.execute(receiver, POSITION) instanceof final Long position && limitReadNode.execute(receiver, READ_LIMIT) instanceof final Long limit) {
                return position >= limit;
            }
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 143)
    protected abstract static class PrimShortAtNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isShortType()", "inBounds1(index, receiver.getShortLength())"})
        protected static final long doNativeShorts(final NativeObject receiver, final long index) {
            return UnsafeUtils.getShort(receiver.getShortStorage(), index - 1);
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength(), 2)"})
        protected static final long doNativeInts(final NativeObject receiver, final long index) {
            return UnsafeUtils.getShort(receiver.getIntStorage(), index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 144)
    protected abstract static class PrimShortAtPutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = {"receiver.isShortType()", "inBounds1(index, receiver.getShortLength())", "inShortRange(value)"})
        protected static final long doNativeShorts(final NativeObject receiver, final long index, final long value) {
            UnsafeUtils.putShort(receiver.getShortStorage(), index - 1, (short) value);
            return value;
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength(), 2)", "inShortRange(value)"})
        protected static final long doNativeInts(final NativeObject receiver, final long index, final long value) {
            UnsafeUtils.putShort(receiver.getIntStorage(), index - 1, (short) value);
            return value;
        }

        protected static final boolean inShortRange(final long value) {
            return Short.MIN_VALUE <= value && value <= Short.MAX_VALUE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 165)
    protected abstract static class PrimIntegerAtNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final long doNativeInt(final NativeObject receiver, final long index) {
            return receiver.getInt(index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 166)
    protected abstract static class PrimIntegerAtPutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())", "fitsIntoInt(value)"})
        protected static final long doNativeInt(final NativeObject receiver, final long index, final long value) {
            receiver.setInt(index - 1, (int) value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 238)
    protected abstract static class PrimFloatArrayAtNode extends AbstractArithmeticPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"}, rewriteOn = RespecializeException.class)
        protected static final double doAtIntFinite(final NativeObject receiver, final long index) throws RespecializeException {
            return ensureFinite(Float.intBitsToFloat(receiver.getInt(index - 1)));
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"}, replaces = "doAtIntFinite")
        protected static final Object doAtInt(final NativeObject receiver, final long index,
                        @Bind final Node node,
                        @Shared("normalizeNode") @Cached final FloatObjectNormalizeNode normalizeNode) {
            return normalizeNode.execute(node, Float.intBitsToFloat(receiver.getInt(index - 1)));
        }

        @Specialization(guards = {"receiver.isLongType()", "inBounds1(index, receiver.getLongLength())"}, rewriteOn = RespecializeException.class)
        protected static final double doAtLongFinite(final NativeObject receiver, final long index) throws RespecializeException {
            return ensureFinite(Double.longBitsToDouble(receiver.getLong(index - 1)));
        }

        @Specialization(guards = {"receiver.isLongType()", "inBounds1(index, receiver.getLongLength())"}, replaces = "doAtLongFinite")
        protected static final Object doAtLong(final NativeObject receiver, final long index,
                        @Bind final Node node,
                        @Shared("normalizeNode") @Cached final FloatObjectNormalizeNode normalizeNode) {
            return normalizeNode.execute(node, Double.longBitsToDouble(receiver.getLong(index - 1)));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 239)
    protected abstract static class PrimFloatArrayAtPutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final double doAtPutInt(final NativeObject receiver, final long index, final double value) {
            receiver.setInt(index - 1, Float.floatToRawIntBits((float) value));
            return value;
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final double doAtPutIntLong(final NativeObject receiver, final long index, final long value) {
            return doAtPutInt(receiver, index, value);
        }

        @Specialization(guards = {"receiver.isIntType()", "inBounds1(index, receiver.getIntLength())"})
        protected static final FloatObject doAtPutIntFloat(final NativeObject receiver, final long index, final FloatObject value) {
            doAtPutInt(receiver, index, value.getValue());
            return value;
        }

        @Specialization(guards = {"receiver.isLongType()", "inBounds1(index, receiver.getLongLength())"})
        protected static final double doAtPutLong(final NativeObject receiver, final long index, final double value) {
            receiver.setLong(index - 1, Double.doubleToRawLongBits(value));
            return value;
        }

        @Specialization(guards = {"receiver.isLongType()", "inBounds1(index, receiver.getLongLength())"})
        protected static final double doAtPutLongLong(final NativeObject receiver, final long index, final long value) {
            return doAtPutLong(receiver, index, value);
        }

        @Specialization(guards = {"receiver.isLongType()", "inBounds1(index, receiver.getLongLength())"})
        protected static final FloatObject doAtPutLongFloat(final NativeObject receiver, final long index, final FloatObject value) {
            doAtPutLong(receiver, index, value.getValue());
            return value;
        }
    }
}
