/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.LookupMethodNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5Node.DispatchIndirect5Node.DispatchResolved5Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5NodeFactory.DispatchDirectPrimitiveFallback5NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5NodeFactory.DispatchIndirect5NodeGen.DispatchResolved5NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

public final class DispatchSelector5Node extends AbstractDispatchSelectorNode {
    public static final class Dispatch5Node extends AbstractSendNode {
        @Child private DispatchResolved5Node megamorphicCallNode;

        private Dispatch5Node(final NativeObject selector, final boolean canPrimFail) {
            super(selector, canPrimFail);
        }

        @NeverDefault
        public static Dispatch5Node create(final NativeObject selector) {
            return new Dispatch5Node(selector, false);
        }

        /** Creates a node for perform primitives, which fail if the number of arguments is wrong. */
        @NeverDefault
        public static Dispatch5Node createForPerform(final NativeObject selector) {
            return new Dispatch5Node(selector, true);
        }

        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            if (CompilerDirectives.inInterpreter()) {
                final AbstractDispatchDirectNode node = findDirectNodeInInterpreter(receiver);
                if (node != null) {
                    return ((DispatchDirect5Node) node).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
                } else {
                    return executeSlowPath(frame, receiver, arg1, arg2, arg3, arg4, arg5, false);
                }
            } else {
                return executeCompiled(frame, receiver, arg1, arg2, arg3, arg4, arg5);
            }
        }

