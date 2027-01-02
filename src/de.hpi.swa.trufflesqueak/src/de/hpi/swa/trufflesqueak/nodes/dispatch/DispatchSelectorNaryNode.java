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
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.Idempotent;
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
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.Dispatch3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode.DispatchResolvedNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchDirectPrimitiveFallbackNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchDirectUnresolvedFallbackNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchIndirectNaryNodeGen.DispatchResolvedNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNodeFactory.DispatchIndirectNaryNodeGen.TryPrimitiveNaryNodeGen;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive10;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive11;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive7;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive8;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive9;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

public final class DispatchSelectorNaryNode extends DispatchSelectorNode {
    protected abstract static class AbstractDispatchNaryNode extends AbstractDispatchNode {
        AbstractDispatchNaryNode(final NativeObject selector) {
            super(selector);
        }

        public abstract Object execute(VirtualFrame frame, Object receiver, Object[] arguments);
    }

    public static final class DispatchNaryNode extends AbstractSendNode {
        private final int numArgs;
        @Child private DispatchResolvedNaryNode megamorphicCallNode;

        private DispatchNaryNode(final NativeObject selector, final int numArgs, final boolean canPrimFail) {
            super(selector, canPrimFail);
            this.numArgs = numArgs;
        }

        @NeverDefault
        public static DispatchNaryNode create(final NativeObject selector) {
            return new DispatchNaryNode(selector, DispatchTarget.ANY_NUM_ARGS, false);
        }

        @NeverDefault
        public static DispatchNaryNode create(final NativeObject selector, final int numArgs) {
            return new DispatchNaryNode(selector, numArgs, false);
        }

        /** Creates a node for perform primitives, which fail if the number of arguments is wrong. */
        @NeverDefault
        public static DispatchNaryNode createForPerform(final NativeObject selector) {
            return new DispatchNaryNode(selector, DispatchTarget.ANY_NUM_ARGS, true);
        }

        public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            if (CompilerDirectives.inInterpreter()) {
                final AbstractDispatchDirectNode node = findDirectNodeInInterpreter(receiver);
                if (node != null) {
                    return executeDirect((DispatchDirectNaryNode) node, frame, receiver, arguments);
                } else {
                    return executeSlowPath(frame, receiver, arguments, false);
                }
            } else {
                return executeCompiled(frame, receiver, arguments);
            }
        }

