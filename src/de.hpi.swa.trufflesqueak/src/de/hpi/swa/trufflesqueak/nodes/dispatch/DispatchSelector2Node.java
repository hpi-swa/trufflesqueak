/*
 * Copyright (c) 2025-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2027 Oracle and/or its affiliates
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
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.DispatchIndirect2Node.DispatchResolved2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2NodeFactory.DispatchDirectPrimitiveFallback2NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2NodeFactory.DispatchIndirect2NodeGen.DispatchResolved2NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.Dispatch3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;

public final class DispatchSelector2Node extends DispatchSelectorNode {
    public static final class Dispatch2Node extends AbstractSendNode {
        @Child private DispatchResolved2Node megamorphicCallNode;

        private Dispatch2Node(final NativeObject selector, final boolean canPrimFail) {
            super(selector, canPrimFail);
        }

        @NeverDefault
        public static Dispatch2Node create(final NativeObject selector) {
            return new Dispatch2Node(selector, false);
        }

        /** Creates a node for perform primitives, which fail if the number of arguments is wrong. */
        @NeverDefault
        public static Dispatch2Node createForPerform(final NativeObject selector) {
            return new Dispatch2Node(selector, true);
        }

        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            if (CompilerDirectives.inInterpreter()) {
                final AbstractDispatchDirectNode node = findDirectNodeInInterpreter(receiver);
                if (node != null) {
                    return ((DispatchDirect2Node) node).execute(frame, receiver, arg1, arg2);
                } else {
                    return executeSlowPath(frame, receiver, arg1, arg2, false);
                }
            } else {
                return executeCompiled(frame, receiver, arg1, arg2);
            }
        }

        /*
         * The loops over the direct dispatch nodes are part of the same method as the calls, so
         * that the nodes are constants during partial evaluation.
         */
        @ExplodeLoop
        private Object executeCompiled(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            final AbstractDispatchDirectNode[] nodes = directNodes;
            if (!megamorphicLookup) {
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (node.matchesClass(receiver)) {
                        return ((DispatchDirect2Node) node).execute(frame, receiver, arg1, arg2);
                    }
                }
            } else {
                /* No class guards here: all receiver classes cost the same. */
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (lookupResult == node.getTargetKey()) {
                        if (node.isTargetValid()) {
                            return ((DispatchDirect2Node) node).execute(frame, receiver, arg1, arg2);
                        }
                        break; // outdated, there is no other node for this target
                    }
                }
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, receiverClass, lookupResult);
                }
            }
            CompilerDirectives.transferToInterpreterAndInvalidate();
            return executeSlowPath(frame, receiver, arg1, arg2, true);
        }

        @HostCompilerDirectives.InliningCutoff
        private Object executeSlowPath(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final boolean fromCompiledCode) {
            if (megamorphicLookup) {
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, receiverClass, lookupResult);
                }
            }
            final AbstractDispatchDirectNode node = specialize(receiver, fromCompiledCode);
            if (node != null) {
                return ((DispatchDirect2Node) node).execute(frame, receiver, arg1, arg2);
            } else {
                final ClassObject receiverClass = lookupClass(receiver);
                return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, receiverClass, lookupMethod(receiverClass));
            }
        }

        @Override
        protected int getNumArgs() {
            return 2;
        }

        @Override
        protected AbstractDispatchDirectNode createDirectNode(final Assumption[] assumptions, final DispatchTarget target) {
            return DispatchDirect2Node.create(assumptions, selector, target);
        }

        @Override
        protected void createMegamorphicCallNode() {
            megamorphicCallNode = insert(DispatchResolved2NodeGen.create());
        }
    }

    public abstract static class DispatchDirect2Node extends AbstractDispatchDirectNode {
        DispatchDirect2Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        public abstract Object execute(VirtualFrame frame, Object receiver, Object arg1, Object arg2);

        @NeverDefault
        protected static final DispatchDirect2Node create(final NativeObject selector, final LookupClassGuard guard) {
            return create(selector, guard, true);
        }

        @NeverDefault
        public static final DispatchDirect2Node create(final NativeObject selector, final LookupClassGuard guard, final boolean canPrimFail) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            return create(selector, receiverClass, canPrimFail);
        }

        @NeverDefault
        public static final DispatchDirect2Node create(final CompiledCodeObject method, final LookupClassGuard guard) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            final Assumption[] assumptions = DispatchUtils.createAssumptions(receiverClass, method, null, DispatchTarget.forMethod(method));
            return create(assumptions, method);
        }

        /** Creates a node that calls the given method, independent of any lookup. */
        @NeverDefault
        public static final DispatchDirect2Node createForMethod(final CompiledCodeObject method) {
            return create(new Assumption[]{method.getCallTargetStable()}, method);
        }

        @NeverDefault
        public static final DispatchDirect2Node create(final NativeObject selector, final ClassObject lookupClass, final boolean canPrimFail) {
            final Object lookupResult = lookupClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, lookupClass, lookupResult, 2, canPrimFail);
            return create(DispatchUtils.createAssumptions(lookupClass, lookupResult, selector, target), selector, target);
        }

        static final DispatchDirect2Node create(final Assumption[] assumptions, final NativeObject selector, final DispatchTarget target) {
            return switch (target.kind()) {
                case METHOD -> create(assumptions, target.method());
                case BAD_ARGUMENTS -> new DispatchDirectPrimitiveBadArguments2Node(assumptions);
                case MESSAGE_FALLBACK -> new DispatchDirectMessageFallback2Node(assumptions, selector, target.method(), target.lookupClasses());
                case SHORTCUT_FALLBACK -> new DispatchDirectShortcutFallback2Node(assumptions, selector, target.method());
                case OBJECT_AS_METHOD -> new DispatchDirectObjectAsMethod2Node(assumptions, selector, target.targetObject());
                case UNRESOLVED_FALLBACK -> throw CompilerDirectives.shouldNotReachHere("The number of arguments is known");
            };
        }

        private static DispatchDirect2Node create(final Assumption[] assumptions, final CompiledCodeObject method) {
            assert checkArgumentCount(method, 2);
            if (method.hasPrimitive()) {
                final AbstractPrimitiveNode primitiveNode = PrimitiveNodeFactory.getOrCreateIndexedOrNamed(method);
                if (primitiveNode instanceof final Primitive2 primitive2) {
                    return new DispatchDirectPrimitive2Node(assumptions, method, primitive2);
                }
                DispatchUtils.logMissingPrimitive(primitiveNode, method);
            }
            return new DispatchDirectMethod2Node(assumptions, method);
        }
    }

    static final class DispatchDirectPrimitive2Node extends DispatchDirect2Node {
        @Child private Primitive2 primitiveNode;
        @Child private DispatchDirectPrimitiveFallback2Node dispatchFallbackNode;

        DispatchDirectPrimitive2Node(final Assumption[] assumptions, final CompiledCodeObject method, final Primitive2 primitiveNode) {
            super(assumptions);
            this.primitiveNode = primitiveNode;
            dispatchFallbackNode = DispatchDirectPrimitiveFallback2NodeGen.create(method);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            try {
                return primitiveNode.execute(frame, receiver, arg1, arg2);
            } catch (final PrimitiveFailed pf) {
                DispatchUtils.logPrimitiveFailed(primitiveNode);
                return dispatchFallbackNode.execute(frame, receiver, arg1, arg2, pf);
            }
        }
    }

    static final class DispatchDirectPrimitiveBadArguments2Node extends DispatchDirect2Node {
        DispatchDirectPrimitiveBadArguments2Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            throw PrimitiveFailed.throwBadNumberOfArgumentsInInterpreter();
        }
    }

    abstract static class DispatchDirectPrimitiveFallback2Node extends AbstractNode {
        protected final CompiledCodeObject method;

        DispatchDirectPrimitiveFallback2Node(final CompiledCodeObject method) {
            this.method = method;
        }

        protected abstract Object execute(VirtualFrame frame, Object receiver, Object arg1, Object arg2, PrimitiveFailed pf);

        @Specialization
        protected static final Object doFallback(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final PrimitiveFailed pf,
                        @Bind final Node node,
                        @Cached("create(method)") final HandlePrimitiveFailedNode handlePrimitiveFailedNode,
                        @Cached("create(method.getCallTarget())") final DirectCallNode callNode) {
            handlePrimitiveFailedNode.execute(node, pf);
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arg1, arg2));
        }
    }

    static final class DispatchDirectMethod2Node extends DispatchDirect2Node {
        @Child private DirectCallNode callNode;

        DispatchDirectMethod2Node(final Assumption[] assumptions, final CompiledCodeObject method) {
            super(assumptions);
            callNode = DirectCallNode.create(method.getCallTarget());
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arg1, arg2));
        }
    }

    abstract static class AbstractDispatchDirectFallback2Node extends DispatchDirect2Node {
        protected final NativeObject selector;
        @Child protected DirectCallNode callNode;

        AbstractDispatchDirectFallback2Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject targetMethod) {
            super(assumptions);
            this.selector = selector;
            callNode = DirectCallNode.create(targetMethod.getCallTarget());
        }
    }

    static final class DispatchDirectMessageFallback2Node extends AbstractDispatchDirectFallback2Node {
        @CompilationFinal(dimensions = 1) private final ClassObject[] lookupClasses;
        @Child private CreateMessageNode createMessageNode = CreateMessageNodeGen.create();

        DispatchDirectMessageFallback2Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject fallbackMethod, final ClassObject[] lookupClasses) {
            super(assumptions, selector, fallbackMethod);
            this.lookupClasses = lookupClasses;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            final PointersObject message = createMessageNode.executeExploded(selector, lookupClasses, new Object[]{arg1, arg2});
            return callNode.call(FrameAccess.newMessageFallbackWith(frame, receiver, message));
        }
    }

    /** Calls the method of a DNU shortcut with the arguments of the send followed by the selector. */
    static final class DispatchDirectShortcutFallback2Node extends AbstractDispatchDirectFallback2Node {
        DispatchDirectShortcutFallback2Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject shortcutMethod) {
            super(assumptions, selector, shortcutMethod);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arg1, arg2, selector));
        }
    }

    static final class DispatchDirectObjectAsMethod2Node extends DispatchDirect2Node {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private Dispatch3Node runWithInNode;

        DispatchDirectObjectAsMethod2Node(final Assumption[] assumptions, final NativeObject selector, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            this.targetObject = targetObject;
            runWithInNode = Dispatch3Node.create(SqueakImageContext.getSlow().runWithInSelector);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
            return runWithInNode.execute(frame, targetObject, selector, getContext().asArrayOfObjects(arg1, arg2), receiver);
        }
    }

    @GenerateInline(false)
    public abstract static class DispatchIndirect2Node extends AbstractNode {
        public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, Object arg1, Object arg2);

        @Specialization
        protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode,
                        @Cached final DispatchResolved2Node dispatchNode) {
            final ClassObject receiverClass = classNode.executeLookup(node, receiver);
            final Object lookupResult = getContext(node).lookup(receiverClass, selector);
            return dispatchNode.execute(frame, canPrimFail, selector, receiver, arg1, arg2, receiverClass, lookupResult);
        }

        /** Dispatches the result of a method lookup with an indirect call. */
        @GenerateInline(false)
        public abstract static class DispatchResolved2Node extends AbstractNode {
            @Child private Dispatch3Node oamDispatchNode;

            public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, Object arg1, Object arg2, ClassObject receiverClass, Object lookupResult);

            @Specialization
            protected final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2,
                            final ClassObject receiverClass, final Object lookupResult,
                            @Cached final ResolveMethodNode methodNode,
                            @Cached final TryPrimitive2Node tryPrimitiveNode,
                            @Cached final CreateFrameArgumentsForIndirectCall2Node argumentsNode,
                            @Cached final IndirectCallNode callNode) {
                CompilerAsserts.partialEvaluationConstant(canPrimFail);
                assert lookupResult != null : "Failed lookups are passed as MethodCacheEntry (see SqueakImageContext#lookup)";
                if (!(lookupResult instanceof CompiledCodeObject) && !(lookupResult instanceof MethodCacheEntry)) {
                    return dispatchObjectAsMethod(frame, selector, receiver, arg1, arg2, lookupResult);
                }
                final Object resolved = methodNode.execute(this, 2, canPrimFail, true, selector, receiverClass, lookupResult);
                final CompiledCodeObject method;
                if (resolved instanceof final CompiledCodeObject foundMethod) {
                    /* Only methods that the lookup found have a primitive that matches the arguments of the send. */
                    final Object result = tryPrimitiveNode.execute(frame, foundMethod, receiver, arg1, arg2);
                    if (result != null) {
                        return result;
                    }
                    method = foundMethod;
                } else {
                    method = ((DispatchFailureResult) resolved).fallbackMethod();
                }
                return callNode.call(method.getCallTarget(), argumentsNode.execute(this, frame, receiver, arg1, arg2, resolved, selector));
            }

            private Object dispatchObjectAsMethod(final VirtualFrame frame, final NativeObject selector, final Object receiver, final Object arg1, final Object arg2, final Object targetObject) {
                if (oamDispatchNode == null) {
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    oamDispatchNode = insert(Dispatch3Node.create(getContext().runWithInSelector));
                }
                return oamDispatchNode.execute(frame, targetObject, selector, getContext().asArrayOfObjects(arg1, arg2), receiver);
            }
        }

        @GenerateInline(false)
        @ImportStatic(PrimitiveNodeFactory.class)
        public abstract static class TryPrimitive2Node extends AbstractNode {
            public abstract Object execute(VirtualFrame frame, CompiledCodeObject method, Object receiver, Object arg1, Object arg2);

            @SuppressWarnings("unused")
            @Specialization(guards = "method.getPrimitiveNodeOrNull() == null")
            protected static final Object doNoPrimitive(final CompiledCodeObject method, final Object receiver, final Object arg1, final Object arg2) {
                return null;
            }

            @Specialization(guards = {"method == cachedMethod", "primitiveNode != null"}, limit = "INDIRECT_PRIMITIVE_CACHE_LIMIT")
            protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final CompiledCodeObject method, final Object receiver, final Object arg1, final Object arg2,
                            @Bind final Node node,
                            @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                            @Cached("getOrCreateIndexedOrNamed(cachedMethod)") final AbstractPrimitiveNode primitiveNode,
                            @Cached final InlinedBranchProfile primitiveFailedProfile) {
                try {
                    return ((Primitive2) primitiveNode).execute(frame, receiver, arg1, arg2);
                } catch (final PrimitiveFailed pf) {
                    primitiveFailedProfile.enter(node);
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }

            @Specialization(replaces = {"doNoPrimitive", "doCached"})
            protected static final Object doUncached(final VirtualFrame frame, final CompiledCodeObject method, final Object receiver, final Object arg1, final Object arg2,
                            @Bind final Node node,
                            @Cached final InlinedConditionProfile needsFrameProfile) {
                final DispatchPrimitiveNode primitiveNode = method.getPrimitiveNodeOrNull();
                if (primitiveNode != null) {
                    final MaterializedFrame frameOrNull = needsFrameProfile.profile(node, primitiveNode.needsFrame()) ? frame.materialize() : null;
                    return tryPrimitive(primitiveNode, frameOrNull, node, method, receiver, arg1, arg2);
                } else {
                    return null;
                }
            }

            @TruffleBoundary
            private static Object tryPrimitive(final DispatchPrimitiveNode primitiveNode, final MaterializedFrame frame, final Node node, final CompiledCodeObject method, final Object receiver,
                            final Object arg1, final Object arg2) {
                try {
                    return ((DispatchPrimitiveNode.DispatchPrimitive2Node) primitiveNode).execute(frame, receiver, arg1, arg2);
                } catch (final PrimitiveFailed pf) {
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class CreateFrameArgumentsForIndirectCall2Node extends AbstractCreateFrameArgumentsForIndirectCallNode {
            abstract Object[] execute(Node node, VirtualFrame senderFrame, Object receiver, Object arg1, Object arg2, Object resolvedTarget, NativeObject selector);

            @Specialization
            @SuppressWarnings("unused")
            protected static final Object[] doMethod(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2,
                            final CompiledCodeObject method, final NativeObject selector) {
                return FrameAccess.newWith(senderFrame, null, receiver, arg1, arg2);
            }

            @Specialization(guards = "result.isShortcut()")
            @SuppressWarnings("unused")
            protected static final Object[] doShortcut(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2,
                            final DispatchFailureResult result, final NativeObject selector) {
                return FrameAccess.newWith(senderFrame, null, receiver, arg1, arg2, selector);
            }

            @Specialization(guards = "!result.isShortcut()")
            protected static final Object[] doMessageFallback(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object arg1, final Object arg2,
                            final DispatchFailureResult result, final NativeObject selector,
                            @Bind final SqueakImageContext image,
                            @Cached final InlinedConditionProfile isNestedProfile,
                            @Cached(inline = false) final AbstractPointersObjectWriteNode writeNode) {
                final Object[] arguments = new Object[]{arg1, arg2};
                return newMessage(node, senderFrame, receiver, arguments, selector, result, image, isNestedProfile, writeNode);
            }
        }
    }
}
