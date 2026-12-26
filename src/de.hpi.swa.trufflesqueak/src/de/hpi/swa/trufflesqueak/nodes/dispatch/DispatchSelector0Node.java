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
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.ReportPolymorphism;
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
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.DispatchIndirect0Node.DispatchResolved0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0NodeFactory.DispatchDirectPrimitiveFallback0NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0NodeFactory.DispatchIndirect0NodeGen.DispatchResolved0NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

public final class DispatchSelector0Node extends AbstractDispatchSelectorNode {
    public static final class Dispatch0Node extends AbstractSendNode {
        @Child private DispatchResolved0Node megamorphicCallNode;

        private Dispatch0Node(final NativeObject selector, final boolean canPrimFail) {
            super(selector, canPrimFail);
        }

        @NeverDefault
        public static Dispatch0Node create(final NativeObject selector) {
            return new Dispatch0Node(selector, false);
        }

        /** Creates a node for perform primitives, which fail if the number of arguments is wrong. */
        @NeverDefault
        public static Dispatch0Node createForPerform(final NativeObject selector) {
            return new Dispatch0Node(selector, true);
        }

        public Object execute(final VirtualFrame frame, final Object receiver) {
            if (CompilerDirectives.inInterpreter()) {
                final AbstractDispatchDirectNode node = findDirectNodeInInterpreter(receiver);
                if (node != null) {
                    return ((DispatchDirect0Node) node).execute(frame, receiver);
                } else {
                    return executeSlowPath(frame, receiver, false);
                }
            } else {
                return executeCompiled(frame, receiver);
            }
        }