        /*
         * The loops over the direct dispatch nodes are part of the same method as the calls, so
         * that the nodes are constants during partial evaluation.
         */
        @ExplodeLoop
        private Object executeCompiled(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            final AbstractDispatchDirectNode[] nodes = directNodes;
            if (!megamorphicLookup) {
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (node.matchesClass(receiver)) {
                        return executeDirect((DispatchDirectNaryNode) node, frame, receiver, arguments);
                    }
                }
            } else {
                /* No class guards here: all receiver classes cost the same. */
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                for (final AbstractDispatchDirectNode node : nodes) {
                    if (lookupResult == node.getTargetKey()) {
                        if (node.isTargetValid()) {
                            return executeDirect((DispatchDirectNaryNode) node, frame, receiver, arguments);
                        }
                        break; // outdated, there is no other node for this target
                    }
                }
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arguments, receiverClass, lookupResult);
                }
            }
            CompilerDirectives.transferToInterpreterAndInvalidate();
            return executeSlowPath(frame, receiver, arguments, true);
        }

        @HostCompilerDirectives.InliningCutoff
        private Object executeSlowPath(final VirtualFrame frame, final Object receiver, final Object[] arguments, final boolean fromCompiledCode) {
            if (megamorphicLookup) {
                final ClassObject receiverClass = lookupClass(receiver);
                final Object lookupResult = lookupMethod(receiverClass);
                if (usesMegamorphicCall(lookupResult)) {
                    return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arguments, receiverClass, lookupResult);
                }
            }
            final AbstractDispatchDirectNode node = specialize(receiver, fromCompiledCode);
            if (node != null) {
                return executeDirect((DispatchDirectNaryNode) node, frame, receiver, arguments);
            } else {
                final ClassObject receiverClass = lookupClass(receiver);
                return megamorphicCallNode.execute(frame, canPrimFail, selector, receiver, arguments, receiverClass, lookupMethod(receiverClass));
            }
        }

        private Object executeDirect(final DispatchDirectNaryNode node, final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            if (canPrimFail) {
                return node.executeWithCheckedArguments(frame, receiver, arguments);
            } else {
                return node.execute(frame, receiver, arguments);
            }
        }

        @Override
        protected int getNumArgs() {
            return numArgs;
        }

        @Override
        protected AbstractDispatchDirectNode createDirectNode(final Assumption[] assumptions, final DispatchTarget target) {
            return DispatchDirectNaryNode.create(assumptions, selector, target, canPrimFail);
        }

        @Override
        protected void createMegamorphicCallNode() {
            megamorphicCallNode = insert(DispatchResolvedNaryNodeGen.create());
        }
    }

    public abstract static class DispatchSuperNaryNode extends AbstractDispatchNaryNode {
        protected final CompiledCodeObject method;

        DispatchSuperNaryNode(final CompiledCodeObject codeObject, final NativeObject selector) {
            super(selector);
            method = codeObject.getMethod();
        }

        @Specialization(assumptions = {"cachedMethodClass.getClassHierarchyAndMethodDictStable()", "dispatchDirectNode.getAssumptions()"})
        protected static final Object doCached(final VirtualFrame frame, final Object receiver, final Object[] arguments,
                        @SuppressWarnings("unused") @Cached("method.getMethodClassSlow()") final ClassObject cachedMethodClass,
                        @Cached("create(selector, cachedMethodClass.getResolvedSuperclass())") final DispatchDirectNaryNode dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arguments);
        }
    }

    public abstract static class DispatchDirectedSuperNaryNode extends AbstractDispatchNode {
        DispatchDirectedSuperNaryNode(final NativeObject selector) {
            super(selector);
        }

        public abstract Object execute(VirtualFrame frame, ClassObject lookupClass, Object receiver, Object[] arguments);

        @Specialization(guards = "lookupClass == cachedLookupClass", assumptions = {"cachedLookupClass.getClassHierarchyAndMethodDictStable()",
                        "dispatchDirectNode.getAssumptions()"}, limit = "3")
        protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final ClassObject lookupClass, final Object receiver, final Object[] arguments,
                        @SuppressWarnings("unused") @Cached("lookupClass") final ClassObject cachedLookupClass,
                        @Cached("create(selector, cachedLookupClass)") final DispatchDirectNaryNode dispatchDirectNode) {
            return dispatchDirectNode.execute(frame, receiver, arguments);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = "doCached")
        protected final Object doIndirect(final VirtualFrame frame, final ClassObject lookupClass, final Object receiver, final Object[] arguments,
                        @Cached final DispatchResolvedNaryNode dispatchNode) {
            return dispatchNode.execute(frame, false, false, selector, receiver, arguments, lookupClass, getContext().lookup(lookupClass, selector));
        }
    }

    public abstract static class DispatchDirectNaryNode extends AbstractDispatchDirectNode {
        DispatchDirectNaryNode(final Assumption[] assumptions) {
            super(assumptions);
        }

        public final Object executeWithCheckedArguments(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            checkNumArguments(arguments);
            return execute(frame, receiver, arguments);
        }

        public abstract Object execute(VirtualFrame frame, Object receiver, Object[] arguments);

        protected abstract void checkNumArguments(Object[] arguments);

        protected static final void checkNumArguments(final int expectedNumArguments, final int actualNumArguments) {
            if (actualNumArguments != expectedNumArguments) {
                throw PrimitiveFailed.throwBadNumberOfArgumentsInInterpreter();
            }
        }

        public static final boolean hasShortcutFallback(final NativeObject selector, final ClassObject lookupClass) {
            return lookupClass.lookupInMethodDictSlow(selector) == null && lookupClass.getDNUShortcutArityMask() != 0;
        }

        public static final boolean isSameLookupClass(final Node node, final Object receiver, final ClassObject lookupClass) {
            return LookupClassGuard.lookupClass(node, receiver) == lookupClass;
        }

        @NeverDefault
        public static final DispatchDirectNaryNode create(final NativeObject selector, final LookupClassGuard guard) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            return create(selector, receiverClass, false, true);
        }

        @NeverDefault
        public static final DispatchDirectNaryNode create(final CompiledCodeObject method, final LookupClassGuard guard) {
            final ClassObject receiverClass = guard.getSqueakClassInternal(null);
            final Assumption[] assumptions = DispatchUtils.createAssumptions(receiverClass, method, null, DispatchTarget.forMethod(method));
            return create(assumptions, method);
        }

        /** Creates a node that calls the given method, independent of any lookup. */
        @NeverDefault
        public static final DispatchDirectNaryNode createForMethod(final CompiledCodeObject method) {
            return create(new Assumption[]{method.getCallTargetStable()}, method);
        }

        /**
         * Creates a node for a send whose lookup starts in the given class, which is not
         * necessarily the class of the receiver (super sends). Such a send never uses a DNU
         * shortcut, so that the message of a failed lookup records the lookup class.
         */
        @NeverDefault
        public static final DispatchDirectNaryNode create(final NativeObject selector, final ClassObject lookupClass) {
            return create(selector, lookupClass, false, false);
        }

        @NeverDefault
        public static final DispatchDirectNaryNode create(final NativeObject selector, final ClassObject lookupClass, final boolean canPrimFail, final boolean allowShortcuts) {
            final Object lookupResult = lookupClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, lookupClass, lookupResult, DispatchTarget.ANY_NUM_ARGS, canPrimFail, allowShortcuts);
            return create(DispatchUtils.createAssumptions(lookupClass, lookupResult, selector, target), selector, target, canPrimFail);
        }

        static final DispatchDirectNaryNode create(final Assumption[] assumptions, final NativeObject selector, final DispatchTarget target) {
            return create(assumptions, selector, target, false);
        }

        static final DispatchDirectNaryNode create(final Assumption[] assumptions, final NativeObject selector, final DispatchTarget target, final boolean canPrimFail) {
            return switch (target.kind()) {
                case METHOD -> create(assumptions, target.method());
                case MESSAGE_FALLBACK -> new DispatchDirectMessageFallbackNaryNode(assumptions, selector, target.method(), target.lookupClasses());
                case SHORTCUT_FALLBACK -> throw CompilerDirectives.shouldNotReachHere("The number of arguments is only known on execute");
                case UNRESOLVED_FALLBACK -> DispatchDirectUnresolvedFallbackNaryNodeGen.create(assumptions, selector, target.lookupClasses()[0], canPrimFail);
                case OBJECT_AS_METHOD -> new DispatchDirectObjectAsMethodNaryNode(assumptions, selector, target.targetObject());
                case BAD_ARGUMENTS -> throw SqueakException.create("Number of arguments is checked on execute");
            };
        }

        private static DispatchDirectNaryNode create(final Assumption[] assumptions, final CompiledCodeObject method) {
            // Cannot check argument count here (actual count of arguments only known when called).
            if (method.hasPrimitive()) {
                final AbstractPrimitiveNode primitiveNode = PrimitiveNodeFactory.getOrCreateIndexedOrNamed(method);
                if (primitiveNode != null) {
                    return new DispatchDirectPrimitiveNaryNode(assumptions, method, primitiveNode);
                }
                DispatchUtils.logMissingPrimitive(null, method);
            }
            return new DispatchDirectMethodNaryNode(assumptions, method);
        }

    }

    static final class DispatchDirectPrimitiveNaryNode extends DispatchDirectNaryNode {
        private final int numArguments;
        @Child private DispatchPrimitiveNode primitiveNode;
        @Child private DispatchDirectPrimitiveFallbackNaryNode dispatchFallbackNode;

        DispatchDirectPrimitiveNaryNode(final Assumption[] assumptions, final CompiledCodeObject method, final AbstractPrimitiveNode primitiveNode) {
            super(assumptions);
            numArguments = method.getNumArgs();
            this.primitiveNode = DispatchPrimitiveNode.create(primitiveNode, numArguments);
            dispatchFallbackNode = DispatchDirectPrimitiveFallbackNaryNodeGen.create(method);
        }

        @Override
        public void checkNumArguments(final Object[] arguments) {
            checkNumArguments(numArguments, arguments.length);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            try {
                return primitiveNode.execute(frame, receiver, arguments);
            } catch (final PrimitiveFailed pf) {
                DispatchUtils.logPrimitiveFailed(primitiveNode);
                return dispatchFallbackNode.execute(frame, receiver, arguments, pf);
            }
        }
    }

    public abstract static class DispatchPrimitiveNode extends AbstractNode {
        @Child protected AbstractPrimitiveNode primitiveNode;
        private final boolean needsFrame;

        private DispatchPrimitiveNode(final AbstractPrimitiveNode primitiveNode) {
            this.primitiveNode = primitiveNode;
            this.needsFrame = primitiveNode.needsFrame();
        }

        public abstract Object execute(VirtualFrame frame, Object receiver, Object[] arguments);

        public final boolean needsFrame() {
            return needsFrame;
        }

        public static final DispatchPrimitiveNode createOrNull(final long primitiveIndex, final int numArgs) {
            return createOrNull(PrimitiveNodeFactory.getOrCreateIndexed(MiscUtils.toIntExact(primitiveIndex), 1 + numArgs), numArgs);
        }

        public static DispatchPrimitiveNode createOrNull(final CompiledCodeObject method) {
            return createOrNull(PrimitiveNodeFactory.getOrCreateIndexedOrNamed(method), method.getNumArgs());
        }

        private static DispatchPrimitiveNode createOrNull(final AbstractPrimitiveNode primitiveNode, final int numArgs) {
            if (primitiveNode == null) {
                return null;
            } else {
                return create(primitiveNode, numArgs);
            }
        }

        public static DispatchPrimitiveNode create(final AbstractPrimitiveNode primitiveNode, final int numArgs) {
            return switch (numArgs) {
                case 0 -> new DispatchPrimitiveNode.DispatchPrimitive0Node(primitiveNode);
                case 1 -> new DispatchPrimitiveNode.DispatchPrimitive1Node(primitiveNode);
                case 2 -> new DispatchPrimitiveNode.DispatchPrimitive2Node(primitiveNode);
                case 3 -> new DispatchPrimitiveNode.DispatchPrimitive3Node(primitiveNode);
                case 4 -> new DispatchPrimitiveNode.DispatchPrimitive4Node(primitiveNode);
                case 5 -> new DispatchPrimitiveNode.DispatchPrimitive5Node(primitiveNode);
                case 6 -> new DispatchPrimitiveNode.DispatchPrimitive6Node(primitiveNode);
                case 7 -> new DispatchPrimitiveNode.DispatchPrimitive7Node(primitiveNode);
                case 8 -> new DispatchPrimitiveNode.DispatchPrimitive8Node(primitiveNode);
                case 9 -> new DispatchPrimitiveNode.DispatchPrimitive9Node(primitiveNode);
                case 10 -> new DispatchPrimitiveNode.DispatchPrimitive10Node(primitiveNode);
                case 11 -> new DispatchPrimitiveNode.DispatchPrimitive11Node(primitiveNode);
                default -> throw SqueakException.create("Unexpected number of arguments " + numArgs);
            };
        }

        /** Creates a placeholder that marks a primitive node as not yet looked up. */
        public static DispatchPrimitiveNode createUninitializedMarker() {
            return new DispatchPrimitive0Node(new UninitializedPrimitiveNode());
        }

        private static final class UninitializedPrimitiveNode extends AbstractPrimitiveNode {
        }

        public static final class DispatchPrimitive0Node extends DispatchPrimitiveNode {
            private DispatchPrimitive0Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 0;
                return ((Primitive0) primitiveNode).execute(frame, receiver);
            }

            public Object execute(final VirtualFrame frame, final Object receiver) {
                return ((Primitive0) primitiveNode).execute(frame, receiver);
            }
        }

        public static final class DispatchPrimitive1Node extends DispatchPrimitiveNode {
            private DispatchPrimitive1Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 1;
                return ((Primitive1) primitiveNode).execute(frame, receiver, args[0]);
            }

            public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1) {
                return ((Primitive1) primitiveNode).execute(frame, receiver, arg1);
            }
        }

        public static final class DispatchPrimitive2Node extends DispatchPrimitiveNode {
            private DispatchPrimitive2Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
                assert arguments.length == 2;
                return ((Primitive2) primitiveNode).execute(frame, receiver, arguments[0], arguments[1]);
            }

            public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2) {
                return ((Primitive2) primitiveNode).execute(frame, receiver, arg1, arg2);
            }
        }

        public static final class DispatchPrimitive3Node extends DispatchPrimitiveNode {
            private DispatchPrimitive3Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 3;
                return ((Primitive3) primitiveNode).execute(frame, receiver, args[0], args[1], args[2]);
            }

            public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3) {
                return ((Primitive3) primitiveNode).execute(frame, receiver, arg1, arg2, arg3);
            }
        }

        public static final class DispatchPrimitive4Node extends DispatchPrimitiveNode {
            private DispatchPrimitive4Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 4;
                return ((Primitive4) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3]);
            }

            public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4) {
                return ((Primitive4) primitiveNode).execute(frame, receiver, arg1, arg2, arg3, arg4);
            }
        }

        public static final class DispatchPrimitive5Node extends DispatchPrimitiveNode {
            private DispatchPrimitive5Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 5;
                return ((Primitive5) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4]);
            }

            public Object execute(final VirtualFrame frame, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
                return ((Primitive5) primitiveNode).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
            }
        }

        private static final class DispatchPrimitive6Node extends DispatchPrimitiveNode {
            private DispatchPrimitive6Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 6;
                return ((Primitive6) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5]);
            }
        }

        private static final class DispatchPrimitive7Node extends DispatchPrimitiveNode {
            private DispatchPrimitive7Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 7;
                return ((Primitive7) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5], args[6]);
            }
        }

        private static final class DispatchPrimitive8Node extends DispatchPrimitiveNode {
            private DispatchPrimitive8Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 8;
                return ((Primitive8) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5], args[6], args[7]);
            }
        }

        private static final class DispatchPrimitive9Node extends DispatchPrimitiveNode {
            private DispatchPrimitive9Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 9;
                return ((Primitive9) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5], args[6], args[7], args[8]);
            }
        }

        private static final class DispatchPrimitive10Node extends DispatchPrimitiveNode {
            private DispatchPrimitive10Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 10;
                return ((Primitive10) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5], args[6], args[7], args[8], args[9]);
            }
        }

        private static final class DispatchPrimitive11Node extends DispatchPrimitiveNode {
            private DispatchPrimitive11Node(final AbstractPrimitiveNode primitiveNode) {
                super(primitiveNode);
            }

            @Override
            public Object execute(final VirtualFrame frame, final Object receiver, final Object[] args) {
                assert args.length == 11;
                return ((Primitive11) primitiveNode).execute(frame, receiver, args[0], args[1], args[2], args[3], args[4], args[5], args[6], args[7], args[8], args[9], args[10]);
            }
        }
    }

    abstract static class DispatchDirectPrimitiveFallbackNaryNode extends AbstractNode {
        protected final CompiledCodeObject method;

        DispatchDirectPrimitiveFallbackNaryNode(final CompiledCodeObject method) {
            this.method = method;
        }

        protected abstract Object execute(VirtualFrame frame, Object receiver, Object[] arguments, PrimitiveFailed pf);

        @Specialization
        protected static final Object doFallback(final VirtualFrame frame, final Object receiver, final Object[] arguments, final PrimitiveFailed pf,
                        @Bind final Node node,
                        @Cached("create(method)") final HandlePrimitiveFailedNode handlePrimitiveFailedNode,
                        @Cached("create(method.getCallTarget())") final DirectCallNode callNode) {
            handlePrimitiveFailedNode.execute(node, pf);
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arguments));
        }
    }

    static final class DispatchDirectMethodNaryNode extends DispatchDirectNaryNode {
        private final int numArguments;
        @Child private DirectCallNode callNode;

        DispatchDirectMethodNaryNode(final Assumption[] assumptions, final CompiledCodeObject method) {
            super(assumptions);
            numArguments = method.getNumArgs();
            callNode = DirectCallNode.create(method.getCallTarget());
        }

        @Override
        protected void checkNumArguments(final Object[] arguments) {
            checkNumArguments(numArguments, arguments.length);
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            return callNode.call(FrameAccess.newWith(frame, null, receiver, arguments));
        }
    }

    static final class DispatchDirectMessageFallbackNaryNode extends DispatchDirectNaryNode {
        private final NativeObject selector;
        @CompilationFinal(dimensions = 1) private final ClassObject[] lookupClasses;
        @Child private DirectCallNode callNode;
        @Child private CreateMessageNode createMessageNode = CreateMessageNodeGen.create();

        DispatchDirectMessageFallbackNaryNode(final Assumption[] assumptions, final NativeObject selector, final CompiledCodeObject fallbackMethod, final ClassObject[] lookupClasses) {
            super(assumptions);
            this.selector = selector;
            this.lookupClasses = lookupClasses;
            callNode = DirectCallNode.create(fallbackMethod.getCallTarget());
        }

        @Override
        protected void checkNumArguments(final Object[] arguments) {
            // nothing to do
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            final PointersObject message = createMessageNode.executeExploded(selector, lookupClasses, arguments);
            return callNode.call(FrameAccess.newMessageFallbackWith(frame, receiver, message));
        }
    }

    /**
     * With DNU shortcuts, the fallback method of a failed lookup depends on the number of
     * arguments, which a send site with an arbitrary number of arguments only knows when it is
     * called. This node caches a direct call per argument count (0..3 for shortcuts, 4+ for
     * {@code doesNotUnderstand:}/{@code cannotInterpret:}).
     */
    @GenerateInline(false)
    @ImportStatic(SqueakImageContext.class)
    abstract static class DispatchDirectUnresolvedFallbackNaryNode extends DispatchDirectNaryNode {
        protected final NativeObject selector;
        protected final ClassObject lookupClass;
        private final boolean canPrimFail;
        private final int shortcutArityMask;

        DispatchDirectUnresolvedFallbackNaryNode(final Assumption[] assumptions, final NativeObject selector, final ClassObject lookupClass, final boolean canPrimFail) {
            super(assumptions);
            this.selector = selector;
            this.lookupClass = lookupClass;
            this.canPrimFail = canPrimFail;
            shortcutArityMask = lookupClass.getDNUShortcutArityMask();
        }

        @Override
        protected final void checkNumArguments(final Object[] arguments) {
            // nothing to do
        }

        @Idempotent
        protected final boolean hasShortcut(final int arity) {
            return arity <= SqueakImageContext.MAX_DNU_SHORTCUT_ARITY && (shortcutArityMask & (1 << arity)) != 0;
        }

        protected final Assumption createShortcutAssumption(final int cachedArity, final DispatchFailureResult cachedResult) {
            if (!cachedResult.isShortcut()) {
                return Assumption.NEVER_VALID;
            }
            final SqueakImageContext image = lookupClass.getImage();
            return image.getLookupAssumption(lookupClass, image.getDNUShortcutSelector(cachedArity), cachedResult.fallbackMethod());
        }

        protected final Assumption createMessageFallbackAssumption(final DispatchFailureResult cachedResult) {
            return lookupClass.getImage().getLookupAssumption(lookupClass, selector, null, cachedResult.fallbackMethod(), false);
        }

        @Specialization(guards = {"arguments.length <= MAX_DNU_SHORTCUT_ARITY", "arguments.length == cachedArity", "hasShortcut(cachedArity)", "cachedResult.isShortcut()"}, assumptions = {
                        "cachedResult.fallbackMethod().getCallTargetStable()", "createShortcutAssumption(cachedArity, cachedResult)"}, limit = "4")
        protected final Object doShortcut(final VirtualFrame frame, final Object receiver, final Object[] arguments,
                        @Cached("arguments.length") final int cachedArity,
                        @SuppressWarnings("unused") @Cached("lookupClass.resolveDispatchFailure(selector, cachedArity)") final DispatchFailureResult cachedResult,
                        @Cached("create(cachedResult.fallbackMethod().getCallTarget())") final DirectCallNode callNode) {
            return callNode.call(switch (cachedArity) {
                case 0 -> FrameAccess.newWith(frame, null, receiver, selector);
                case 1 -> FrameAccess.newWith(frame, null, receiver, arguments[0], selector);
                case 2 -> FrameAccess.newWith(frame, null, receiver, arguments[0], arguments[1], selector);
                case 3 -> FrameAccess.newWith(frame, null, receiver, arguments[0], arguments[1], arguments[2], selector);
                default -> throw CompilerDirectives.shouldNotReachHere("Shortcuts have a maximum arity of 3");
            });
        }

        @Specialization(guards = "!hasShortcut(arguments.length)", assumptions = {"cachedResult.fallbackMethod().getCallTargetStable()",
                        "createMessageFallbackAssumption(cachedResult)"})
        protected final Object doMessageFallback(final VirtualFrame frame, final Object receiver, final Object[] arguments,
                        @Cached(value = "lookupClass.resolveDispatchFailure(selector)", neverDefault = true) final DispatchFailureResult cachedResult,
                        @Cached final CreateMessageNode createMessageNode,
                        @Cached("create(cachedResult.fallbackMethod().getCallTarget())") final DirectCallNode callNode) {
            final PointersObject message = createMessageNode.executeExploded(selector, cachedResult.lookupClasses(), arguments);
            return callNode.call(FrameAccess.newMessageFallbackWith(frame, receiver, message));
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = {"doShortcut", "doMessageFallback"})
        protected final Object doMegamorphic(final VirtualFrame frame, final Object receiver, final Object[] arguments,
                        @Cached final DispatchResolvedNaryNode dispatchNode) {
            return dispatchNode.execute(frame, canPrimFail, true, selector, receiver, arguments, lookupClass, lookupClass.getImage().lookup(lookupClass, selector));
        }
    }

    static final class DispatchDirectObjectAsMethodNaryNode extends DispatchDirectNaryNode {
        private final NativeObject selector;
        private final Object targetObject;
        @Child private Dispatch3Node runWithInNode;

        DispatchDirectObjectAsMethodNaryNode(final Assumption[] assumptions, final NativeObject selector, final Object targetObject) {
            super(assumptions);
            this.selector = selector;
            this.targetObject = targetObject;
            runWithInNode = Dispatch3Node.create(SqueakImageContext.getSlow().runWithInSelector);
        }

        @Override
        public void checkNumArguments(final Object[] arguments) {
            // nothing to do
        }

        @Override
        public Object execute(final VirtualFrame frame, final Object receiver, final Object[] arguments) {
            return runWithInNode.execute(frame, targetObject, selector, getContext().asArrayOfObjects(arguments), receiver);
        }
    }

    @GenerateInline(false)
    public abstract static class DispatchIndirectNaryNode extends AbstractNode {
        public abstract Object execute(VirtualFrame frame, boolean canPrimFail, NativeObject selector, Object receiver, Object[] arguments);

        @Specialization
        protected static final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object[] arguments,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode,
                        @Cached final DispatchResolvedNaryNode dispatchNode) {
            final ClassObject receiverClass = classNode.executeLookup(node, receiver);
            final Object lookupResult = getContext(node).lookup(receiverClass, selector);
            return dispatchNode.execute(frame, canPrimFail, selector, receiver, arguments, receiverClass, lookupResult);
        }

        /** Dispatches the result of a method lookup with an indirect call. */
        @GenerateInline(false)
        public abstract static class DispatchResolvedNaryNode extends AbstractNode {
            @Child private Dispatch3Node oamDispatchNode;

            @NeverDefault
            public static DispatchResolvedNaryNode create() {
                return DispatchResolvedNaryNodeGen.create();
            }

            public final Object execute(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object[] arguments,
                            final ClassObject receiverClass, final Object lookupResult) {
                return execute(frame, canPrimFail, true, selector, receiver, arguments, receiverClass, lookupResult);
            }

            public final Object executeInClass(final VirtualFrame frame, final boolean canPrimFail, final NativeObject selector, final Object receiver, final Object[] arguments,
                            final ClassObject lookupClass, final Object lookupResult) {
                final boolean allowShortcuts = lookupResult instanceof MethodCacheEntry && LookupClassGuard.lookupClass(this, receiver) == lookupClass;
                return execute(frame, canPrimFail, allowShortcuts, selector, receiver, arguments, lookupClass, lookupResult);
            }

            public abstract Object execute(VirtualFrame frame, boolean canPrimFail, boolean allowShortcuts, NativeObject selector, Object receiver, Object[] arguments,
                            ClassObject receiverClass, Object lookupResult);

            @Specialization
            protected final Object doIndirect(final VirtualFrame frame, final boolean canPrimFail, final boolean allowShortcuts, final NativeObject selector, final Object receiver,
                            final Object[] arguments, final ClassObject receiverClass, final Object lookupResult,
                            @Cached final ResolveMethodNode methodNode,
                            @Cached final TryPrimitiveNaryNode tryPrimitiveNode,
                            @Cached final CreateFrameArgumentsForIndirectCallNaryNode argumentsNode,
                            @Cached final IndirectCallNode callNode) {
                CompilerAsserts.partialEvaluationConstant(canPrimFail);
                assert lookupResult != null : "Failed lookups are passed as MethodCacheEntry (see SqueakImageContext#lookup)";
                if (!(lookupResult instanceof CompiledCodeObject) && !(lookupResult instanceof MethodCacheEntry)) {
                    return dispatchObjectAsMethod(frame, selector, receiver, arguments, lookupResult);
                }
                final Object resolved = methodNode.execute(this, arguments.length, canPrimFail, allowShortcuts, selector, receiverClass, lookupResult);
                final CompiledCodeObject method;
                if (resolved instanceof final CompiledCodeObject foundMethod) {
                    /* Only methods that the lookup found have a primitive that matches the arguments of the send. */
                    final Object result = tryPrimitiveNode.execute(frame, foundMethod, receiver, arguments);
                    if (result != null) {
                        return result;
                    }
                    method = foundMethod;
                } else {
                    method = ((DispatchFailureResult) resolved).fallbackMethod();
                }
                return callNode.call(method.getCallTarget(), argumentsNode.execute(this, frame, receiver, arguments, resolved, selector));
            }

            private Object dispatchObjectAsMethod(final VirtualFrame frame, final NativeObject selector, final Object receiver, final Object[] arguments, final Object targetObject) {
                if (oamDispatchNode == null) {
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    oamDispatchNode = insert(Dispatch3Node.create(getContext().runWithInSelector));
                }
                return oamDispatchNode.execute(frame, targetObject, selector, getContext().asArrayOfObjects(arguments), receiver);
            }
        }

        @GenerateInline(false)
        @GenerateUncached
        @ImportStatic(PrimitiveNodeFactory.class)
        public abstract static class TryPrimitiveNaryNode extends AbstractNode {

            public static final Object executeUncached(final VirtualFrame frame, final CompiledCodeObject method, final Object receiver, final Object[] arguments) {
                return TryPrimitiveNaryNodeGen.getUncached().execute(frame, method, receiver, arguments);
            }

            public abstract Object execute(VirtualFrame frame, CompiledCodeObject method, Object receiver, Object[] arguments);

            @SuppressWarnings("unused")
            @Specialization(guards = "method.getPrimitiveNodeOrNull() == null")
            protected static final Object doNoPrimitive(final CompiledCodeObject method, final Object receiver, final Object[] arguments) {
                return null;
            }

            @Specialization(guards = {"method == cachedMethod", "dispatchPrimitiveNode != null"}, limit = "INDIRECT_PRIMITIVE_CACHE_LIMIT")
            protected static final Object doCached(final VirtualFrame frame, @SuppressWarnings("unused") final CompiledCodeObject method, final Object receiver, final Object[] arguments,
                            @Bind final Node node,
                            @SuppressWarnings("unused") @Cached("method") final CompiledCodeObject cachedMethod,
                            @Cached("createOrNull(cachedMethod)") final DispatchPrimitiveNode dispatchPrimitiveNode,
                            @Cached final InlinedBranchProfile primitiveFailedProfile) {
                try {
                    return dispatchPrimitiveNode.execute(frame, receiver, arguments);
                } catch (final PrimitiveFailed pf) {
                    primitiveFailedProfile.enter(node);
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }

            @Specialization(replaces = {"doNoPrimitive", "doCached"})
            protected static final Object doUncached(final VirtualFrame frame, final CompiledCodeObject method, final Object receiver, final Object[] arguments,
                            @Bind final Node node,
                            @Cached final InlinedConditionProfile needsFrameProfile) {
                final DispatchPrimitiveNode primitiveNode = method.getPrimitiveNodeOrNull();
                if (primitiveNode != null) {
                    final MaterializedFrame frameOrNull = needsFrameProfile.profile(node, primitiveNode.needsFrame()) ? frame.materialize() : null;
                    return tryPrimitive(primitiveNode, frameOrNull, node, method, receiver, arguments);
                } else {
                    return null;
                }
            }

            @TruffleBoundary
            private static Object tryPrimitive(final DispatchPrimitiveNode primitiveNode, final MaterializedFrame frame, final Node node, final CompiledCodeObject method, final Object receiver,
                            final Object[] arguments) {
                try {
                    return primitiveNode.execute(frame, receiver, arguments);
                } catch (final PrimitiveFailed pf) {
                    DispatchUtils.handlePrimitiveFailedIndirect(node, method, pf);
                    return null;
                }
            }
        }

        @GenerateInline
        @GenerateCached(false)
        public abstract static class CreateFrameArgumentsForIndirectCallNaryNode extends AbstractCreateFrameArgumentsForIndirectCallNode {
            public abstract Object[] execute(Node node, VirtualFrame senderFrame, Object receiver, Object[] arguments, Object resolvedTarget, NativeObject selector);

            @Specialization
            @SuppressWarnings("unused")
            protected static final Object[] doMethod(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                            final CompiledCodeObject method, final NativeObject selector) {
                return FrameAccess.newWith(senderFrame, null, receiver, arguments);
            }

            @Specialization(guards = {"result.isShortcut()", "arguments.length == cachedArity"}, limit = "1")
            @SuppressWarnings("unused")
            protected static final Object[] doShortcutCached(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                            final DispatchFailureResult result, final NativeObject selector,
                            @Cached("arguments.length") final int cachedArity) {
                return createShortcutArguments(senderFrame, receiver, arguments, selector, cachedArity);
            }

            @Specialization(guards = "result.isShortcut()", replaces = "doShortcutCached")
            @SuppressWarnings("unused")
            protected static final Object[] doShortcutGeneric(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                            final DispatchFailureResult result, final NativeObject selector) {
                return createShortcutArguments(senderFrame, receiver, arguments, selector, arguments.length);
            }

            @Specialization(guards = "!result.isShortcut()")
            protected static final Object[] doMessageFallback(final Node node, final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                            final DispatchFailureResult result, final NativeObject selector,
                            @Bind final SqueakImageContext image,
                            @Cached final InlinedConditionProfile isNestedProfile,
                            @Cached(inline = false) final AbstractPointersObjectWriteNode writeNode) {
                return newMessage(node, senderFrame, receiver, arguments, selector, result, image, isNestedProfile, writeNode);
            }

            private static Object[] createShortcutArguments(final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                            final NativeObject selector, final int arity) {
                return switch (arity) {
                    case 0 -> FrameAccess.newWith(senderFrame, null, receiver, selector);
                    case 1 -> FrameAccess.newWith(senderFrame, null, receiver, arguments[0], selector);
                    case 2 -> FrameAccess.newWith(senderFrame, null, receiver, arguments[0], arguments[1], selector);
                    case 3 -> FrameAccess.newWith(senderFrame, null, receiver, arguments[0], arguments[1], arguments[2], selector);
                    default -> throw CompilerDirectives.shouldNotReachHere("Shortcuts have a maximum arity of 3");
                };
            }
        }
    }
}