        /*
         * The loops over the direct dispatch nodes are part of the same method as the calls, so
         * that the nodes are constants during partial evaluation.
         */
        @ExplodeLoop
        private Object executeCompiled(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            final AbstractDispatchDirectNode[] nodes = directNodes;
            if (!megamorphicLookup) {
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (node.matchesClass(receiver)) {
                        return ((DispatchDirect5Node) node).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
                    }
                }
            } else {
                /* No class guards here: all receiver classes cost the same. */
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (lookupResult == node.getTargetKey()) {
                        if (node.isTargetValid()) {
                            return ((DispatchDirect5Node) node).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
                        }
                        break; // outdated, there is no other node for this target
                    }
                }
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, arg3, arg4, arg5, receiverClass, lookupResult);
                }
            }
            CompilerDirectives.transferToInterpreterAndInvalidate();
            return executeSlowPath(frame, receiver, arg1, arg2, arg3, arg4, arg5, true);
        }

        @HostCompilerDirectives.InliningCutoff
        private Object executeSlowPath(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5,
                        final boolean fromCompiledCode) {
            if (megamorphicLookup) {
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, arg3, arg4, arg5, receiverClass, lookupResult);
                }
            }
            final AbstractDispatchDirectNode node = specialize(receiver, fromCompiledCode);
            if (node != null) {
                return ((DispatchDirect5Node) node).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
            } else {
                final ClassObject receiverClass = lookupClass(receiver);
                return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, arg3, arg4, arg5, receiverClass, lookupMethod(receiverClass));
            }
        }

        @Override
        protected int getNumArgs() {
            return 5;
        }

        @Override
        protected AbstractDispatchDirectNode createDirectNode(final Assumption[] assumptions, final DispatchTarget target) {
            return DispatchDirect5Node.create(assumptions, selector, target);
        }

        @Override
        protected void createMegamorphicCallNode() {
            megamorphicCallNode = insert(DispatchResolved5NodeGen.create());
        }
    }

    public abstract static class DispatchDirect5Node extends AbstractDispatchDirectNode {
        DispatchDirect5Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        public abstract Object execute(VirtualFrame frame, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5);

        @NeverDefault
        public static final DispatchDirect5Node create(final NativeObject selector, final LookupClassGuard guard, final boolean canPrimFail) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            return create(selector, receiverClass, canPrimFail);
        }

        /** Creates a node that calls the given method, independent of any lookup. */
        @NeverDefault
        public static final DispatchDirect5Node createForMethod(final CompiledCodeObject method) {
            return create(new Assumption[]{method.getCallTargetStable()}, method);
        }

        @NeverDefault
        public static final DispatchDirect5Node create(final NativeObject selector, final ClassObject lookupClass, final boolean canPrimFail) {
            final Object lookupResult = lookupClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, lookupClass, lookupResult, 5, canPrimFail);
            return create(DispatchUtils.createAssumptions(lookupClass, lookupResult, selector, target), selector, target);
        }

        static final DispatchDirect5Node create(final Assumption[] assumptions, final NativeObject selector, final DispatchTarget target) {
            return switch (target.kind()) {
                case METHOD -> create(assumptions, target.method());
                case BAD_ARGUMENTS -> new DispatchDirectPrimitiveBadArguments5Node(assumptions);
                case MESSAGE_FALLBACK -> new DispatchDirectMessageFallback5Node(assumptions, selector, target.method(), target.lookupClasses());
                case SHORTCUT_FALLBACK, UNRESOLVED_FALLBACK -> throw SqueakException.create("DNU shortcuts are not supported for 5 arguments");
                case OBJECT_AS_METHOD -> new DispatchDirectObjectAsMethod5Node(assumptions, selector, target.method(), target.targetObject());
                case OBJECT_AS_METHOD_FALLBACK -> new DispatchDirectObjectAsMethodFallback5Node(assumptions, selector, target.targetObject());
            };
        }

        private static DispatchDirect5Node create(final Assumption[] assumptions, final CompiledCodeObject method) {
            assert checkArgumentCount(method, 5);
            if (method.hasPrimitive()) {
                final AbstractPrimitiveNode primitiveNode = PrimitiveNodeFactory.getOrCreateIndexedOrNamed(method);
                if (primitiveNode instanceof final Primitive5 primitive5) {
                    return new DispatchDirectPrimitive5Node(assumptions, method, primitive5);
                }
                DispatchUtils.logMissingPrimitive(primitiveNode, method);
            }
            return new DispatchDirectMethod5Node(assumptions, method);
        }
    }

    static final class DispatchDirectPrimitive5Node extends DispatchDirect5Node {
        @Child private Primitive5 primitiveNode;
        @Child private DispatchDirectPrimitiveFallback5Node dispatchFallbackNode;

        DispatchDirectPrimitive5Node(final Assumption[] assumptions, final CompiledCodeObject method, final Primitive5 primitiveNode) {
            super(assumptions);
            this.primitiveNode = primitiveNode;
            dispatchFallbackNode = DispatchDirectPrimitiveFallback5NodeGen.create(method);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            try {
                return primitiveNode.execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
            } catch (final PrimitiveFailed pf) {
                DispatchUtils.logPrimitiveFailed(primitiveNode);
                return dispatchFallbackNode.execute(frame, receiver, arg1, arg2, arg3, arg4, arg5, pf);
            }
        }
    }

    static final class DispatchDirectPrimitiveBadArguments5Node extends DispatchDirect5Node {
        DispatchDirectPrimitiveBadArguments5Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            throw PrimitiveFailed.throwBadNumberOfArgumentsInInterpreter();
        }
    }

    abstract static class DispatchDirectPrimitiveFallback5Node extends AbstractNode {
        protected final CompiledCodeObject method;

        DispatchDirectPrimitiveFallback5Node(final CompiledCodeObject method) {
            this.method = method;
        }

        protected abstract Object execute(VirtualFrame frame, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5, PrimitiveFailed pf);

        @Specialization
        protected static final Object doFallback(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5,
                        final PrimitiveFailed pf,
                        @Bind final Node node,
                        @Cached("create(method)") final HandlePrimitiveFailedNode handlePrimitiveFailedNode,
                        @Cached("create(method.getCallTarget())") final DirectCallNode callNode) {
            handlePrimitiveFailedNode.execute(node, pf);
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arg1, arg2, arg3, arg4, arg5));
        }
    }

    static final class DispatchDirectMethod5Node extends DispatchDirect5Node {
        @Child private DirectCallNode callNode;

        DispatchDirectMethod5Node(final Assumption[] assumptions, final CompiledCodeObject method) {
            super(assumptions);
            callNode = DirectCallNode.create(method.getCallTarget());
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arg1, arg2, arg3, arg4, arg5));
        }
    }

    static final class DispatchDirectMessageFallback5Node extends DispatchDirect5Node {
        private final NativeObject selector;
        @CompilationFinal(dimensions = 1) private final ClassObject[] lookupClasses;
        @Child private DirectCallNode callNode;
        @Child private CreateMessageNode createMessageNode = CreateMessageNodeGen.create();

        DispatchDirectMessageFallback5Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject fallbackMethod, final ClassObject[] lookupClasses) {
            super(assumptions);
            this.selector = selector;
            this.lookupClasses = lookupClasses;
            callNode = DirectCallNode.create(fallbackMethod.getCallTarget());
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            final PointersObject message = createMessageNode.executeExploded(selector, lookupClasses, new Object[]{arg1, arg2, arg3, arg4, arg5});
            return callNode.call(FrameAccess.newMessageFallbackWith(frame, receiver, message));
        }
    }

    static final class DispatchDirectObjectAsMethod5Node extends DispatchDirect5Node {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private DirectCallNode callNode;

        DispatchDirectObjectAsMethod5Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject runWithInMethod, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            callNode = DirectCallNode.create(runWithInMethod.getCallTarget());
            this.targetObject = targetObject;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            return callNode.call(FrameAccess.newOAMWith(frame, targetObject, selector, getContext().asArrayOfObjects(arg1, arg2, arg3, arg4, arg5), receiver));
        }
    }

    static final class DispatchDirectObjectAsMethodFallback5Node extends DispatchDirect5Node {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private DispatchObjectAsMethodFallbackNode fallbackNode = DispatchObjectAsMethodFallbackNodeGen.create();

        DispatchDirectObjectAsMethodFallback5Node(final Assumption[] assumptions, final NativeObject selector, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            this.targetObject = targetObject;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
            return fallbackNode.execute(frame, selector, receiver, new Object[]{arg1, arg2, arg3, arg4, arg5}, targetObject);
        }
    }

    @GenerateInline(false)
    public abstract static class DispatchIndirect5Node extends AbstractNode {
        public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5);

        @Specialization
        protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2,
                        final Object arg3, final Object arg4, final Object arg5,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode,
                        @Cached final DispatchResolved5Node dispatchNode) {
            final ClassObject receiverClass = classNode.executeLookup(node, receiver);
            final Object lookupResult = getContext(node).lookup(receiverClass, selector);
            return dispatchNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, arg3, arg4, arg5, receiverClass, lookupResult);
        }

        /** Dispatches the result of a method lookup with an indirect call. */
        @GenerateInline(false)
        public abstract static class DispatchResolved5Node extends AbstractNode {
            public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5,
                            ClassObject receiverClass, Object lookupResult);

            @Specialization
            protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2,
                            final Object arg3, final Object arg4, final Object arg5,
                            final ClassObject receiverClass, final Object lookupResult,
                            @Bind final Node node,
                            @Cached final ResolveMethodNode methodNode,
                            @Cached final TryPrimitive5Node tryPrimitiveNode,
                            @Cached final CreateFrameArgumentsForIndirectCall5Node argumentsNode,
                            @Cached final IndirectCallNode callNode,
                            @Cached final DispatchObjectAsMethodFallbackNode oamFallbackNode) {
                CompilerAsserts.partialEvaluationConstant(canPrimFail);
                final CompiledCodeObject method = methodNode.execute(node, getContext(node), 5, canPrimFail, selector, receiverClass, lookupResult);
                if (method == null) {
                    return oamFallbackNode.execute(frame, selector, receiver, new Object[]{arg1, arg2, arg3, arg4, arg5}, lookupResult);
                }
                /* Only methods that the lookup found have a primitive that matches the arguments of the send. */
                final Object result = lookupResult instanceof CompiledCodeObject ? tryPrimitiveNode.execute(frame, method, receiver, arg1, arg2, arg3, arg4, arg5) : null;
                if (result != null) {
                    return result;
                } else {
                    return callNode.call(method.getCallTarget(), argumentsNode.execute(node, frame, receiver, arg1, arg2, arg3, arg4, arg5, receiverClass, lookupResult, selector));
                }
            }
        }

        @GenerateInline(false)
        @ImportStatic(PrimitiveNodeFactory.class)
        protected abstract static class TryPrimitive5Node extends AbstractNode {
            abstract Object execute(VirtualFrame frame, CompiledCodeObject method, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5);

            @SuppressWarnings("unused")
            @Specialization(guards = "method.getPrimitiveNodeOrNull() == null")
            protected static final Object doNoPrimitive(final CompiledCodeObject method, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                            final Object arg5) {
                return null;
            }

            @Specialization(guards = {"method == cachedMethod", "primitiveNode != null"}, limit = "INDIRECT_PRIMITIVE_CACHE_LIMIT")
            protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final CompiledCodeObject method, final Object receiver, final Object arg1,
                            final Object arg2, final Object arg3, final Object arg4, final Object arg5,
                            @Bind final Node node,
                            @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                            @Cached("getOrCreateIndexedOrNamed(cachedMethod)") final AbstractPrimitiveNode primitiveNode,
                            @Cached final InlinedBranchProfile primitiveFailedProfile) {
                try {
                    return ((Primitive5) primitiveNode).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
                } catch (final PrimitiveFailed pf) {
                    primitiveFailedProfile.enter(node);
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }

            @Specialization(replaces = {"doNoPrimitive", "doCached"})
            protected static final Object doUncached(final VirtualFrame frame, final CompiledCodeObject method, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                            final Object arg4, final Object arg5,
                            @Bind final Node node,
                            @Cached final InlinedConditionProfile needsFrameProfile) {
                final DispatchPrimitiveNode primitiveNode = method.getPrimitiveNodeOrNull();
                if (primitiveNode != null) {
                    final MaterializedFrame frameOrNull = needsFrameProfile.profile(node, primitiveNode.needsFrame()) ? frame.materialize() : null;
                    return tryPrimitive(primitiveNode, frameOrNull, node, method, receiver, arg1, arg2, arg3, arg4, arg5);
                } else {
                    return null;
                }
            }

            @TruffleBoundary
            private static Object tryPrimitive(final DispatchPrimitiveNode primitiveNode, final MaterializedFrame frame, final Node node, final CompiledCodeObject method, final Object receiver,
                            final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
                try {
                    return ((DispatchPrimitiveNode.DispatchPrimitive5Node) primitiveNode).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
                } catch (final PrimitiveFailed pf) {
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }
        }

        @GenerateInline
        @GenerateCached(false)
        @ImportStatic(SqueakImageContext.class)
        protected abstract static class CreateFrameArgumentsForIndirectCall5Node extends AbstractCreateFrameArgumentsForIndirectCallNode {
            abstract Object[] execute(Node node, VirtualFrame senderFrame, Object receiver, Object arg1, Object arg2, Object arg3, Object arg4, Object arg5, ClassObject receiverClass,
                            Object lookupResult, NativeObject selector);

            @Specialization
            @SuppressWarnings("unused")
            protected static final Object[] doMethod(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                            final Object arg4, final Object arg5, final ClassObject receiverClass, final CompiledCodeObject lookupResult, final NativeObject selector) {
                return FrameAccess.newWith(senderFrame, null, receiver, arg1, arg2, arg3, arg4, arg5);
            }

            @Specialization(guards = "lookupResult == NOT_FOUND")
            protected static final Object[] doMessageFallback(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                            final Object arg4, final Object arg5, final ClassObject receiverClass, @SuppressWarnings("unused") final Object lookupResult, final NativeObject selector,
                            @Bind final SqueakImageContext image,
                            @Cached final InlinedConditionProfile isNestedProfile,
                            @Cached(inline = false) final AbstractPointersObjectWriteNode writeNode) {
                final Object[] arguments = new Object[]{arg1, arg2, arg3, arg4, arg5};
                final DispatchFailureResult result = image.findMethodCacheEntry(receiverClass, selector).getOrCreateDispatchFailureResult(5);
                return newMessage(node, senderFrame, receiver, arguments, selector, result, image, isNestedProfile, writeNode);
            }

            @Specialization(guards = {"targetObject != NOT_FOUND", "!isCompiledCodeObject(targetObject)"})
            protected static final Object[] doObjectAsMethod(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                            final Object arg4, final Object arg5, @SuppressWarnings("unused") final ClassObject receiverClass, final Object targetObject, final NativeObject selector) {
                final Object[] arguments = new Object[]{arg1, arg2, arg3, arg4, arg5};
                return FrameAccess.newOAMWith(senderFrame, targetObject, selector, getContext(node).asArrayOfObjects(arguments), receiver);
            }
        }
    }
}
