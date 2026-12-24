/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.NonIdempotent;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.Returns.AbstractStandardSendReturn;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonLocalReturn;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.Dispatch1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.Dispatch2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchDirectedSuperNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchSuperNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchDirectedSuperNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchIndirectNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchSuperNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchUtils;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueWithArgNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueWithArgNodeGen;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

/**
 * Send helpers for the operations of the Bytecode DSL interpreter. The operations hold the regular
 * dispatch nodes (with inline caches) directly. In the uncached tier, there is no dispatch node
 * ({@code null}) and sends fall back to an indirect dispatch.
 */
public final class DSLSendNodes {
    private static final String[] READONLY_BINDING_CLASSES = {"ClassBinding", "ReadOnlyVariableBinding"};

    private static final Assumption[] NEVER_VALID = {Assumption.NEVER_VALID};

    /** Number of layouts per instance variable access before it uses the generic nodes. */
    public static final int POINTERS_LAYOUT_LIMIT = 3;

    private DSLSendNodes() {
    }

    /*
     * Dispatch nodes of operations in the cached and the uncached tier (see @Cached#uncached).
     */

    @NeverDefault
    public static Dispatch0Node createDispatch0(final NativeObject selector) {
        return Dispatch0Node.create(selector);
    }

    public static Dispatch0Node noDispatch0() {
        return null;
    }

    @NeverDefault
    public static Dispatch1Node createDispatch1(final NativeObject selector) {
        return Dispatch1Node.create(selector);
    }

    public static Dispatch1Node noDispatch1() {
        return null;
    }

    @NeverDefault
    public static Dispatch2Node createDispatch2(final NativeObject selector) {
        return Dispatch2Node.create(selector);
    }

    public static Dispatch2Node noDispatch2() {
        return null;
    }

    @NeverDefault
    public static DispatchNaryNode createDispatchNary(final NativeObject selector) {
        return DispatchNaryNode.create(selector);
    }

    public static DispatchNaryNode noDispatchNary() {
        return null;
    }

    @NeverDefault
    public static DispatchValueNode createDispatchValue() {
        return DispatchValueNodeGen.create();
    }

    public static DispatchValueNode noDispatchValue() {
        return null;
    }

    @NeverDefault
    public static DispatchValueWithArgNode createDispatchValueWithArg() {
        return DispatchValueWithArgNodeGen.create();
    }

    public static DispatchValueWithArgNode noDispatchValueWithArg() {
        return null;
    }

    @NeverDefault
    public static DispatchSuperNaryNode createDispatchSuper(final SqueakBytecodeRootNode root, final NativeObject selector) {
        return DispatchSuperNaryNodeGen.create(root.getCode(), selector);
    }

    @NeverDefault
    public static DispatchDirectedSuperNaryNode createDispatchDirectedSuper(final NativeObject selector) {
        return DispatchDirectedSuperNaryNodeGen.create(selector);
    }

    /**
     * Returns the assumptions under which a send of the selector to instances of the class runs
     * the given primitive. They are never valid if the class understands the selector differently.
     */
    public static Assumption[] primitiveAssumptions(final ClassObject lookupClass, final NativeObject selector, final int numArgs, final int primitiveIndex) {
        final Assumption[] assumptions = DispatchUtils.createAssumptionsForPrimitive(lookupClass, selector, numArgs, primitiveIndex);
        return assumptions != null ? assumptions : NEVER_VALID;
    }

    /** The class whose instances the array operations have fast paths for. */
    public static ClassObject arrayClass(final SqueakBytecodeRootNode root) {
        return root.getImage().arrayClass;
    }

    public static ClassObject byteStringClass(final SqueakBytecodeRootNode root) {
        return root.getImage().byteStringClass;
    }

    public static ClassObject byteArrayClass(final SqueakBytecodeRootNode root) {
        return root.getImage().byteArrayClass;
    }

    public static boolean isByteString(final SqueakBytecodeRootNode root, final NativeObject object) {
        return object.hasSqueakClass(root.getImage().byteStringClass);
    }

    public static boolean isByteArray(final SqueakBytecodeRootNode root, final NativeObject object) {
        return object.hasSqueakClass(root.getImage().byteArrayClass);
    }

    public static boolean isArray(final SqueakBytecodeRootNode root, final ArrayObject object) {
        return object.getSqueakClass() == root.getImage().arrayClass;
    }

    /** Whether the integer converts to a double without loss (like the float primitives require). */
    public static boolean isExactDouble(final long value) {
        return (long) (double) value == value && value != Long.MAX_VALUE;
    }

    /** Whether the one-based index is within the given size. */
    public static boolean isInBounds(final long index, final int size) {
        return Long.compareUnsigned(index - 1, size) < 0;
    }

    /** Whether the element at the one-based index (which is in bounds) of an array of longs is not nil. */
    public static boolean hasLongAt(final ArrayObject array, final long index) {
        return !ArrayObject.isLongNilTag(array.getLong(index - 1));
    }

    /** Whether the element at the one-based index (which is in bounds) of an array of booleans is not nil. */
    public static boolean hasBooleanAt(final ArrayObject array, final long index) {
        return array.getByte(index - 1) != ArrayObject.BOOLEAN_NIL_TAG;
    }