        /*
         * The loops over the direct dispatch nodes are part of the same method as the calls, so
         * that the nodes are constants during partial evaluation.
         */
        @ExplodeLoop
        private Object executeCompiled(final VirtualFrame frame, final Object receiver) {
            final AbstractDispatchDirectNode[] nodes = directNodes;
            if (!megamorphicLookup) {
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (node.matchesClass(receiver)) {
                        return ((DispatchDirect0Node) node).execute(frame, receiver);
                    }
                }
            } else {
                /* No class guards here: all receiver classes cost the same. */
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (lookupResult == node.getTargetKey()) {
                        if (node.isTargetValid()) {
                            return ((DispatchDirect0Node) node).execute(frame, receiver);
                        }
                        break; // outdated, there is no other node for this target
                    }
                }
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, receiverClass, lookupResult);
                }
            }
            CompilerDirectives.transferToInterpreterAndInvalidate();
            return executeSlowPath(frame, receiver, true);
        }

        @HostCompilerDirectives.InliningCutoff
        private Object executeSlowPath(final VirtualFrame frame, final Object receiver, final boolean fromCompiledCode) {
            if (megamorphicLookup) {
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, receiverClass, lookupResult);
                }
            }
            final AbstractDispatchDirectNode node = specialize(receiver, fromCompiledCode);
            if (node != null) {
                return ((DispatchDirect0Node) node).execute(frame, receiver);
            } else {
                final ClassObject receiverClass = lookupClass(receiver);
                return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, receiverClass, lookupMethod(receiverClass));
            }
        }

        @Override
        protected int getNumArgs() {
            return 0;
        }

        @Override
        protected AbstractDispatchDirectNode createDirectNode(final Assumption[] assumptions, final DispatchTarget target) {
            return DispatchDirect0Node.create(assumptions, selector, target);
        }

        @Override
        protected void createMegamorphicCallNode() {
            megamorphicCallNode = insert(DispatchResolved0NodeGen.create());
        }
    }

    public abstract static class DispatchDirect0Node extends AbstractDispatchDirectNode {
        DispatchDirect0Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        public abstract Object execute(VirtualFrame frame, Object receiver);

        @NeverDefault
        protected static final DispatchDirect0Node create(final NativeObject selector, final LookupClassGuard guard) {
            return create(selector, guard, false);
        }

        @NeverDefault
        public static final DispatchDirect0Node create(final NativeObject selector, final LookupClassGuard guard, final boolean canPrimFail) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            return create(selector, receiverClass, canPrimFail);
        }

        @NeverDefault
        public static final DispatchDirect0Node create(final CompiledCodeObject method, final LookupClassGuard guard) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            final Assumption[] assumptions = DispatchUtils.createAssumptions(receiverClass, method, null, DispatchTarget.forMethod(method));
            return create(assumptions, method);
        }

        /** Creates a node that calls the given method, independent of any lookup. */
        @NeverDefault
        public static final DispatchDirect0Node createForMethod(final CompiledCodeObject method) {
            return create(new Assumption[]{method.getCallTargetStable()}, method);
        }

        @NeverDefault
        public static final DispatchDirect0Node create(final NativeObject selector, final ClassObject lookupClass, final boolean canPrimFail) {
            final Object lookupResult = lookupClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, lookupClass, lookupResult, 0, canPrimFail);
            return create(DispatchUtils.createAssumptions(lookupClass, lookupResult, selector, target), selector, target);
        }

        static final DispatchDirect0Node create(final Assumption[] assumptions, final NativeObject selector, final DispatchTarget target) {
            return switch (target.kind()) {
                case METHOD -> create(assumptions, target.method());
                case BAD_ARGUMENTS -> new DispatchDirectPrimitiveBadArguments0Node(assumptions);
                case MESSAGE_FALLBACK -> new DispatchDirectMessageFallback0Node(assumptions, selector, target.method(), target.lookupClasses());
                case SHORTCUT_FALLBACK -> new DispatchDirectShortcutFallback0Node(assumptions, selector, target.method());
                case UNRESOLVED_FALLBACK -> throw SqueakException.create("The number of arguments is known");
                case OBJECT_AS_METHOD -> new DispatchDirectObjectAsMethod0Node(assumptions, selector, target.method(), target.targetObject());
                case OBJECT_AS_METHOD_FALLBACK -> new DispatchDirectObjectAsMethodFallback0Node(assumptions, selector, target.targetObject());
            };
        }

        private static DispatchDirect0Node create(final Assumption[] assumptions, final CompiledCodeObject method) {
            assert checkArgumentCount(method, 0);
            if (method.hasPrimitive()) {
                final AbstractPrimitiveNode primitiveNode = PrimitiveNodeFactory.getOrCreateIndexedOrNamed(method);
                if (primitiveNode instanceof final Primitive0 primitive0) {
                    return new DispatchDirectPrimitive0Node(assumptions, method, primitive0);
                }
                DispatchUtils.logMissingPrimitive(primitiveNode, method);
            }
            return new DispatchDirectMethod0Node(assumptions, method);
        }
    }

    static final class DispatchDirectPrimitive0Node extends DispatchDirect0Node {
        @Child private Primitive0 primitiveNode;
        @Child private DispatchDirectPrimitiveFallback0Node dispatchFallbackNode;

        DispatchDirectPrimitive0Node(final Assumption[] assumptions, final CompiledCodeObject method, final Primitive0 primitiveNode) {
            super(assumptions);
            this.primitiveNode = primitiveNode;
            dispatchFallbackNode = DispatchDirectPrimitiveFallback0NodeGen.create(method);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            try {
                return primitiveNode.execute(frame, receiver);
            } catch (final PrimitiveFailed pf) {
                DispatchUtils.logPrimitiveFailed(primitiveNode);
                return dispatchFallbackNode.execute(frame, receiver, pf);
            }
        }
    }

    static final class DispatchDirectPrimitiveBadArguments0Node extends DispatchDirect0Node {
        DispatchDirectPrimitiveBadArguments0Node(final Assumption[] assumptions) {
            super(assumptions);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            throw PrimitiveFailed.throwBadNumberOfArgumentsInInterpreter();
        }
    }

    abstract static class DispatchDirectPrimitiveFallback0Node extends AbstractNode {
        protected final CompiledCodeObject method;

        DispatchDirectPrimitiveFallback0Node(final CompiledCodeObject method) {
            this.method = method;
        }

        protected abstract Object execute(VirtualFrame frame, Object receiver, PrimitiveFailed pf);

        @Specialization
        protected static final Object doFallback(final VirtualFrame frame, final Object receiver, final PrimitiveFailed pf,
                        @Bind final Node node,
                        @Cached("create(method)") final HandlePrimitiveFailedNode handlePrimitiveFailedNode,
                        @Cached("create(method.getCallTarget())") final DirectCallNode callNode) {
            handlePrimitiveFailedNode.execute(node, pf);
            return callNode.call(FrameAccess.newWith(frame, null, receiver));
        }
    }

    static final class DispatchDirectMethod0Node extends DispatchDirect0Node {
        @Child private DirectCallNode callNode;

        DispatchDirectMethod0Node(final Assumption[] assumptions, final CompiledCodeObject method) {
            super(assumptions);
            callNode = DirectCallNode.create(method.getCallTarget());
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver));
        }
    }

    abstract static class AbstractDispatchDirectFallback0Node extends DispatchDirect0Node {
        protected final NativeObject selector;
        @Child protected DirectCallNode callNode;

        AbstractDispatchDirectFallback0Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject targetMethod) {
            super(assumptions);
            this.selector = selector;
            callNode = DirectCallNode.create(targetMethod.getCallTarget());
        }
    }

    static final class DispatchDirectMessageFallback0Node extends AbstractDispatchDirectFallback0Node {
        @CompilationFinal(dimensions = 1) private final ClassObject[] lookupClasses;
        @Child private CreateMessageNode createMessageNode = CreateMessageNodeGen.create();

        DispatchDirectMessageFallback0Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject fallbackMethod, final ClassObject[] lookupClasses) {
            super(assumptions, selector, fallbackMethod);
            this.lookupClasses = lookupClasses;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            final PointersObject message = createMessageNode.executeExploded(selector, lookupClasses, ArrayUtils.EMPTY_ARRAY);
            return callNode.call(FrameAccess.newMessageFallbackWith(frame, receiver, message));
        }
    }

    /** Calls the method of a DNU shortcut with the arguments of the send followed by the selector. */
    static final class DispatchDirectShortcutFallback0Node extends AbstractDispatchDirectFallback0Node {
        DispatchDirectShortcutFallback0Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject shortcutMethod) {
            super(assumptions, selector, shortcutMethod);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver, selector));
        }
    }

    static final class DispatchDirectObjectAsMethod0Node extends DispatchDirect0Node {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private DirectCallNode callNode;

        DispatchDirectObjectAsMethod0Node(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject runWithInMethod, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            callNode = DirectCallNode.create(runWithInMethod.getCallTarget());
            this.targetObject = targetObject;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            return callNode.call(FrameAccess.newOAMWith(frame, targetObject, selector, getContext().asArrayOfObjects(ArrayUtils.EMPTY_ARRAY), receiver));
        }
    }

    static final class DispatchDirectObjectAsMethodFallback0Node extends DispatchDirect0Node {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private DispatchObjectAsMethodFallbackNode fallbackNode = DispatchObjectAsMethodFallbackNodeGen.create();

        DispatchDirectObjectAsMethodFallback0Node(final Assumption[] assumptions, final NativeObject selector, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            this.targetObject = targetObject;
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver) {
            return fallbackNode.execute(frame, selector, receiver, ArrayUtils.EMPTY_ARRAY, targetObject);
        }
    }

    @GenerateInline(false)
    public abstract static class DispatchIndirect0Node extends AbstractNode {
        public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver);

        @Specialization
        protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode,
                        @Cached final DispatchResolved0Node dispatchNode) {
            final ClassObject receiverClass = classNode.executeLookup(node, receiver);
            final Object lookupResult = getContext(node).lookup(receiverClass, selector);
            return dispatchNode.execute(frame, canPrimFail, selector, receiver, receiverClass, lookupResult);
        }

        /** Dispatches the result of a method lookup with an indirect call. */
        @GenerateInline(false)
        public abstract static class DispatchResolved0Node extends AbstractNode {
            public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, ClassObject receiverClass, Object lookupResult);

            @Specialization
            protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver,
                            final ClassObject receiverClass, final Object lookupResult,
                            @Bind final Node node,
                            @Cached final ResolveMethodNode methodNode,
                            @Cached final TryPrimitive0Node tryPrimitiveNode,
                            @Cached final CreateFrameArgumentsForIndirectCall0Node argumentsNode,
                            @Cached final IndirectCallNode callNode,
                            @Cached final DispatchObjectAsMethodFallbackNode oamFallbackNode) {
                CompilerAsserts.partialEvaluationConstant(canPrimFail);
                final CompiledCodeObject method = methodNode.execute(node, getContext(node), 0, canPrimFail, selector, receiverClass, lookupResult);
                if (method == null) {
                    return oamFallbackNode.execute(frame, selector, receiver, ArrayUtils.EMPTY_ARRAY, lookupResult);
                }
                /* Only methods that the lookup found have a primitive that matches the arguments of the send. */
                final Object result = lookupResult instanceof CompiledCodeObject ? tryPrimitiveNode.execute(frame, method, receiver) : null;
                if (result != null) {
                    return result;
                } else {
                    return callNode.call(method.getCallTarget(), argumentsNode.execute(node, frame, receiver, receiverClass, lookupResult, selector));
                }
            }
        }

        @GenerateInline(false)
        @ImportStatic(PrimitiveNodeFactory.class)
        public abstract static class TryPrimitive0Node extends AbstractNode {
            public abstract Object execute(VirtualFrame frame, CompiledCodeObject method, Object receiver);

            @SuppressWarnings("unused")
            @Specialization(guards = "method.getPrimitiveNodeOrNull() == null")
            protected static final Object doNoPrimitive(final CompiledCodeObject method, final Object receiver) {
                return null;
            }

            @Specialization(guards = {"method == cachedMethod", "primitiveNode != null"}, limit = "INDIRECT_PRIMITIVE_CACHE_LIMIT")
            protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final CompiledCodeObject method, final Object receiver,
                            @Bind final Node node,
                            @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                            @Cached("getOrCreateIndexedOrNamed(cachedMethod)") final AbstractPrimitiveNode primitiveNode,
                            @Cached final InlinedBranchProfile primitiveFailedProfile) {
                try {
                    return ((Primitive0) primitiveNode).execute(frame, receiver);
                } catch (final PrimitiveFailed pf) {
                    primitiveFailedProfile.enter(node);
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }

            @Specialization(replaces = {"doNoPrimitive", "doCached"})
            protected static final Object doUncached(final VirtualFrame frame, final CompiledCodeObject method, final Object receiver,
                            @Bind final Node node,
                            @Cached final InlinedConditionProfile needsFrameProfile) {
                final DispatchPrimitiveNode primitiveNode = method.getPrimitiveNodeOrNull();
                if (primitiveNode != null) {
                    final MaterializedFrame frameOrNull = needsFrameProfile.profile(node, primitiveNode.needsFrame()) ? frame.materialize() : null;
                    return tryPrimitive(primitiveNode, frameOrNull, node, method, receiver);
                } else {
                    return null;
                }
            }

            @TruffleBoundary
            private static Object tryPrimitive(final DispatchPrimitiveNode primitiveNode, final MaterializedFrame frame, final Node node, final CompiledCodeObject method, final Object receiver) {
                try {
                    return ((DispatchPrimitiveNode.DispatchPrimitive0Node) primitiveNode).execute(frame, receiver);
                } catch (final PrimitiveFailed pf) {
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }
        }

        @GenerateInline
        @GenerateCached(false)
        @ImportStatic(SqueakImageContext.class)
        protected abstract static class CreateFrameArgumentsForIndirectCall0Node extends AbstractCreateFrameArgumentsForIndirectCallNode {
            abstract Object[] execute(Node node, VirtualFrame senderFrame, Object receiver, ClassObject receiverClass, Object lookupResult, NativeObject selector);

            @Specialization
            @SuppressWarnings("unused")
            protected static final Object[] doMethod(final Node node, final VirtualFrame senderFrame, final Object receiver, final ClassObject receiverClass,
                            final CompiledCodeObject lookupResult, final NativeObject selector) {
                return FrameAccess.newWith(senderFrame, null, receiver);
            }

            @Specialization(guards = "lookupResult == NOT_FOUND", assumptions = "image.getDnuShortcutsAbsent()")
            protected static final Object[] doMessageFallback(final Node node, final VirtualFrame senderFrame, final Object receiver, final ClassObject receiverClass,
                            @SuppressWarnings("unused") final Object lookupResult, final NativeObject selector,
                            @Bind final SqueakImageContext image,
                            @Exclusive @Cached final InlinedConditionProfile isNestedProfile,
                            @Exclusive @Cached(inline = false) final AbstractPointersObjectWriteNode writeNode) {
                final Object[] arguments = ArrayUtils.EMPTY_ARRAY;
                final DispatchFailureResult result = image.findMethodCacheEntry(receiverClass, selector).getOrCreateDispatchFailureResult(0);
                return newMessage(node, senderFrame, receiver, arguments, selector, result, image, isNestedProfile, writeNode);
            }

            @Specialization(guards = "lookupResult == NOT_FOUND", replaces = "doMessageFallback")
            protected static final Object[] doMessageFallbackWithShortcuts(final Node node, final VirtualFrame senderFrame, final Object receiver, final ClassObject receiverClass,
                            @SuppressWarnings("unused") final Object lookupResult, final NativeObject selector,
                            @Bind final SqueakImageContext image,
                            @Exclusive @Cached final InlinedConditionProfile isShortcutProfile,
                            @Exclusive @Cached final InlinedConditionProfile isNestedProfile,
                            @Exclusive @Cached(inline = false) final AbstractPointersObjectWriteNode writeNode) {
                final DispatchFailureResult result = image.findMethodCacheEntry(receiverClass, selector).getOrCreateDispatchFailureResult(0);
                if (isShortcutProfile.profile(node, result.isShortcut())) {
                    return FrameAccess.newWith(senderFrame, null, receiver, selector);
                } else {
                    final Object[] arguments = ArrayUtils.EMPTY_ARRAY;
                    return newMessage(node, senderFrame, receiver, arguments, selector, result, image, isNestedProfile, writeNode);
                }
            }

            @Specialization(guards = {"targetObject != NOT_FOUND", "!isCompiledCodeObject(targetObject)"})
            protected static final Object[] doObjectAsMethod(final Node node, final VirtualFrame senderFrame, final Object receiver,
                            @SuppressWarnings("unused") final ClassObject receiverClass,
                            final Object targetObject, final NativeObject selector) {
                final Object[] arguments = ArrayUtils.EMPTY_ARRAY;
                return FrameAccess.newOAMWith(senderFrame, targetObject, selector, getContext(node).asArrayOfObjects(arguments), receiver);
            }
        }
    }
}
