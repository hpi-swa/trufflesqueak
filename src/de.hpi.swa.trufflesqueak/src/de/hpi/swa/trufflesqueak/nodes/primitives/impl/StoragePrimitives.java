/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.primitives.impl;

import java.util.List;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.ReportPolymorphism;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.profiles.InlinedIntValueProfile;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.RespecializeException;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAtPut0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectBecomeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectInstSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectNewNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

public final class StoragePrimitives extends AbstractPrimitiveFactoryHolder {

    @TruffleBoundary
    protected static boolean containsReadOnlyObject(final Object[] objects) {
        for (final Object object : objects) {
            if (object instanceof final AbstractSqueakObjectWithHash o && o.isReadOnly()) {
                return true;
            }
        }
        return false;
    }

    protected abstract static class AbstractArrayBecomeOneWayPrimitiveNode extends AbstractPrimitiveNode {

        protected final Object performPointersBecomeOneWay(final ArrayObject fromArray, final ArrayObject toArray, final boolean copyHash) {
            if (!fromArray.isObjectType() || !toArray.isObjectType() || fromArray.getObjectLength() != toArray.getObjectLength()) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            // Need to operate on copy of `fromPointers` because itself might also be changed.
            final Object[] fromPointers = fromArray.getObjectStorage().clone();
            final Object[] toPointers = toArray.getObjectStorage();
            final SqueakImageContext image = getContext();
            if (image.hasReadOnlyObjects() && (containsReadOnlyObject(fromPointers) || copyHash && containsReadOnlyObject(toPointers))) {
                /* Read-only objects cannot become other objects (see SpurMemoryManager>>containOnlyValidBecomeObjects:and:twoWay:copyHash:). */
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.NO_MODIFICATION;
            }
            final Object result = image.objectGraphUtils.pointersBecomeOneWay(fromArray, fromPointers, toPointers, copyHash);
            image.flushMethodCacheAfterBecome();
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 68)
    protected abstract static class PrimCompiledMethodObjectAtNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "index == 1")
        protected static final long getHeader(final CompiledCodeObject receiver, @SuppressWarnings("unused") final long index) {
            return receiver.getHeader();
        }

