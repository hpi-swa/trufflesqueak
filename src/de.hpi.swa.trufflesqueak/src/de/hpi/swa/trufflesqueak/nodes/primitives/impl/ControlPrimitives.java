/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.primitives.impl;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.List;
import java.util.logging.Level;
import javax.management.InstanceNotFoundException;
import javax.management.MBeanException;
import javax.management.MBeanServer;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import javax.management.ReflectionException;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleOptions;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.ReportPolymorphism.Megamorphic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakQuit;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.io.SqueakDisplay;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.LINKED_LIST;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.MUTEX;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS_SCHEDULER;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SEMAPHORE;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.InheritsFromNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectToObjectArrayCopyNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectChangeClassOfToNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.DispatchDirect0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.DispatchIndirect0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.DispatchIndirect0Node.TryPrimitive0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.DispatchDirect1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.DispatchIndirect1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.DispatchIndirect1Node.TryPrimitive1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.DispatchDirect2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.DispatchIndirect2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.DispatchIndirect2Node.TryPrimitive2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.DispatchDirect3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.DispatchIndirect3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.DispatchIndirect3Node.TryPrimitive3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector4Node.DispatchDirect4Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector4Node.DispatchIndirect4Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector4Node.DispatchIndirect4Node.TryPrimitive4Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5Node.DispatchDirect5Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5Node.DispatchIndirect5Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchDirectNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode.CreateFrameArgumentsForIndirectCallNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode.TryPrimitiveNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.LookupClassGuard;
import de.hpi.swa.trufflesqueak.nodes.dispatch.ResolveMethodNode;
import de.hpi.swa.trufflesqueak.nodes.interrupts.CheckForInterruptsNode.CheckForInterruptsFullNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode.AbstractPrimitiveWithFrameNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.nodes.primitives.impl.ControlPrimitivesFactory.PrimLoadInstVarNodeGen;
import de.hpi.swa.trufflesqueak.nodes.process.AddLastLinkToListNode;
import de.hpi.swa.trufflesqueak.nodes.process.GetActiveProcessNode;
import de.hpi.swa.trufflesqueak.nodes.process.RemoveProcessFromListNode;
import de.hpi.swa.trufflesqueak.nodes.process.ResumeProcessNode;
import de.hpi.swa.trufflesqueak.nodes.process.SignalSemaphoreNode;
import de.hpi.swa.trufflesqueak.nodes.process.WakeHighestPriorityNode;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

public final class ControlPrimitives extends AbstractPrimitiveFactoryHolder {
    /* primitiveFail (#19) handled specially. */

