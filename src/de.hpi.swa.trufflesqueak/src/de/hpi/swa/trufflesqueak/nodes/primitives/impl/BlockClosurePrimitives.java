/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.primitives.impl;

import java.util.List;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.ReportPolymorphism;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectCopyIntoObjectArrayNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode.AbstractPrimitiveWithFrameNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

public final class BlockClosurePrimitives extends AbstractPrimitiveFactoryHolder {

    public abstract static class AbstractClosurePrimitiveNode extends AbstractPrimitiveWithFrameNode {
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {201, 221, /* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue0Node extends AbstractClosurePrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 0"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 0, cachedNumCopied);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 0", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 0);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {202, /* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue1Node extends AbstractClosurePrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 1"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 1, cachedNumCopied);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 1", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 1);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {203, /* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue2Node extends AbstractClosurePrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 2"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 2, cachedNumCopied);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 2", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 2);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    // --- Arity 3 ---

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {204, /* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue3Node extends AbstractClosurePrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 3"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 3, cachedNumCopied);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 3", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 3);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {205, /* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue4Node extends AbstractClosurePrimitiveNode implements Primitive4WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 4"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 4, cachedNumCopied);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3, arg4);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 4", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 4);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3, arg4);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {/* FULL=> */ 207, 209})
    public abstract static class PrimClosureValue5Node extends AbstractClosurePrimitiveNode implements Primitive5WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedBlock.getBlockNumArgs() == 5"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        final Object arg5,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 5, cachedNumCopied);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3, arg4, arg5);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == 5", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                        final Object arg5,
                        @Cached final IndirectCallNode indirectCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), 5);
            FrameAccess.fillClosureTemplateWith(closureArgs, arg1, arg2, arg3, arg4, arg5);
            return indirectCallNode.call(closure.getCompiledBlock().getCallTarget(), closureArgs);
        }
    }

    // --- N-ary (With Args) ---

    @GenerateNodeFactory
    @SqueakPrimitive(indices = {206, 222, /* FULL=> */ 208})
    public abstract static class PrimClosureValueWithArgsNode extends AbstractClosurePrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = {"closure.getCompiledBlockOrNull() == cachedBlock", "cachedBlock != null", "cachedNumArgs == sizeNode.execute(node, argArray)"}, //
                        assumptions = {"cachedBlock.getCallTargetStable()"}, limit = "INLINE_BLOCK_CACHE_LIMIT")
        protected static final Object doValueDirect(final VirtualFrame frame, final BlockClosureObject closure, final ArrayObject argArray,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Shared("sizeNode") @Cached final SqueakObjectSizeNode sizeNode,
                        @SuppressWarnings("unused") @Cached("closure.getCompiledBlockOrNull()") final CompiledCodeObject cachedBlock,
                        @Cached("closure.getNumArgs()") final int cachedNumArgs,
                        @Cached("closure.getNumCopied()") final int cachedNumCopied,
                        @Shared("copyIntoNode") @Cached("createForFrameArguments()") final ArrayObjectCopyIntoObjectArrayNode copyIntoNode,
                        @Cached("create(cachedBlock.getCallTarget())") final DirectCallNode directCallNode) {
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplateUnrolled(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), cachedNumArgs, cachedNumCopied);
            copyIntoNode.execute(closureArgs, argArray);
            return directCallNode.call(closureArgs);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"closure.getNumArgs() == sizeNode.execute(node, argArray)", "closure.hasCompiledBlock()"}, replaces = "doValueDirect")
        protected static final Object doValueIndirect(final VirtualFrame frame, final BlockClosureObject closure, final ArrayObject argArray,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Shared("sizeNode") @Cached final SqueakObjectSizeNode sizeNode,
                        @Shared("copyIntoNode") @Cached("createForFrameArguments()") final ArrayObjectCopyIntoObjectArrayNode copyIntoNode,
                        @Cached final IndirectCallNode indirectCallNode) {
            final CompiledCodeObject block = closure.getCompiledBlock();
            final Object[] closureArgs = FrameAccess.newClosureArgumentsTemplate(closure, FrameAccess.getOrCreateContextWithoutFrame(frame), closure.getNumArgs());
            copyIntoNode.execute(closureArgs, argArray);
            return indirectCallNode.call(block.getCallTarget(), closureArgs);
        }
    }

    @Override
    public List<NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return List.copyOf(BlockClosurePrimitivesFactory.getFactories());
    }
}