        @Specialization(guards = {"index > 1", "literalIndex < receiver.getNumLiterals()"})
        protected static final Object getLiteral(final CompiledCodeObject receiver, @SuppressWarnings("unused") final long index,
                        @Bind("minus2(index)") final long literalIndex) {
            return receiver.getLiteral(literalIndex);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 69)
    protected abstract static class PrimCompiledMethodObjectAtPutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"!receiver.isReadOnly()", "index == 1"})
        protected static final long setHeader(final CompiledCodeObject receiver, @SuppressWarnings("unused") final long index, final long value) {
            receiver.setHeader(value);
            return value;
        }

        @Specialization(guards = {"!receiver.isReadOnly()", "index > 1", "literalIndex < receiver.getNumLiterals()"})
        protected static final Object setLiteral(final CompiledCodeObject receiver, @SuppressWarnings("unused") final long index, final Object value,
                        @Bind("minus2(index)") final long literalIndex) {
            receiver.setLiteralAndInvalidate(literalIndex, value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {70, 596 /* Pharo: primitiveNewOldSpace */})
    public abstract static class PrimNewNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = {"receiver == cachedReceiver"}, assumptions = {"cachedReceiver.getClassFormatStable()"}, limit = "NEW_CACHE_LIMIT")
        protected static final AbstractSqueakObjectWithHash newDirect(@SuppressWarnings("unused") final ClassObject receiver,
                        @Bind final Node node,
                        @Cached("receiver.withEnsuredBehaviorHash()") final ClassObject cachedReceiver,
                        @Exclusive @Cached final SqueakObjectNewNode newNode) {
            try {
                return newNode.execute(node, cachedReceiver);
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = "newDirect")
        protected static final AbstractSqueakObjectWithHash newIndirect(final ClassObject receiver,
                        @Bind final Node node,
                        @Exclusive @Cached final SqueakObjectNewNode newNode) {
            receiver.ensureBehaviorHash();
            try {
                return newNode.execute(node, receiver);
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {71, 597 /* Pharo: primitiveNewWithArgOldSpace */})
    protected abstract static class PrimNewWithArgNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization(guards = {"receiver == cachedReceiver", "isInstantiable(cachedReceiver, size)"}, assumptions = {"cachedReceiver.getClassFormatStable()"}, limit = "NEW_CACHE_LIMIT")
        protected static final AbstractSqueakObjectWithHash newWithArgDirect(@SuppressWarnings("unused") final ClassObject receiver, final long size,
                        @Bind final Node node,
                        @Cached(value = "createIdentityProfile()", inline = true) final InlinedIntValueProfile sizeProfile,
                        @Cached("receiver.withEnsuredBehaviorHash()") final ClassObject cachedReceiver,
                        @Exclusive @Cached final SqueakObjectNewNode newNode) {
            try {
                return newNode.execute(node, cachedReceiver, sizeProfile.profile(node, (int) size));
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = "newWithArgDirect", guards = "isInstantiable(receiver, size)")
        protected static final AbstractSqueakObjectWithHash newWithArg(final ClassObject receiver, final long size,
                        @Bind final Node node,
                        @Exclusive @Cached final SqueakObjectNewNode newNode) {
            receiver.ensureBehaviorHash();
            try {
                return newNode.execute(node, receiver, (int) size);
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
        }

        protected static final boolean isInstantiable(final ClassObject receiver, final long size) {
            return size == 0 || receiver.isVariable() && 0 <= size && size <= Integer.MAX_VALUE;
        }

        @SuppressWarnings("unused")
        @Fallback
        protected static final Object doBadArgument(final Object receiver, final Object value) {
            if (receiver instanceof final ClassObject classObject && classObject.isVariable() && value instanceof final Long size && size > Integer.MAX_VALUE) {
                /* The image retries after a garbage collection and then signals that it is out of memory. */
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 72)
    protected abstract static class PrimArrayBecomeOneWayNode extends AbstractArrayBecomeOneWayPrimitiveNode implements Primitive1WithFallback {

        @Specialization
        protected final Object doForward(final ArrayObject fromArray, final ArrayObject toArray) {
            return performPointersBecomeOneWay(fromArray, toArray, true);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(receiver)"})
        protected static final Object doBadReceiver(final Object receiver, final ArrayObject argument) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(argument)"})
        protected static final Object doBadArgument(final ArrayObject receiver, final Object argument) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 73)
    protected abstract static class PrimInstVarAt2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, receiver))", limit = "1")
        protected static final Object doAt(final Object receiver, final long index,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAt0Node at0Node) {
            return at0Node.execute(node, receiver, index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 73)
    /* Context>>#object:instVarAt: */
    protected abstract static class PrimInstVarAt3Node extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "inBounds1(index, instSizeNode.execute(node, target))", limit = "1")
        protected static final Object doAt(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAt0Node at0Node) {
            return at0Node.execute(node, target, index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 74)
    protected abstract static class PrimInstVarAtPut3Node extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, receiver))", limit = "1")
        protected static final Object doAtPut(final Object receiver, final long index, final Object value,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.executeWithWriteBarrier(node, receiver, index - 1, value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 74)
    /* Context>>#object:instVarAt:put: */
    protected abstract static class PrimInstVarAtPut4Node extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "inBounds1(index, instSizeNode.execute(node, target))", limit = "1")
        protected static final Object doAtPut(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index, final Object value,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectInstSizeNode instSizeNode,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.executeWithWriteBarrier(node, target, index - 1, value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 75)
    protected abstract static class PrimIdentityHashNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected static final long doAbstractSqueakObjectWithHash(final AbstractSqueakObjectWithHash object,
                        @Bind final Node node,
                        @Cached final InlinedBranchProfile needsHashProfile) {
            assert object.assertNotForwarded();
            return object.getOrCreateSqueakHash(needsHashProfile, node);
        }

        @Specialization
        protected static final long doNil(@SuppressWarnings("unused") final NilObject object) {
            return NilObject.SQUEAK_HASH;
        }

        @Specialization
        protected static final long doBoolean(final boolean object,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile profile) {
            return profile.profile(node, object) ? BooleanObject.TRUE_SQUEAK_HASH : BooleanObject.FALSE_SQUEAK_HASH;
        }
    }

    /** Pharo: primitiveNewPinned. */
    @GenerateNodeFactory
    @SqueakPrimitive(indices = 598)
    protected abstract static class PrimNewPinnedNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected static final AbstractSqueakObjectWithHash doNew(final ClassObject receiver,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Cached final SqueakObjectNewNode newNode) {
            receiver.ensureBehaviorHash();
            final AbstractSqueakObjectWithHash object = newNode.execute(node, receiver);
            pin(image, object);
            return object;
        }

        @TruffleBoundary
        protected static final void pin(final SqueakImageContext image, final AbstractSqueakObjectWithHash object) {
            image.getThreadedFFI().setPinned(object, true);
        }
    }

    /** Pharo: primitiveNewWithArgPinned. */
    @GenerateNodeFactory
    @ImportStatic(Integer.class)
    @SqueakPrimitive(indices = 599)
    protected abstract static class PrimNewWithArgPinnedNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"receiver.isVariable()", "0 <= size", "size <= MAX_VALUE"})
        protected static final AbstractSqueakObjectWithHash doNew(final ClassObject receiver, final long size,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Cached final SqueakObjectNewNode newNode) {
            receiver.ensureBehaviorHash();
            final AbstractSqueakObjectWithHash object;
            try {
                object = newNode.execute(node, receiver, (int) size);
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
            PrimNewPinnedNode.pin(image, object);
            return object;
        }
    }

    /* primitiveNextInstance (#78) deprecated in favor of primitiveAllInstances (#177). */

    @GenerateNodeFactory
    @ImportStatic(Integer.class)
    @SqueakPrimitive(indices = 79)
    protected abstract static class PrimNewMethodNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"receiver.isCompiledMethodClassType()", "0 <= bytecodeCount", "bytecodeCount <= MAX_VALUE"})
        protected final CompiledCodeObject newMethod(final ClassObject receiver, final long bytecodeCount, final long header) {
            final SqueakImageContext image = getContext();
            assert receiver.getBasicInstanceSize() == 0;
            assert receiver.includesBehavior(image.compiledMethodClass.getSuperclassOrNull()) : "Receiver must be subclass of CompiledCode";
            try {
                final CompiledCodeObject newMethod = CompiledCodeObject.newOfSize((int) bytecodeCount, receiver);
                newMethod.initializeHeader(header);
                return newMethod;
            } catch (final OutOfMemoryError e) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.INSUFFICIENT_OBJECT_MEMORY;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 128)
    protected abstract static class PrimArrayBecomeNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"sizeNode.execute(node, receiver) == sizeNode.execute(node, other)"})
        protected final ArrayObject doBecome(final ArrayObject receiver, final ArrayObject other,
                        @Bind final Node node,
                        @Shared("sizeNode") @Cached final ArrayObjectSizeNode sizeNode,
                        @Cached final SqueakObjectBecomeNode becomeNode,
                        @Cached final ArrayObjectReadNode readNode,
                        @Cached final InlinedBranchProfile failProfile) {
            final int receiverSize = sizeNode.execute(node, receiver);
            if (getContext().hasReadOnlyObjects() && receiver.isObjectType() && other.isObjectType() &&
                            (containsReadOnlyObject(receiver.getObjectStorage()) || containsReadOnlyObject(other.getObjectStorage()))) {
                failProfile.enter(node);
                throw PrimitiveFailed.NO_MODIFICATION;
            }
            int numBecomes = 0;
            final Object[] lefts = new Object[receiverSize];
            final Object[] rights = new Object[receiverSize];
            for (int i = 0; i < receiverSize; i++) {
                final Object left = readNode.execute(node, receiver, i);
                final Object right = readNode.execute(node, other, i);
                if (becomeNode.execute(node, left, right)) {
                    lefts[numBecomes] = left;
                    rights[numBecomes] = right;
                    numBecomes++;
                } else {
                    failProfile.enter(node);
                    // Overlapping pairs must be undone in reverse order.
                    for (int j = numBecomes - 1; j >= 0; j--) {
                        becomeNode.execute(node, lefts[j], rights[j]);
                    }
                    throw PrimitiveFailed.GENERIC_ERROR;
                }
            }
            getContext().flushMethodCacheAfterBecome();
            return receiver;
        }

        @Specialization(guards = {"sizeNode.execute(node, receiver) != sizeNode.execute(node, other)"})
        @SuppressWarnings("unused")
        protected static final ArrayObject doBadSize(final ArrayObject receiver, final ArrayObject other,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @Shared("sizeNode") @Cached final ArrayObjectSizeNode sizeNode) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }

        @Specialization(guards = {"!isArrayObject(receiver)"})
        @SuppressWarnings("unused")
        protected static final ArrayObject doBadReceiver(final Object receiver, final ArrayObject other) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }

        @Specialization(guards = {"!isArrayObject(other)"})
        @SuppressWarnings("unused")
        protected static final ArrayObject doBadArgument(final ArrayObject receiver, final Object other) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 129)
    protected abstract static class PrimSpecialObjectsArrayNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final ArrayObject doGet(@SuppressWarnings("unused") final Object receiver) {
            return getContext().specialObjectsArray;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 138)
    protected abstract static class PrimSomeObjectNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final NilObject doGet(@SuppressWarnings("unused") final Object receiver) {
            return NilObject.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 139)
    protected abstract static class PrimNextObjectNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected final AbstractSqueakObject doNext(final AbstractSqueakObjectWithClassAndHash receiver) {
            return getContext().objectGraphUtils.nextObject(receiver);
        }
    }

    @GenerateNodeFactory
    @ImportStatic(CharacterObject.class)
    @SqueakPrimitive(indices = 170)
    protected abstract static class PrimCharacterValue1Node extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = {"0 <= receiver", "receiver <= MAX_CODE_POINT"}, rewriteOn = RespecializeException.class)
        protected static final char doLongExact(final long receiver) throws RespecializeException {
            return CharacterObject.valueExactOf(receiver);
        }

        @Specialization(guards = {"0 <= receiver", "receiver <= MAX_CODE_POINT"}, replaces = "doLongExact")
        protected static final Object doLong(final long receiver,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile isImmediateProfile) {
            return CharacterObject.valueOf((int) receiver, isImmediateProfile, node);
        }
    }

    @GenerateNodeFactory
    @ImportStatic(CharacterObject.class)
    @SqueakPrimitive(indices = 170)
    protected abstract static class PrimCharacterValue2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"0 <= target", "target <= MAX_CODE_POINT"}, rewriteOn = RespecializeException.class)
        protected static final char doClassLongExact(@SuppressWarnings("unused") final Object receiver, final long target) throws RespecializeException {
            return CharacterObject.valueExactOf(target);
        }

        @Specialization(guards = {"0 <= target", "target <= MAX_CODE_POINT"}, replaces = "doClassLongExact")
        protected static final Object doClassLong(@SuppressWarnings("unused") final Object receiver, final long target,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile isImmediateProfile) {
            return CharacterObject.valueOf((int) target, isImmediateProfile, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 171)
    protected abstract static class PrimImmediateAsIntegerNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        @Specialization
        protected static final long doChar(final char receiver) {
            return receiver;
        }

        @Specialization
        protected static final long doCharacterObject(final CharacterObject receiver) {
            return receiver.getValue();
        }

        @Specialization
        protected static final long doDouble(final double receiver) {
            return Double.doubleToRawLongBits(receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 173)
    protected abstract static class PrimSlotAt2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, receiver))", limit = "1")
        protected static final Object doSlotAt(final Object receiver, final long index,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAt0Node at0Node) {
            return at0Node.execute(node, receiver, index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 173)
    protected abstract static class PrimSlotAt3Node extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, target))", limit = "1")
        protected static final Object doSlotAt(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAt0Node at0Node) {
            return at0Node.execute(node, target, index - 1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 174)
    protected abstract static class PrimSlotAtPut3Node extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, receiver))", limit = "1")
        protected static final Object doSlotAtPut(final Object receiver, final long index, final Object value,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.executeWithWriteBarrier(node, receiver, index - 1, value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 174)
    protected abstract static class PrimSlotAtPut4Node extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "inBounds1(index, sizeNode.execute(node, target))", limit = "1")
        protected static final Object doSlotAtPut(@SuppressWarnings("unused") final Object receiver, final AbstractSqueakObject target, final long index, final Object value,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final SqueakObjectSizeNode sizeNode,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.executeWithWriteBarrier(node, target, index - 1, value);
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 175)
    protected abstract static class PrimBehaviorHashNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        /* Cache one class hash (helps String>>#hash). */
        @SuppressWarnings("unused")
        @Specialization(guards = "receiver == cachedClass", limit = "1")
        protected static final long doClassCached(final ClassObject receiver,
                        @Cached("receiver") final ClassObject cachedClass,
                        @Cached("doClassUncached(receiver)") final long cachedHash) {
            return cachedHash;
        }

        @Specialization(replaces = "doClassCached")
        protected static final long doClassUncached(final ClassObject receiver) {
            receiver.ensureBehaviorHash();
            return receiver.getSqueakHash();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 178)
    protected abstract static class PrimAllObjectsNode extends AbstractPrimitiveNode implements Primitive0 {

        @Specialization
        protected final ArrayObject doAll(@SuppressWarnings("unused") final Object receiver) {
            final SqueakImageContext image = getContext();
            return image.asArrayOfObjects(image.objectGraphUtils.allInstances());
        }
    }

    private abstract static class AbstractPrimSizeInBytesOfInstance1Node extends AbstractPrimitiveNode {
        /* See SpurMemoryManager>>#objectBytesForSlots: (64-bit). */
        protected static final long byteSizeForSlots(final long numSlots) {
            final long headerSlots = numSlots >= 255 ? 2 : 1; // objects with many slots have an overflow header
            return (Math.max(numSlots, 1) + headerSlots) * Long.BYTES;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 181)
    protected abstract static class PrimSizeInBytesOfInstance1Node extends AbstractPrimSizeInBytesOfInstance1Node implements Primitive0WithFallback {
        @Specialization
        protected static final long doBasicSize(final ClassObject receiver) {
            return byteSizeForSlots(receiver.getBasicInstanceSize());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 181)
    protected abstract static class PrimSizeInBytesOfInstance2Node extends AbstractPrimSizeInBytesOfInstance1Node implements Primitive1WithFallback {
        @Specialization(guards = {"numElements >= 0", "between(receiver.getInstanceSpecification(), 2, 4) || receiver.getInstanceSpecification() == 9"})
        protected static final long doSize64bit(final ClassObject receiver, final long numElements) {
            return byteSizeForSlots(receiver.getBasicInstanceSize() + numElements);
        }

        @Specialization(guards = {"numElements >= 0", "between(receiver.getInstanceSpecification(), 10, 11)"})
        protected static final long doSize32bit(final ClassObject receiver, final long numElements) {
            return byteSizeForSlots(receiver.getBasicInstanceSize() + (numElements + 1) / 2);
        }

        @Specialization(guards = {"numElements >= 0", "between(receiver.getInstanceSpecification(), 12, 15)"})
        protected static final long doSize16bit(final ClassObject receiver, final long numElements) {
            return byteSizeForSlots(receiver.getBasicInstanceSize() + (numElements + 3) / 4);
        }

        @Specialization(guards = {"numElements >= 0", "receiver.getInstanceSpecification() >= 16"})
        protected static final long doSize8bit(final ClassObject receiver, final long numElements) {
            return byteSizeForSlots(receiver.getBasicInstanceSize() + (numElements + 7) / 8);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 248)
    protected abstract static class PrimArrayBecomeOneWayNoCopyHashNode extends AbstractArrayBecomeOneWayPrimitiveNode implements Primitive1WithFallback {

        @Specialization
        protected final Object doForward(final ArrayObject fromArray, final ArrayObject toArray) {
            return performPointersBecomeOneWay(fromArray, toArray, false);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(receiver)"})
        protected static final Object doBadReceiver(final Object receiver, final ArrayObject argument) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(argument)"})
        protected static final Object doBadArgument(final ArrayObject receiver, final Object argument) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 249)
    protected abstract static class PrimArrayBecomeOneWayCopyHashArgNode extends AbstractArrayBecomeOneWayPrimitiveNode implements Primitive2WithFallback {

        @Specialization
        protected final Object doForward(final ArrayObject fromArray, final ArrayObject toArray, final boolean copyHash,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile copyHashProfile) {
            return performPointersBecomeOneWay(fromArray, toArray, copyHashProfile.profile(node, copyHash));
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(receiver)"})
        protected static final Object doBadReceiver(final Object receiver, final ArrayObject argument, final boolean copyHash) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"!isArrayObject(argument)"})
        protected static final Object doBadArgument(final ArrayObject receiver, final Object argument, final boolean copyHash) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @Override
    public List<NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return StoragePrimitivesFactory.getFactories();
    }
}