    // primitiveBlockCopy / primitiveBlockValue: (#80, #81, #82) no longer needed.

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform0Node extends AbstractPrimitiveWithFrameNode implements Primitive1WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform0Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect0Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform0Cached")
        protected static final Object perform0(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector,
                        @Cached final DispatchIndirect0Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform1Node extends AbstractPrimitiveWithFrameNode implements Primitive2WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform1Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect1Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arg1);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform1Cached")
        protected static final Object perform1(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1,
                        @Cached final DispatchIndirect1Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver, arg1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform2Node extends AbstractPrimitiveWithFrameNode implements Primitive3WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform2Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect2Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arg1, arg2);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform2Cached")
        protected static final Object perform2(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        @Cached final DispatchIndirect2Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver, arg1, arg2);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform3Node extends AbstractPrimitiveWithFrameNode implements Primitive4WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform3Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect3Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arg1, arg2, arg3);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform3Cached")
        protected static final Object perform3(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        @Cached final DispatchIndirect3Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver, arg1, arg2, arg3);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform4Node extends AbstractPrimitiveWithFrameNode implements Primitive5WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform4Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        final Object arg4,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect4Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arg1, arg2, arg3, arg4);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform4Cached")
        protected static final Object perform4(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        final Object arg4,
                        @Cached final DispatchIndirect4Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver, arg1, arg2, arg3, arg4);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 83)
    protected abstract static class PrimPerform5Node extends AbstractPrimitiveWithFrameNode implements Primitive6WithFallback {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object perform5Cached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        final Object arg4, final Object arg5,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard, true)") final DispatchDirect5Node dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
        }

        @SuppressWarnings("unused")
        @Megamorphic
        @Specialization(replaces = "perform5Cached")
        protected static final Object perform5(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final Object arg1, final Object arg2,
                        final Object arg3,
                        final Object arg4, final Object arg5,
                        @Cached final DispatchIndirect5Node dispatchNode) {
            return dispatchNode.execute(frame, true, selector, receiver, arg1, arg2, arg3, arg4, arg5);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 84)
    protected abstract static class PrimPerformWithArguments1Node extends AbstractPrimitiveWithFrameNode implements Primitive1 {
        @Specialization
        @SuppressWarnings("unused")
        protected static final Object failBadArgument(final Object receiver, final Object arg1) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 84)
    protected abstract static class PrimPerformWithArguments2Node extends AbstractPrimitiveWithFrameNode implements Primitive2 {
        @SuppressWarnings("unused")
        @Specialization(guards = {"selector == cachedSelector", "guard.check(receiver)"}, assumptions = "dispatchDirectNode.getAssumptions()", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object performCached(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final ArrayObject argumentsArray,
                        @Bind final Node node,
                        @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedSelector, guard)") final DispatchDirectNaryNode dispatchDirectNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode) {
            final Object[] arguments = getObjectArrayNode.execute(node, argumentsArray);
            return dispatchDirectNode.executeWithCheckedArguments(frame, receiver, arguments);
        }

        @Megamorphic
        @Specialization(replaces = "performCached")
        protected static final Object perform(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final ArrayObject argumentsArray,
                        @Bind final Node node,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        @Cached final DispatchIndirectNaryNode dispatchNode) {
            final Object[] arguments = getObjectArrayNode.execute(node, argumentsArray);
            return dispatchNode.execute(frame, true, selector, receiver, arguments);
        }

        @Fallback
        @SuppressWarnings("unused")
        protected static final Object failBadArgument(final Object receiver, final Object arg1, final Object arg2) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 85)
    protected abstract static class PrimSignalNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization(guards = "isSemaphore(receiver)")
        protected static final Object doSignal(final VirtualFrame frame, final PointersObject receiver,
                        @Cached final SignalSemaphoreNode signalSemaphoreNode) {
            if (signalSemaphoreNode.executeSignal(frame, receiver)) {
                FrameAccess.pushToStack(frame, receiver);
                throw ProcessSwitch.SINGLETON;
            } else {
                return receiver;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 86)
    protected abstract static class PrimWaitNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization
        protected static final PointersObject doWaitExcessSignals(final VirtualFrame frame, final PointersObject receiver,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode pointersReadNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode,
                        @Cached final AddLastLinkToListNode addLastLinkToListNode,
                        @Cached final WakeHighestPriorityNode wakeHighestPriorityNode,
                        @Cached final GetActiveProcessNode getActiveProcessNode) {
            assert isSemaphore(receiver);
            final long excessSignals = pointersReadNode.executeLong(receiver, SEMAPHORE.EXCESS_SIGNALS);
            if (excessSignals > 0) {
                writeNode.execute(receiver, SEMAPHORE.EXCESS_SIGNALS, excessSignals - 1);
                return receiver;
            } else {
                addLastLinkToListNode.execute(getActiveProcessNode.execute(node), receiver);
                wakeHighestPriorityNode.executeWake(frame);
                FrameAccess.pushToStack(frame, receiver);
                throw ProcessSwitch.SINGLETON;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 87)
    protected abstract static class PrimResumeNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization
        protected static final Object doResume(final VirtualFrame frame, final PointersObject receiver,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final ResumeProcessNode resumeProcessNode) {
            if (!(readNode.execute(receiver, PROCESS.SUSPENDED_CONTEXT) instanceof ContextObject)) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            if (resumeProcessNode.executeResume(frame, receiver)) {
                FrameAccess.pushToStack(frame, receiver);
                throw ProcessSwitch.SINGLETON;
            } else {
                return receiver;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 88)
    protected abstract static class PrimSuspendNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {

        @Specialization(guards = "receiver == getActiveProcessNode.execute(node)", limit = "1")
        protected static final Object doSuspendActiveProcess(final VirtualFrame frame, @SuppressWarnings("unused") final PointersObject receiver,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Exclusive @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final WakeHighestPriorityNode wakeHighestPriorityNode) {
            wakeHighestPriorityNode.executeWake(frame);
            /* Leave `nil` as result on stack. */
            FrameAccess.pushToStack(frame, NilObject.SINGLETON);
            throw ProcessSwitch.SINGLETON;
        }

        @Specialization(guards = {"receiver != getActiveProcessNode.execute(node)"}, limit = "1")
        protected static final PointersObject doSuspendOtherProcess(final PointersObject receiver,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Exclusive @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final RemoveProcessFromListNode removeProcessNode,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode) {
            final Object myListOrNil = readNode.execute(receiver, PROCESS.LIST);
            if (!(myListOrNil instanceof final PointersObject myList)) {
                CompilerDirectives.transferToInterpreter();
                assert myListOrNil == NilObject.SINGLETON;
                throw PrimitiveFailed.BAD_RECEIVER;
            }
            removeProcessNode.executeRemove(receiver, myList, readNode, writeNode);
            writeNode.execute(receiver, PROCESS.LIST, NilObject.SINGLETON);
            return myList;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 578)
    protected abstract static class PrimSuspendBackingUpV2Node extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {

        @Specialization(guards = "receiver == getActiveProcessNode.execute(node)", limit = "1")
        protected static final Object doSuspendActiveProcess(final VirtualFrame frame, @SuppressWarnings("unused") final PointersObject receiver,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Exclusive @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final WakeHighestPriorityNode wakeHighestPriorityNode) {
            wakeHighestPriorityNode.executeWake(frame);
            /* Leave `nil` as result on stack. */
            FrameAccess.pushToStack(frame, NilObject.SINGLETON);
            throw ProcessSwitch.SINGLETON;
        }

        @Specialization(guards = {"receiver != getActiveProcessNode.execute(node)"}, limit = "1")
        protected static final Object doSuspendOtherProcess(final PointersObject receiver,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Exclusive @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final RemoveProcessFromListNode removeProcessNode,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final AbstractPointersObjectWriteNode writeNode) {
            final Object myListOrNil = readNode.execute(receiver, PROCESS.LIST);
            final Object myContextOrNil = readNode.execute(receiver, PROCESS.SUSPENDED_CONTEXT);
            if ((myContextOrNil instanceof final ContextObject myContext) && !myContext.isDead() && (myListOrNil instanceof final PointersObject myList)) {
                removeProcessNode.executeRemove(receiver, myList, readNode, writeNode);
                writeNode.execute(receiver, PROCESS.LIST, NilObject.SINGLETON);
                if (myList.getSqueakClass() != getContext(node).getLinkedListClass()) {
                    backupContextToBlockingSendTo(myContext, myList);
                    return NilObject.SINGLETON;
                } else {
                    return myList;
                }
            } else {
                CompilerDirectives.transferToInterpreter();
                if (myContextOrNil instanceof final ContextObject context) {
                    assert !context.isDead() : "Have Context but it is dead: " + context;
                } else {
                    assert myContextOrNil == NilObject.SINGLETON : "Expected ContextObject or Nil, but found unexpected object: " + myContextOrNil;
                }
                assert myListOrNil == NilObject.SINGLETON || (myListOrNil instanceof PointersObject) : "Unexpected object for myList: " + myListOrNil;
                throw PrimitiveFailed.BAD_RECEIVER;
            }
        }

        private static void backupContextToBlockingSendTo(final ContextObject myContext, final PointersObject conditionVariable) {
            final int pc = myContext.getInstructionPointerForBytecodeLoop();
            final int sp = myContext.getStackPointer();
            assert pc > 0 && sp > 0;
            final int theNewPC = myContext.getCodeObject().pcPreviousTo(pc);
            assert theNewPC < pc && pc - theNewPC <= 3;
            myContext.setInstructionPointer(theNewPC);
            final int conditionTempIndex = sp + CONTEXT.RECEIVER - CONTEXT.TEMP_FRAME_START;
            assert myContext.atTemp(conditionTempIndex) == Boolean.valueOf(BooleanObject.FALSE) || myContext.atTemp(conditionTempIndex) == conditionVariable;
            myContext.atTempPut(conditionTempIndex, conditionVariable);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 89)
    protected abstract static class PrimFlushCacheNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final Object doFlush(final Object receiver) {
            final SqueakImageContext image = getContext();
            image.flushMethodCache();
            image.flushNamedPrimitives();
            return receiver;
        }
    }

    protected abstract static class AbstractPrimPerformWithArgumentsInSuperclassNode extends AbstractPrimitiveWithFrameNode {
        protected static final Object performCached(final VirtualFrame frame, final Object receiver, final ArrayObject arguments, final ClassObject lookupClass,
                        final InheritsFromNode inheritsFromNode, final DirectedSuperDispatchNaryPrimNode dispatchNode, final ArrayObjectToObjectArrayCopyNode getObjectArrayNode, final Node node) {
            if (inheritsFromNode.execute(node, receiver, lookupClass)) {
                return dispatchNode.execute(frame, lookupClass, receiver, getObjectArrayNode.execute(node, arguments));
            } else {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
        }

        protected static final Object performGeneric(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final ArrayObject arguments,
                        final ClassObject lookupClass,
                        final InheritsFromNode inheritsFromNode, final ResolveMethodNode methodNode, final ArrayObjectSizeNode sizeNode, final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        final TryPrimitiveNaryNode tryPrimitiveNode, final CreateFrameArgumentsForIndirectCallNaryNode argumentsNode,
                        final IndirectCallNode callNode, final Node node) {
            if (inheritsFromNode.execute(node, receiver, lookupClass)) {
                final Object lookupResult = getContext(node).lookup(lookupClass, selector);
                final CompiledCodeObject method = methodNode.execute(node, getContext(node), sizeNode.execute(node, arguments), true, selector, lookupClass, lookupResult);
                final Object[] argumentArray = getObjectArrayNode.execute(node, arguments);
                final Object result = tryPrimitiveNode.execute(frame, method, receiver, argumentArray);
                if (result != null) {
                    return result;
                } else {
                    final Object[] callArguments = argumentsNode.execute(node, frame, receiver, argumentArray, lookupClass, lookupResult, selector);
                    return callNode.call(method.getCallTarget(), callArguments);
                }
            } else {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
        }
    }

    /**
     * Same as
     * {@link de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchDirectedSuperNaryNode
     * DispatchDirectedSuperNaryNode} but with an additional argument length check.
     */
    protected abstract static class DirectedSuperDispatchNaryPrimNode extends AbstractNode {
        protected final AbstractSqueakObjectWithClassAndHash selector;

        DirectedSuperDispatchNaryPrimNode(final AbstractSqueakObjectWithClassAndHash selector) {
            this.selector = selector;
        }

        protected abstract Object execute(VirtualFrame frame, ClassObject lookupClass, Object receiver, Object[] arguments);

        @Specialization(guards = "lookupClass == cachedLookupClass", assumptions = {"cachedLookupClass.getClassHierarchyAndMethodDictStable()",
                        "dispatchDirectNode.getAssumptions()"}, limit = "3")
        protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final ClassObject lookupClass, final Object receiver, final Object[] arguments,
                        @SuppressWarnings("unused") @Cached("lookupClass") final ClassObject cachedLookupClass,
                        @Cached("create(selector, cachedLookupClass)") final DispatchDirectNaryNode dispatchDirectNode) {
            return dispatchDirectNode.executeWithCheckedArguments(frame, receiver, arguments);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 100)
    /* Object>>#perform:withArguments:inSuperclass: */
    protected abstract static class PrimPerformWithArgumentsInSuperclass4Node extends AbstractPrimPerformWithArgumentsInSuperclassNode implements Primitive3WithFallback {
        @Specialization(guards = "selector == cachedSelector", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object performCached(final VirtualFrame frame, final Object receiver, @SuppressWarnings("unused") final AbstractSqueakObjectWithClassAndHash selector,
                        final ArrayObject arguments,
                        final ClassObject lookupClass,
                        @Bind final Node node,
                        @SuppressWarnings("unused") @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Exclusive @Cached final InheritsFromNode inheritsFromNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        @Cached("create(cachedSelector)") final DirectedSuperDispatchNaryPrimNode dispatchNode) {
            return performCached(frame, receiver, arguments, lookupClass, inheritsFromNode, dispatchNode, getObjectArrayNode, node);
        }

        @Megamorphic
        @Specialization(replaces = "performCached")
        protected static final Object perform(final VirtualFrame frame, final Object receiver, final AbstractSqueakObjectWithClassAndHash selector, final ArrayObject arguments,
                        final ClassObject lookupClass,
                        @Bind final Node node,
                        @Exclusive @Cached final InheritsFromNode inheritsFromNode,
                        @Cached final ResolveMethodNode methodNode,
                        @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        @Cached final TryPrimitiveNaryNode tryPrimitiveNode,
                        @Cached final CreateFrameArgumentsForIndirectCallNaryNode argumentsNode,
                        @Cached final IndirectCallNode callNode) {
            return performGeneric(frame, receiver, selector, arguments, lookupClass, inheritsFromNode, methodNode, sizeNode, getObjectArrayNode, tryPrimitiveNode, argumentsNode, callNode, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 100)
    /* Context>>#object:perform:withArguments:inClass: */
    protected abstract static class PrimPerformWithArgumentsInSuperclass5Node extends AbstractPrimPerformWithArgumentsInSuperclassNode implements Primitive4WithFallback {
        @Specialization(guards = "selector == cachedSelector", limit = "PERFORM_SELECTOR_CACHE_LIMIT")
        protected static final Object performContextCached(final VirtualFrame frame, @SuppressWarnings("unused") final Object receiver, final Object target,
                        @SuppressWarnings("unused") final AbstractSqueakObjectWithClassAndHash selector, final ArrayObject arguments,
                        final ClassObject lookupClass,
                        @Bind final Node node,
                        @SuppressWarnings("unused") @Cached("selector") final AbstractSqueakObjectWithClassAndHash cachedSelector,
                        @Exclusive @Cached final InheritsFromNode inheritsFromNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        @Cached("create(cachedSelector)") final DirectedSuperDispatchNaryPrimNode dispatchNode) {
            return performCached(frame, target, arguments, lookupClass, inheritsFromNode, dispatchNode, getObjectArrayNode, node);
        }

        @Megamorphic
        @Specialization(replaces = "performContextCached")
        protected static final Object performContext(final VirtualFrame frame, @SuppressWarnings("unused") final Object receiver, final Object target,
                        final AbstractSqueakObjectWithClassAndHash selector,
                        final ArrayObject arguments, final ClassObject lookupClass,
                        @Bind final Node node,
                        @Exclusive @Cached final InheritsFromNode inheritsFromNode,
                        @Cached final ResolveMethodNode methodNode,
                        @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode getObjectArrayNode,
                        @Cached final TryPrimitiveNaryNode tryPrimitiveNode,
                        @Cached final CreateFrameArgumentsForIndirectCallNaryNode argumentsNode,
                        @Cached final IndirectCallNode callNode) {
            return performGeneric(frame, target, selector, arguments, lookupClass, inheritsFromNode, methodNode, sizeNode, getObjectArrayNode, tryPrimitiveNode, argumentsNode, callNode, node);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 110)
    protected abstract static class PrimIdentical2Node extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        protected static final boolean doObject(final Object a, final Object b,
                        @Bind final Node node,
                        @Cached final SqueakObjectIdentityNode identityNode) {
            return identityNode.execute(node, a, b);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 110)
    protected abstract static class PrimIdentical3Node extends AbstractPrimitiveNode implements Primitive2 {
        @Specialization
        public static final boolean doObject(@SuppressWarnings("unused") final Object context, final Object a, final Object b,
                        @Bind final Node node,
                        @Cached final SqueakObjectIdentityNode identityNode) {
            return identityNode.execute(node, a, b);
        }
    }

    /*
     * primitiveClass (see Object>>class and Context>>objectClass:).
     */
    @GenerateNodeFactory
    @SqueakPrimitive(indices = 111)
    protected abstract static class PrimClass1Node extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final ClassObject doLong(final long receiver,
                        @Bind final SqueakImageContext image) {
            return classOfLong(image, receiver);
        }

        /**
         * All integers that fit into a long are represented as longs and behave like SmallIntegers.
         * Pharo determines the range of SmallIntegers at startup by checking the class of the
         * results of additions, and parts of the image rely on this range (61 bits). Therefore,
         * answer the LargeInteger classes for integers beyond this range in Pharo images.
         */
        protected static final ClassObject classOfLong(final SqueakImageContext image, final long value) {
            if (image.isPharo() && (value > SqueakImageConstants.SMALL_INTEGER_MAX_VAL || value < SqueakImageConstants.SMALL_INTEGER_MIN_VAL)) {
                return value < 0 ? image.largeNegativeIntegerClass : image.largePositiveIntegerClass;
            } else {
                return image.smallIntegerClass;
            }
        }

        @Specialization(guards = "!isLong(receiver)")
        protected static final ClassObject doClass(final Object receiver,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode) {
            return classNode.executeLookup(node, receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 111)
    protected abstract static class PrimClass2Node extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        protected static final ClassObject doLong(@SuppressWarnings("unused") final Object receiver, final long object,
                        @Bind final SqueakImageContext image) {
            return PrimClass1Node.classOfLong(image, object);
        }

        @Specialization(guards = "!isLong(object)")
        protected static final ClassObject doClass(@SuppressWarnings("unused") final Object receiver, final Object object,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode) {
            return classNode.executeLookup(node, object);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 112)
    protected abstract static class PrimBytesLeftNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doGet(@SuppressWarnings("unused") final Object receiver) {
            return MiscUtils.runtimeFreeMemory();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 113)
    protected abstract static class PrimQuit1Node extends AbstractPrimitiveNode implements Primitive0 {
        @SuppressWarnings("unused")
        @Specialization
        protected final Object doQuit(final Object receiver) {
            throw new SqueakQuit(this, 0);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 113)
    protected abstract static class PrimQuit2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final Object doQuit(@SuppressWarnings("unused") final Object receiver, final long exitStatus) {
            throw new SqueakQuit(this, (int) exitStatus);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 114)
    public abstract static class PrimExitToDebuggerNode extends AbstractPrimitiveNode implements Primitive0 {
        public static final String SELECTOR_NAME = "exitToDebugger";

        @Specialization
        protected static final Object doDebugger(final Object receiver) {
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 115)
    protected abstract static class PrimChangeClassNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "!receiver.isReadOnly()")
        protected static final AbstractSqueakObject doPrimChangeClass(final AbstractSqueakObjectWithClassAndHash receiver, final AbstractSqueakObjectWithClassAndHash argument,
                        @Bind final Node node,
                        @Cached final SqueakObjectChangeClassOfToNode changeClassOfToNode) {
            changeClassOfToNode.execute(node, receiver, argument.getSqueakClass());
            return receiver;
        }

    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 116)
    protected abstract static class PrimFlushCacheByMethodNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected final CompiledCodeObject doFlush(final CompiledCodeObject receiver) {
            receiver.flushCache();
            getContext().flushMethodCacheForMethod(receiver);
            return receiver;
        }
    }

    /** primitiveExternalCall (#117) handled specially in {@link PrimitiveNodeFactory}. */

    protected abstract static class AbstractPrimDoPrimitiveWithArgsNode extends AbstractPrimitiveWithFrameNode {
        protected static final Object primitiveWithArgs(final VirtualFrame frame, final Object receiver, final ArrayObject argumentArray, final DispatchPrimitiveNode dispatchPrimitiveNode,
                        final ArrayObjectToObjectArrayCopyNode toObjectArrayNode, final Node inlineTarget) {
            return dispatchPrimitiveNode.execute(frame, receiver, toObjectArrayNode.execute(inlineTarget, argumentArray));
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final Object primitiveWithArgsSlow(final MaterializedFrame frame, final Object receiver, final long primitiveIndexLong, final ArrayObject argumentArray) {
            final int primitiveIndex = MiscUtils.toIntExact(primitiveIndexLong);
            final int numArgs = ArrayObjectSizeNode.executeUncached(argumentArray);
            final AbstractPrimitiveNode primitiveNode = PrimitiveNodeFactory.getOrCreateIndexed(primitiveIndex, 1 + numArgs);
            if (primitiveNode == null) {
                throw PrimitiveFailed.BAD_NUMBER_OF_ARGUMENTS;
            } else {
                final Object[] a = ArrayObjectToObjectArrayCopyNode.executeUncached(argumentArray);
                return switch (primitiveNode) {
                    case Primitive0 p -> p.execute(frame, receiver);
                    case Primitive1 p -> p.execute(frame, receiver, a[0]);
                    case Primitive2 p -> p.execute(frame, receiver, a[0], a[1]);
                    case Primitive3 p -> p.execute(frame, receiver, a[0], a[1], a[2]);
                    case Primitive4 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3]);
                    case Primitive5 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4]);
                    case Primitive6 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5]);
                    case Primitive7 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
                    case Primitive8 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]);
                    case Primitive9 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8]);
                    case Primitive10 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9]);
                    case Primitive11 p -> p.execute(frame, receiver, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10]);
                    default -> throw CompilerDirectives.shouldNotReachHere("Unexpected value: " + primitiveNode);
                };
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 118)
    protected abstract static class PrimDoPrimitiveWithArgs3Node extends AbstractPrimDoPrimitiveWithArgsNode implements Primitive2WithFallback {
        @Specialization(guards = {"dispatchPrimitiveNode != null", "primitiveIndex == cachedPrimitiveIndex", "numArguments == cachedNumArguments"}, limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, @SuppressWarnings("unused") final long primitiveIndex, final ArrayObject argumentArray,
                        @Bind final Node node,
                        @SuppressWarnings("unused") @Cached("primitiveIndex") final long cachedPrimitiveIndex,
                        @SuppressWarnings("unused") @Cached final ArrayObjectSizeNode sizeNode,
                        @SuppressWarnings("unused") @Bind("sizeNode.execute(node, argumentArray)") final int numArguments,
                        @SuppressWarnings("unused") @Cached("numArguments") final int cachedNumArguments,
                        @Cached(value = "createOrNull(cachedPrimitiveIndex, cachedNumArguments)") final DispatchPrimitiveNode dispatchPrimitiveNode,
                        @Cached final ArrayObjectToObjectArrayCopyNode toObjectArrayNode) {
            return primitiveWithArgs(frame, receiver, argumentArray, dispatchPrimitiveNode, toObjectArrayNode, node);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doUncached(final VirtualFrame frame, final Object receiver, final long primitiveIndex, final ArrayObject argumentArray) {
            return primitiveWithArgsSlow(frame.materialize(), receiver, primitiveIndex, argumentArray);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 118)
    protected abstract static class PrimDoPrimitiveWithArgs4Node extends AbstractPrimDoPrimitiveWithArgsNode implements Primitive3WithFallback {
        @Specialization(guards = {"dispatchPrimitiveNode != null", "primitiveIndex == cachedPrimitiveIndex", "numArguments == cachedNumArguments"}, limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doPrimitiveWithArgsContextCached(final VirtualFrame frame, @SuppressWarnings("unused") final Object context, final Object receiver,
                        @SuppressWarnings("unused") final long primitiveIndex, final ArrayObject argumentArray,
                        @Bind final Node node,
                        @SuppressWarnings("unused") @Cached("primitiveIndex") final long cachedPrimitiveIndex,
                        @SuppressWarnings("unused") @Cached final ArrayObjectSizeNode sizeNode,
                        @SuppressWarnings("unused") @Bind("sizeNode.execute(node, argumentArray)") final int numArguments,
                        @SuppressWarnings("unused") @Cached("numArguments") final int cachedNumArguments,
                        @Cached(value = "createOrNull(cachedPrimitiveIndex, cachedNumArguments)") final DispatchPrimitiveNode dispatchPrimitiveNode,
                        @Cached final ArrayObjectToObjectArrayCopyNode toObjectArrayNode) {
            return primitiveWithArgs(frame, receiver, argumentArray, dispatchPrimitiveNode, toObjectArrayNode, node);
        }

        @Megamorphic
        @Specialization(replaces = "doPrimitiveWithArgsContextCached")
        protected static final Object doPrimitiveWithArgsContext(final VirtualFrame frame, @SuppressWarnings("unused") final Object context, final Object receiver,
                        final long primitiveIndex, final ArrayObject argumentArray) {
            return primitiveWithArgsSlow(frame.materialize(), receiver, primitiveIndex, argumentArray);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 119)
    protected abstract static class PrimFlushCacheBySelectorNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected final AbstractSqueakObjectWithClassAndHash doFlush(final AbstractSqueakObjectWithClassAndHash receiver) {
            getContext().flushCachesForSelector(receiver);
            return receiver;
        }
    }

    private static final class GCHelper {
        private static final MBeanServer SERVER = TruffleOptions.AOT ? null : ManagementFactory.getPlatformMBeanServer();
        private static final String OPERATION_NAME = "gcRun";
        private static final Object[] PARAMS = {null};
        private static final String[] SIGNATURE = {String[].class.getName()};
        private static final ObjectName OBJECT_NAME;

        static {
            if (TruffleOptions.AOT) {
                OBJECT_NAME = null;
            } else {
                try {
                    OBJECT_NAME = new ObjectName("com.sun.management:type=DiagnosticCommand");
                } catch (final MalformedObjectNameException e) {
                    throw SqueakException.create(e);
                }
            }
        }

        @TruffleBoundary
        static Object doGC(final SqueakImageContext image, final boolean isFull) {
            // Eliminate forwarding pointers and dead objects in stack frames.
            image.objectGraphUtils.flushDeadReferences();

            if (TruffleOptions.AOT || !isFull) {
                /* System.gc() triggers full GC by default in SVM (see https://git.io/JvY7g). */
                MiscUtils.systemGC();
            } else {
                forceFullGC();
            }

            final boolean hasPendingFinalizations = LogUtils.GC_IS_LOGGABLE_FINE ? hasPendingFinalizationsWithLogging(image) : hasPendingFinalizations(image);
            final boolean hasPendingEphemerons = image.containsEphemerons && image.objectGraphUtils.checkEphemerons();
            if (hasPendingFinalizations || hasPendingEphemerons) {
                image.interrupt.setPendingFinalizations();
            }
            return MiscUtils.runtimeFreeMemory();
        }

        /**
         * {@link System#gc()} does not force a GC, but the DiagnosticCommand "gcRun" does.
         */
        @TruffleBoundary
        private static void forceFullGC() {
            try {
                SERVER.invoke(OBJECT_NAME, OPERATION_NAME, PARAMS, SIGNATURE);
            } catch (InstanceNotFoundException | ReflectionException | MBeanException e) {
                LogUtils.MAIN.warning("Invoking gcRun failed: " + e);
            }
        }

        @TruffleBoundary
        private static boolean hasPendingFinalizations(final SqueakImageContext image) {
            return image.weakPointersQueue.poll() != null;
        }

        @TruffleBoundary
        private static boolean hasPendingFinalizationsWithLogging(final SqueakImageContext image) {
            final ReferenceQueue<AbstractSqueakObject> queue = image.weakPointersQueue;
            Reference<?> element = queue.poll();
            int count = 0;
            while (element != null) {
                count++;
                element = queue.poll();
            }
            LogUtils.GC.log(Level.FINE, "Number of garbage collected WeakPointersObjects: {0}", count);
            return count > 0;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 130)
    protected abstract static class PrimFullGCNode extends AbstractPrimitiveWithFrameNode implements Primitive0 {
        @Specialization
        protected static final Object doGC(final VirtualFrame frame, @SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image,
                        @Cached final CheckForInterruptsFullNode interruptNode) {
            final Object result = GCHelper.doGC(image, true);
            try {
                interruptNode.execute(frame);
            } catch (final ProcessSwitch ps) {
                FrameAccess.pushToStack(frame, result);
                throw ps;
            }
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 131)
    protected abstract static class PrimIncrementalGCNode extends AbstractPrimitiveWithFrameNode implements Primitive0 {
        @Specialization
        protected static final Object doGC(final VirtualFrame frame, @SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image,
                        @Cached final CheckForInterruptsFullNode interruptNode) {
            final Object result = GCHelper.doGC(image, false);
            try {
                interruptNode.execute(frame);
            } catch (final ProcessSwitch ps) {
                FrameAccess.pushToStack(frame, result);
                throw ps;
            }
            return result;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 160)
    protected abstract static class PrimAdoptInstanceNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        /**
         * Floats are not represented as words objects, so that a float that adopts a words class
         * must be replaced with a words object (e.g., to detect the endianness in Pharo).
         */
        @Specialization(guards = {"!argument.isReadOnly()", "receiver.isWords()", "receiver.getBasicInstanceSize() == 0"})
        @TruffleBoundary
        protected static final ClassObject doPrimAdoptFloat(final ClassObject receiver, final FloatObject argument,
                        @Bind final SqueakImageContext image) {
            /* Words are in memory order, the least significant word comes first on little-endian platforms. */
            final boolean isLittleEndian = java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.LITTLE_ENDIAN;
            final int high = (int) argument.getHigh();
            final int low = (int) argument.getLow();
            final NativeObject words = NativeObject.newNativeInts(receiver, isLittleEndian ? new int[]{low, high} : new int[]{high, low});
            image.objectGraphUtils.pointersBecomeOneWay(new Object[]{argument}, new Object[]{words}, true);
            return receiver;
        }

        @Specialization(guards = "!argument.isReadOnly()")
        protected static final ClassObject doPrimAdoptInstance(final ClassObject receiver, final AbstractSqueakObjectWithClassAndHash argument,
                        @Bind final Node node,
                        @Cached final SqueakObjectChangeClassOfToNode changeClassOfToNode) {
            changeClassOfToNode.execute(node, argument, receiver);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 167)
    protected abstract static class PrimYieldNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization
        protected static final Object doYield(final VirtualFrame frame, final PointersObject scheduler,
                        @Bind final Node node,
                        @Cached final ArrayObjectReadNode arrayReadNode,
                        @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final AbstractPointersObjectReadNode pointersReadNode,
                        @Cached final AddLastLinkToListNode addLastLinkToListNode,
                        @Cached final WakeHighestPriorityNode wakeHighestPriorityNode) {
            final PointersObject activeProcess = getActiveProcessNode.execute(node);
            final long priority = pointersReadNode.executeLong(activeProcess, PROCESS.PRIORITY);
            final ArrayObject processLists = pointersReadNode.executeArray(scheduler, PROCESS_SCHEDULER.PROCESS_LISTS);
            final PointersObject processList = (PointersObject) arrayReadNode.execute(node, processLists, priority - 1);
            if (processList.isEmptyList(pointersReadNode)) {
                return NilObject.SINGLETON;
            }
            addLastLinkToListNode.execute(activeProcess, processList);
            wakeHighestPriorityNode.executeWake(frame);
            FrameAccess.pushToStack(frame, NilObject.SINGLETON);
            throw ProcessSwitch.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 169)
    protected abstract static class PrimNotIdenticalNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        public static final boolean doObject(final Object a, final Object b,
                        @Bind final Node node,
                        @Cached final SqueakObjectIdentityNode identityNode) {
            return !identityNode.execute(node, a, b);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 185)
    protected abstract static class PrimExitCriticalSectionNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization
        protected static final PointersObject doExit(final VirtualFrame frame, final PointersObject mutex,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final ExitCriticalSectionNode exitCriticalSectionNode) {
            return exitCriticalSectionNode.execute(frame, node, mutex, readNode.execute(mutex, LINKED_LIST.FIRST_LINK));
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class ExitCriticalSectionNode extends AbstractNode {
            protected abstract PointersObject execute(VirtualFrame frame, Node node, PointersObject mutex, Object firstLink);

            @Specialization
            protected static final PointersObject doExitEmpty(final PointersObject mutex, @SuppressWarnings("unused") final NilObject firstLink,
                            @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode) {
                writeNode.executeNil(mutex, MUTEX.OWNER);
                return mutex;
            }

            @Fallback
            protected static final PointersObject doExitNonEmpty(final VirtualFrame frame, final PointersObject mutex, @SuppressWarnings("unused") final Object firstLink,
                            @Cached final AbstractPointersObjectReadNode readNode,
                            @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode,
                            @Cached final ResumeProcessNode resumeProcessNode) {
                final PointersObject owningProcess = mutex.removeFirstLinkOfList(readNode, writeNode);
                writeNode.execute(mutex, MUTEX.OWNER, owningProcess);
                if (resumeProcessNode.executeResume(frame, owningProcess)) {
                    FrameAccess.pushToStack(frame, mutex);
                    throw ProcessSwitch.SINGLETON;
                } else {
                    return mutex;
                }
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 186)
    protected abstract static class PrimEnterCriticalSection1Node extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {
        @Specialization
        protected static final Object doEnter(final VirtualFrame frame, final PointersObject mutex,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final EnterCriticalSectionNode enterCriticalSectionNode,
                        @Cached final GetActiveProcessNode getActiveProcessNode) {
            return enterCriticalSectionNode.execute(frame, node, mutex, readNode.execute(mutex, MUTEX.OWNER), getActiveProcessNode.execute(node));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 186)
    protected abstract static class PrimEnterCriticalSection2Node extends AbstractPrimitiveWithFrameNode implements Primitive1WithFallback {
        @Specialization
        protected static final Object doEnter(final VirtualFrame frame, final PointersObject mutex, final PointersObject effectiveProcess,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final EnterCriticalSectionNode enterCriticalSectionNode) {
            return enterCriticalSectionNode.execute(frame, node, mutex, readNode.execute(mutex, MUTEX.OWNER), effectiveProcess);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    protected abstract static class EnterCriticalSectionNode extends AbstractNode {
        protected abstract Object execute(VirtualFrame frame, Node node, PointersObject mutex, Object mutexOwner, PointersObject effectiveProcess);

        @Specialization
        protected static final boolean doEnterNilOwner(final PointersObject mutex, @SuppressWarnings("unused") final NilObject mutexOwner, final PointersObject effectiveProcess,
                        @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(mutex, MUTEX.OWNER, effectiveProcess);
            return BooleanObject.FALSE;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "mutexOwner == effectiveProcess")
        protected static final boolean doEnterActiveProcessOwner(final PointersObject mutex, final PointersObject mutexOwner, final PointersObject effectiveProcess) {
            return BooleanObject.TRUE;
        }

        @Fallback
        protected static final Object doEnter(final VirtualFrame frame, final PointersObject mutex, @SuppressWarnings("unused") final Object mutexOwner,
                        final PointersObject effectiveProcess,
                        @Cached final AddLastLinkToListNode addLastLinkToListNode,
                        @Cached final WakeHighestPriorityNode wakeHighestPriorityNode) {
            addLastLinkToListNode.execute(effectiveProcess, mutex);
            wakeHighestPriorityNode.executeWake(frame);
            /* Leave `false` as result on stack. */
            FrameAccess.pushToStack(frame, BooleanObject.FALSE);
            throw ProcessSwitch.SINGLETON;
        }
    }

    @ImportStatic(MUTEX.class)
    @GenerateNodeFactory
    @SqueakPrimitive(indices = 187)
    protected abstract static class PrimTestAndSetOwnershipOfCriticalSectionNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected static final Object doTestAndSet(final PointersObject rcvrMutex,
                        @Bind final Node node,
                        @Cached final GetActiveProcessNode getActiveProcessNode,
                        @Cached final AbstractPointersObjectReadNode readNode,
                        @Cached final TestAndSetOwnershipOfCriticalSectionNode testAndSetOwnershipOfCriticalSectionNode) {
            return testAndSetOwnershipOfCriticalSectionNode.execute(node, rcvrMutex, readNode.execute(rcvrMutex, MUTEX.OWNER), getActiveProcessNode.execute(node));
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class TestAndSetOwnershipOfCriticalSectionNode extends AbstractNode {
            protected abstract Object execute(Node node, PointersObject mutex, Object mutexOwner, PointersObject activeProcess);

            @Specialization
            protected static final boolean doNilOwner(final PointersObject mutex, final NilObject owner, final PointersObject activeProcess,
                            @Cached final AbstractPointersObjectWriteNode writeNode) {
                return EnterCriticalSectionNode.doEnterNilOwner(mutex, owner, activeProcess, writeNode);
            }

            @SuppressWarnings("unused")
            @Specialization(guards = {"owner == activeProcess"})
            protected static final boolean doOwnerIsActiveProcess(final PointersObject mutex, final PointersObject owner, final PointersObject activeProcess) {
                return BooleanObject.TRUE;
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final Object doFallback(final PointersObject rcvrMutex, final Object owner, final PointersObject activeProcess) {
                return NilObject.SINGLETON;
            }
        }
    }

    protected abstract static class AbstractPrimExecuteMethodNode extends AbstractPrimitiveWithFrameNode {
        protected static final CompiledCodeObject checkNumArguments(final CompiledCodeObject method, final int numArguments) {
            if (method.getNumArgs() != numArguments) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.BAD_NUMBER_OF_ARGUMENTS;
            }
            return method;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 188)
    protected abstract static class PrimExecuteMethodArgsArray3Node extends AbstractPrimExecuteMethodNode implements Primitive2WithFallback {
        /** Deprecated since Kernel-eem.1204. Kept for backward compatibility. */
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final ArrayObject argArray,
                        @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Bind final Node node,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode arrayNode,
                        @Cached("create(cachedMethod, guard)") final DispatchDirectNaryNode dispatchNode) {
            return dispatchNode.executeWithCheckedArguments(frame, receiver, arrayNode.execute(node, argArray));
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final ArrayObject argArray, final CompiledCodeObject method,
                        @Bind final Node node,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode arrayNode,
                        @Cached final TryPrimitiveNaryNode tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            final Object[] arguments = arrayNode.execute(node, argArray);
            checkNumArguments(method, arguments.length);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver, arguments);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver, arguments));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 188)
    protected abstract static class PrimExecuteMethodArgsArray4Node extends AbstractPrimExecuteMethodNode implements Primitive3WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final Object mirror, final Object receiver, final ArrayObject argArray,
                        @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Bind final Node node,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode arrayNode,
                        @Cached("create(cachedMethod, guard)") final DispatchDirectNaryNode dispatchNode) {
            return dispatchNode.executeWithCheckedArguments(frame, receiver, arrayNode.execute(node, argArray));
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, @SuppressWarnings("unused") final Object mirror, final Object receiver, final ArrayObject argArray,
                        final CompiledCodeObject method,
                        @Bind final Node node,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode arrayNode,
                        @Cached final TryPrimitiveNaryNode tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            return PrimExecuteMethodArgsArray3Node.doExecute(frame, receiver, argArray, method, node, arrayNode, tryPrimitiveNode, callNode);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 189)
    protected abstract static class PrimExecuteMethod2Node extends AbstractPrimExecuteMethodNode implements Primitive1WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("checkNumArguments(method, 0)") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedMethod, guard)") final DispatchDirect0Node dispatchNode) {
            return dispatchNode.execute(frame, receiver);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final CompiledCodeObject method,
                        @Cached final TryPrimitive0Node tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            checkNumArguments(method, 0);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 189)
    protected abstract static class PrimExecuteMethod3Node extends AbstractPrimExecuteMethodNode implements Primitive2WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final Object arg1, @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("checkNumArguments(method, 1)") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedMethod, guard)") final DispatchDirect1Node dispatchNode) {
            return dispatchNode.execute(frame, receiver, arg1);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final Object arg1, final CompiledCodeObject method,
                        @Cached final TryPrimitive1Node tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            checkNumArguments(method, 1);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver, arg1);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver, arg1));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 189)
    protected abstract static class PrimExecuteMethod4Node extends AbstractPrimExecuteMethodNode implements Primitive3WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("checkNumArguments(method, 2)") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedMethod, guard)") final DispatchDirect2Node dispatchNode) {
            return dispatchNode.execute(frame, receiver, arg1, arg2);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final CompiledCodeObject method,
                        @Cached final TryPrimitive2Node tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            checkNumArguments(method, 2);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver, arg1, arg2);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver, arg1, arg2));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 189)
    protected abstract static class PrimExecuteMethod5Node extends AbstractPrimExecuteMethodNode implements Primitive4WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                        @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("checkNumArguments(method, 3)") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedMethod, guard)") final DispatchDirect3Node dispatchNode) {
            return dispatchNode.execute(frame, receiver, arg1, arg2, arg3);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final CompiledCodeObject method,
                        @Cached final TryPrimitive3Node tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            checkNumArguments(method, 3);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver, arg1, arg2, arg3);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver, arg1, arg2, arg3));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 189)
    protected abstract static class PrimExecuteMethod6Node extends AbstractPrimExecuteMethodNode implements Primitive5WithFallback {
        @Specialization(guards = {"method == cachedMethod", "guard.check(receiver)"}, assumptions = "dispatchNode.getAssumptions()", limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        @SuppressWarnings("unused") final CompiledCodeObject method,
                        @SuppressWarnings("unused") @Cached("checkNumArguments(method, 4)") final CompiledCodeObject cachedMethod,
                        @SuppressWarnings("unused") @Cached("create(receiver)") final LookupClassGuard guard,
                        @Cached("create(cachedMethod, guard)") final DispatchDirect4Node dispatchNode) {
            return dispatchNode.execute(frame, receiver, arg1, arg2, arg3, arg4);
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doExecute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        final CompiledCodeObject method,
                        @Cached final TryPrimitive4Node tryPrimitiveNode,
                        @Cached final IndirectCallNode callNode) {
            checkNumArguments(method, 4);
            final Object result = tryPrimitiveNode.execute(frame, method, receiver, arg1, arg2, arg3, arg4);
            if (result != null) {
                return result;
            } else {
                return callNode.call(method.getCallTarget(), FrameAccess.newWith(frame, null, receiver, arg1, arg2, arg3, arg4));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 218)
    protected abstract static class PrimDoNamedPrimitiveWithArgsNode extends AbstractPrimitiveWithFrameNode implements Primitive3WithFallback {
        @Specialization(guards = {"dispatchPrimitiveNode != null", "methodObject == cachedMethodObject"}, limit = "EXECUTE_METHOD_CACHE_LIMIT")
        protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final Object context,
                        @SuppressWarnings("unused") final CompiledCodeObject methodObject, final Object target, final ArrayObject argumentArray,
                        @Bind final Node node,
                        @Cached("methodObject") final CompiledCodeObject cachedMethodObject,
                        @SuppressWarnings("unused") @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                        @Bind("sizeNode.execute(node, argumentArray)") final int numArguments,
                        @Cached(value = "createOrNull(cachedMethodObject)") final DispatchPrimitiveNode dispatchPrimitiveNode,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode toObjectArrayNode) {
            if (numArguments != cachedMethodObject.getNumArgs()) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.BAD_NUMBER_OF_ARGUMENTS;
            }
            return dispatchPrimitiveNode.execute(frame, target, toObjectArrayNode.execute(node, argumentArray));
        }

        @Megamorphic
        @Specialization(replaces = "doCached")
        protected static final Object doGeneric(final VirtualFrame frame, @SuppressWarnings("unused") final Object context, final CompiledCodeObject methodObject,
                        final Object target, final ArrayObject argumentArray,
                        @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile needsFrameProfile,
                        @Exclusive @Cached final ArrayObjectToObjectArrayCopyNode toObjectArrayNode) {
            final DispatchPrimitiveNode dispatchPrimitiveNode = methodObject.getPrimitiveNodeOrNull();
            if (dispatchPrimitiveNode == null) {
                CompilerDirectives.transferToInterpreter();
                throw PrimitiveFailed.GENERIC_ERROR;
            } else {
                final int arraySize = sizeNode.execute(node, argumentArray);
                if (arraySize != methodObject.getNumArgs()) {
                    CompilerDirectives.transferToInterpreter();
                    throw PrimitiveFailed.BAD_NUMBER_OF_ARGUMENTS;
                }
                final MaterializedFrame frameOrNull = needsFrameProfile.profile(node, dispatchPrimitiveNode.needsFrame()) ? frame.materialize() : null;
                final Object[] arguments = toObjectArrayNode.execute(node, argumentArray);
                return tryPrimitive(dispatchPrimitiveNode, frameOrNull, target, arguments);
            }
        }

        @TruffleBoundary
        private static Object tryPrimitive(final DispatchPrimitiveNode primitiveNode, final MaterializedFrame frame, final Object receiver, final Object[] arguments) {
            return primitiveNode.execute(frame, receiver, arguments);
        }
    }

    /**
     * Because this primitive is called within a loop that contains a message send, interrupts are
     * not checked on the backwards jump to the loop head. Here, we perform the check to make sure
     * that interrupts are processed.
     * <p>
     * In OSVM, this primitive returns immediately if there are pending interrupts. Also, it waits
     * until the minimum of the duration given by the argument and the time left on the current
     * Delay. If it does wait, the wait terminates early when an interrupt event is received.
     * <p>
     * Here, we emulate this behavior by checking for interrupts before the park. By registering the
     * current thread, newly arriving interrupts will force the park to exit early, allowing the
     * next iteration of the Smalltalk idle loop to catch them.
     */
    @GenerateNodeFactory
    @SqueakPrimitive(indices = 230)
    protected abstract static class PrimRelinquishProcessorNode extends AbstractPrimitiveWithFrameNode implements Primitive1WithFallback {
        @Specialization
        protected static final Object doRelinquish(final VirtualFrame frame, final Object receiver, final long timeMicroseconds,
                        @Bind final SqueakImageContext image,
                        @Cached final CheckForInterruptsFullNode interruptNode) {
            try {
                // Register this thread to be notified if an interrupt occurs.
                image.interrupt.setVMThread(Thread.currentThread());

                // Check for interrupts enqueued before primitive send.
                try {
                    interruptNode.execute(frame);
                } catch (final ProcessSwitch ps) {
                    FrameAccess.pushToStack(frame, receiver);
                    throw ps;
                }

                // Sleep for duration or until interrupt, whichever comes first.
                MiscUtils.parkNanos(timeMicroseconds * 1000);
            } finally {
                // Unregister this thread.
                image.interrupt.setVMThread(null);
            }
            // If an interrupt terminates the park, it will be handled on the next idle loop.
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 231)
    protected abstract static class PrimForceDisplayUpdateNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doForceUpdate(final Object receiver) {
            return receiver; // Do nothing.
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 233)
    protected abstract static class PrimSetFullScreenNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final Object doFullScreen(final Object receiver, final boolean enable) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                display.setFullscreen(enable);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 256)
    protected abstract static class PrimQuickReturnSelfNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doReturn(final Object receiver) {
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 257)
    protected abstract static class PrimQuickReturnTrueNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final boolean doReturn(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.TRUE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 258)
    protected abstract static class PrimQuickReturnFalseNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final boolean doReturn(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.FALSE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 259)
    protected abstract static class PrimQuickReturnNilNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final NilObject doReturn(@SuppressWarnings("unused") final Object receiver) {
            return NilObject.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 260)
    protected abstract static class PrimQuickReturnMinusOneNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doReturn(@SuppressWarnings("unused") final Object receiver) {
            return -1L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 261)
    protected abstract static class PrimQuickReturnZeroNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doReturn(@SuppressWarnings("unused") final Object receiver) {
            return 0L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 262)
    protected abstract static class PrimQuickReturnOneNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doReturn(@SuppressWarnings("unused") final Object receiver) {
            return 1L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 263)
    protected abstract static class PrimQuickReturnTwoNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doReturn(@SuppressWarnings("unused") final Object receiver) {
            return 2L;
        }
    }

    public abstract static class PrimLoadInstVarNode extends AbstractPrimitiveNode implements Primitive0 {
        private final long variableIndex;

        protected PrimLoadInstVarNode(final long variableIndex) {
            this.variableIndex = variableIndex;
        }

        public static PrimLoadInstVarNode create(final long variableIndex) {
            return PrimLoadInstVarNodeGen.create(variableIndex);
        }

        @Specialization
        protected final Object doReceiverVariable(final Object receiver,
                        @Bind final Node node,
                        @Cached final SqueakObjectAt0Node at0Node) {
            return at0Node.execute(node, receiver, variableIndex);
        }
    }

    @Override
    public List<NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return ControlPrimitivesFactory.getFactories();
    }
}