    /** Whether the object is a plain pointers object (guard of the instance variable operations). */
    public static boolean isPointersObject(final Object object) {
        return object instanceof PointersObject;
    }

    public static PointersObject asPointersObject(final Object object) {
        return (PointersObject) object;
    }

    /*
     * Forwarding pointers
     */

    /**
     * Returns the value of the literal variable with the given index if its binding is read-only
     * (see AbstractInterpreterNode#getLiteralVariableOrCreateLiteralNode), otherwise null.
     */
    public static Object readOnlyBindingValueOrNull(final SqueakBytecodeRootNode root, final int index) {
        CompilerAsserts.neverPartOfCompilation();
        final Object literal = root.getCode().getAndResolveLiteral(index);
        if (literal instanceof final AbstractSqueakObjectWithClassAndHash binding && ArrayUtils.containsEqual(READONLY_BINDING_CLASSES, binding.getSqueakClassName())) {
            return AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(SqueakObjectAt0Node.executeUncached(literal, ASSOCIATION.VALUE));
        }
        return null;
    }

    @NonIdempotent
    public static boolean isForwarded(final Object value) {
        return value instanceof final AbstractSqueakObjectWithClassAndHash object && !object.isNotForwarded();
    }

    /** Whether the value is an object that can be forwarded (guard of operations). */
    public static boolean isForwardable(final Object value) {
        return value instanceof AbstractSqueakObjectWithClassAndHash;
    }

    public static Object getArgument(final VirtualFrame frame, final int index) {
        return frame.getArguments()[index];
    }

    /**
     * Follows forwarding pointers without a profile and therefore without any node state, which
     * keeps the interpreter fast. Forwarded objects are rare and deoptimize (like
     * {@link AbstractSqueakObjectWithClassAndHash#resolveForwardingPointer()}), so that compiled
     * code only contains a check and the value keeps its type.
     */
    static Object followForwardedRarely(final Object value) {
        if (value instanceof final AbstractSqueakObjectWithClassAndHash object && !object.isNotForwarded()) {
            CompilerDirectives.transferToInterpreter();
            return object.getForwardingPointer();
        }
        return value;
    }

    private static Object followForwarded(final Object value) {
        if (value instanceof final AbstractSqueakObjectWithClassAndHash object) {
            return object.resolveForwardingPointer();
        } else {
            return value;
        }
    }

    static Object followForwarded(final AbstractSqueakObjectWithClassAndHash object) {
        return object.resolveForwardingPointer();
    }

    static Object followForwarded(final Object value, final Node node, final InlinedConditionProfile profile) {
        if (profile.profile(node, value instanceof AbstractSqueakObjectWithClassAndHash)) {
            return ((AbstractSqueakObjectWithClassAndHash) value).resolveForwardingPointer();
        } else {
            return value;
        }
    }

    /*
     * Sends
     */

    private static Object handleReturnException(final VirtualFrame frame, final AbstractStandardSendReturn returnException) {
        if (returnException.targetIsFrame(frame)) {
            return returnException.getReturnValue();
        } else {
            if (returnException instanceof NonLocalReturn) {
                FrameAccess.terminateRunningDSLFrame(frame);
            }
            throw returnException;
        }
    }

    private static Object sendUncached(final VirtualFrame frame, final NativeObject selector, final Object receiver, final Object[] arguments) {
        try {
            return followForwarded(DispatchIndirectNaryNodeGen.getUncached().execute(frame, false, selector, receiver, arguments));
        } catch (final AbstractStandardSendReturn r) {
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object send0(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final Dispatch0Node dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, ArrayUtils.EMPTY_ARRAY);
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object send1(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final Object arg1, final Dispatch1Node dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, new Object[]{arg1});
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver, arg1), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object send2(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2, final Dispatch2Node dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, new Object[]{arg1, arg2});
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver, arg1, arg2), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object sendN(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final Object[] arguments, final DispatchNaryNode dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, arguments);
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver, arguments), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object sendValue(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final DispatchValueNode dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, ArrayUtils.EMPTY_ARRAY);
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object sendValueWithArg(final VirtualFrame frame, final Node node, final NativeObject selector, final Object receiver, final Object arg1, final DispatchValueWithArgNode dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        if (dispatchNode == null) {
            return sendUncached(frame, selector, receiver, new Object[]{arg1});
        }
        try {
            return followForwarded(dispatchNode.execute(frame, receiver, arg1), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object sendSuper(final VirtualFrame frame, final Node node, final Object receiver, final Object[] arguments, final DispatchSuperNaryNode dispatchNode,
                    final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        try {
            return followForwarded(dispatchNode.execute(frame, receiver, arguments), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }

    static Object sendDirectedSuper(final VirtualFrame frame, final Node node, final ClassObject lookupClass, final Object receiver, final Object[] arguments,
                    final DispatchDirectedSuperNaryNode dispatchNode, final InlinedBranchProfile returnProfile, final InlinedConditionProfile followProfile) {
        try {
            return followForwarded(dispatchNode.execute(frame, lookupClass, receiver, arguments), node, followProfile);
        } catch (final AbstractStandardSendReturn r) {
            returnProfile.enter(node);
            return followForwarded(handleReturnException(frame, r));
        }
    }
}
