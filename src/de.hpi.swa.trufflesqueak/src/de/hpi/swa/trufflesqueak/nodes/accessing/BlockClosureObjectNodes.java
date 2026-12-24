/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.accessing;

import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.BLOCK_CLOSURE;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;

public final class BlockClosureObjectNodes {
    @GenerateInline
    @GenerateUncached
    @GenerateCached(false)
    @ImportStatic(BLOCK_CLOSURE.class)
    public abstract static class BlockClosureObjectReadNode extends AbstractNode {

        public abstract Object execute(Node node, BlockClosureObject closure, long index);

        @Specialization(guards = "index == OUTER_CONTEXT")
        protected static final AbstractSqueakObject doClosureOuterContext(final BlockClosureObject closure, @SuppressWarnings("unused") final long index) {
            return closure.getOuterContext();
        }

        @Specialization(guards = {"index == START_PC_OR_METHOD", "closure.isABlockClosure()", "closure.hasCompiledBlock()"})
        protected static final long doClosureStartPC(final BlockClosureObject closure, @SuppressWarnings("unused") final long index) {
            return closure.getStartPC();
        }

        @Specialization(guards = {"index == START_PC_OR_METHOD", "closure.isAFullBlockClosure()", "closure.hasCompiledBlock()"})
        protected static final CompiledCodeObject doFullClosureMethod(final BlockClosureObject closure, @SuppressWarnings("unused") final long index) {
            return closure.getCompiledBlock();
        }

        @Specialization(guards = {"index == ARGUMENT_COUNT", "closure.hasNumArgs()"})
        protected static final long doClosureArgumentCount(final BlockClosureObject closure, @SuppressWarnings("unused") final long index) {
            return closure.getNumArgs();
        }

        /* The start pc or method, and the number of arguments of a new closure have not been set yet. */

        @SuppressWarnings("unused")
        @Specialization(guards = {"index == START_PC_OR_METHOD", "!closure.hasCompiledBlock()"})
        protected static final NilObject doClosureWithoutBlock(final BlockClosureObject closure, final long index) {
            return NilObject.SINGLETON;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"index == ARGUMENT_COUNT", "!closure.hasNumArgs()"})
        protected static final NilObject doClosureWithoutArgumentCount(final BlockClosureObject closure, final long index) {
            return NilObject.SINGLETON;
        }

        @Specialization(guards = {"index >= FIRST_COPIED_VALUE", "closure.isABlockClosure()"})
        protected static final Object doClosureCopiedValues(final BlockClosureObject closure, final long index) {
            return closure.getCopiedValue((int) index - BLOCK_CLOSURE.FIRST_COPIED_VALUE);
        }

        @Specialization(guards = {"index == FULL_RECEIVER", "closure.isAFullBlockClosure()"})
        protected static final Object doFullClosureReceiver(final BlockClosureObject closure, @SuppressWarnings("unused") final long index) {
            return closure.getReceiver();
        }

        @Specialization(guards = {"index >= FULL_FIRST_COPIED_VALUE", "closure.isAFullBlockClosure()"})
        protected static final Object doFullClosureCopiedValues(final BlockClosureObject closure, final long index) {
            return closure.getCopiedValue((int) index - BLOCK_CLOSURE.FULL_FIRST_COPIED_VALUE);
        }
    }

    @GenerateInline
    @GenerateUncached
    @GenerateCached(false)
    @ImportStatic(BLOCK_CLOSURE.class)
    public abstract static class BlockClosureObjectWriteNode extends AbstractNode {
        /* The number of arguments of compiled code is limited to four bits. */
        protected static final int MAX_NUM_ARGS = 15;

        public abstract void execute(Node node, BlockClosureObject closure, long index, Object value);

        @Specialization(guards = {"index == OUTER_CONTEXT", "closure.isAFullBlockClosure()"})
        protected static final void doClosureOuterContext(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final ContextObject value) {
            closure.setOuterContext(value);
        }

        @Specialization(guards = {"index == OUTER_CONTEXT", "closure.isABlockClosure()"})
        protected static final void doClosureOuterContextAndReceiver(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final ContextObject value) {
            closure.setOuterContext(value);
            closure.setReceiver(value.getReceiver());
        }

        @Specialization(guards = "index == OUTER_CONTEXT")
        protected static final void doClosureOuterContext(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, @SuppressWarnings("unused") final NilObject value) {
            closure.removeOuterContext();
        }

        @Specialization(guards = {"index == START_PC_OR_METHOD", "closure.isAFullBlockClosure()"})
        protected static final void doClosureStartPC(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final CompiledCodeObject value) {
            closure.setBlock(value);
        }

        /* The method of the outer context is needed to find the code of a BlockClosure. */
        @Specialization(guards = {"index == START_PC_OR_METHOD", "closure.isABlockClosure()", "closure.getOuterContextOrNull() != null"})
        protected static final void doClosureStartPC(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final long value) {
            closure.setStartPC((int) value);
        }

        @Specialization(guards = {"index == ARGUMENT_COUNT", "value >= 0", "value <= MAX_NUM_ARGS"})
        protected static final void doClosureArgumentCount(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final long value) {
            closure.setNumArgs((int) value);
        }

        /* A new closure can be left without a start pc, method, or number of arguments. */

        @SuppressWarnings("unused")
        @Specialization(guards = {"index == START_PC_OR_METHOD", "!closure.hasCompiledBlock()"})
        protected static final void doClosureWithoutBlock(final BlockClosureObject closure, final long index, final NilObject value) {
            /* Nothing to do. */
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"index == ARGUMENT_COUNT", "!closure.hasNumArgs()"})
        protected static final void doClosureWithoutArgumentCount(final BlockClosureObject closure, final long index, final NilObject value) {
            /* Nothing to do. */
        }

        @Specialization(guards = {"index >= FIRST_COPIED_VALUE", "closure.isABlockClosure()"})
        protected static final void doClosureCopiedValues(final BlockClosureObject closure, final long index, final Object value) {
            closure.setCopiedValue((int) index - BLOCK_CLOSURE.FIRST_COPIED_VALUE, value);
        }

        @Specialization(guards = {"index == FULL_RECEIVER", "closure.isAFullBlockClosure()"})
        protected static final void doFullClosureReceiver(final BlockClosureObject closure, @SuppressWarnings("unused") final long index, final Object value) {
            closure.setReceiver(value);
        }

        @Specialization(guards = {"index >= FULL_FIRST_COPIED_VALUE", "closure.isAFullBlockClosure()"})
        protected static final void doFullClosureCopiedValues(final BlockClosureObject closure, final long index, final Object value) {
            closure.setCopiedValue((int) index - BLOCK_CLOSURE.FULL_FIRST_COPIED_VALUE, value);
        }

        @SuppressWarnings("unused")
        @Fallback
        protected static final void doFail(final BlockClosureObject closure, final long index, final Object value) {
            /* An outer context, start pc, method, or number of arguments that cannot be represented. */
            throw PrimitiveFailed.throwBadArgumentInInterpreter();
        }
    }
}
