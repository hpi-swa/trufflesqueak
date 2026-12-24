/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameDescriptor.Builder;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.ContextObject.FrameHandling;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;

/**
 * TruffleSqueak frame argument layout.
 *
 * <pre>
 *                            +---------------------------------+
 * SENDER                  -> | ContextObject                   |
 *                            | nil (end of sender chain)       |
 *                            +---------------------------------+
 * CLOSURE_OR_NULL         -> | BlockClosure / null / OSR Frame |
 *                            +---------------------------------+
 * RECEIVER                -> | Object                          |
 *                            +---------------------------------+
 * ARGUMENTS_START         -> | argument0                       |
 *                            | argument1                       |
 *                            | ...                             |
 *                            | argument(nArgs-1)               |
 *                            | copiedValue1                    |
 *                            | copiedValue2                    |
 *                            | ...                             |
 *                            | copiedValue(nCopied-1)          |
 *                            +---------------------------------+
 * </pre>
 * <p>
 * TruffleSqueak frame slot layout.
 *
 * <pre>
 *                       +---------------------------+
 * thisContext        -> | ContextObject             |
 *                       +---------------------------+
 * instructionPointer -> | int (< 0 if terminated)   |
 *                       +---------------------------+
 * stackPointer       -> | int                       |
 *                       +---------------------------+
 * stackSlots         -> | Object[]                  |
 *                       +---------------------------+
 * </pre>
 */
public final class FrameAccess {

    private static final class ArgumentIndices {
        private static final int SENDER = 0;
        private static final int CLOSURE_OR_NULL = 1;
        private static final int RECEIVER = 2;
        private static final int ARGUMENTS_START = 3;
    }

    private static final class SlotIndices {
        private static final int THIS_CONTEXT = 0;
        private static final int INSTRUCTION_POINTER = 1;
        private static final int STACK_POINTER = 2;
        private static final int STACK_START = 3;
    }

    @CompilationFinal private static boolean bytecodeDSLEnabled;

    private FrameAccess() {
    }

    /**
     * Frame descriptor info and slot layout for frames of the Bytecode DSL interpreter
     * ({@code SqueakBytecodeRootNode}). The Bytecode DSL reserves slot 0 for its bytecode index;
     * the first DSL locals hold the context and the externalized pc and sp, which are packed into
     * a single long slot (sp in the upper half, pc in the lower half) because the generated
     * interpreter only supports the frame slot kinds used for boxing elimination. Unlike legacy
     * frames, slots are not static: stack values may be stored unboxed, so they must be read with
     * {@link Frame#getValue(int)}.
     */
    public static final class DSLFrameInfo {
        public static final int THIS_CONTEXT = 1;
        public static final int PC_AND_SP = 2;
        public static final int STACK_START = 3;
        /** Number of DSL locals preceding the Squeak stack (context, pc and sp). */
        public static final int NUM_RESERVED_LOCALS = 2;

        /** Set in the pc and sp slot if the virtual slots of the frame have been materialized. */
        public static final long MATERIALIZED_FLAG = Long.MIN_VALUE;
        /** Recipe for stack slots that hold the receiver of the frame. */
        public static final Object RECEIVER_RECIPE = new Object();

        @CompilationFinal private CompiledCodeObject code;
        @CompilationFinal private int numStackSlots;
        /**
         * The Bytecode DSL interpreter does not store values into their stack slots if they can be
         * recomputed at any time (the receiver and constants). This table maps the pc of a
         * suspended frame to pairs of stack index and recipe (or constant) for such slots.
         */
        @CompilationFinal private java.util.HashMap<Integer, Object[]> virtualSlots;

        /** Recipe for stack slots that hold a literal of the method. */
        public record LiteralRecipe(int index) {
        }

        public static long encodePCAndSP(final int pc, final int sp) {
            return (long) sp << 32 | pc & 0xFFFFFFFFL;
        }

        public static int decodeSP(final long pcAndSp) {
            return (int) (pcAndSp >>> 32) & Integer.MAX_VALUE;
        }

        /** Root nodes of the Bytecode DSL cannot receive constructor arguments. */
        public void initialize(final CompiledCodeObject theCode, final int theNumStackSlots, final java.util.HashMap<Integer, Object[]> theVirtualSlots) {
            CompilerAsserts.neverPartOfCompilation();
            assert code == null;
            code = theCode;
            numStackSlots = theNumStackSlots;
            virtualSlots = theVirtualSlots;
        }

        /** Returns the value of a stack slot that is not stored in the frame, or null. */
        private Object recomputeStackValue(final Frame frame, final int stackIndex) {
            final Object recipe = findRecipe((int) frame.getLong(PC_AND_SP), stackIndex);
            if (recipe == RECEIVER_RECIPE) {
                return getReceiver(frame);
            } else if (recipe instanceof final LiteralRecipe literal) {
                return code.getAndResolveLiteral(literal.index);
            } else {
                return recipe;
            }
        }

        @TruffleBoundary
        private Object[] entriesAt(final int pc) {
            return virtualSlots.get(pc);
        }

        private void materialize(final Frame frame, final int pc) {
            final Object[] entries = entriesAt(pc);
            if (entries != null) {
                for (int i = 0; i < entries.length; i += 2) {
                    final int stackIndex = (int) entries[i];
                    frame.setObject(STACK_START + stackIndex, recomputeStackValue(frame, stackIndex));
                }
            }
        }

        @TruffleBoundary
        private Object findRecipe(final int pc, final int stackIndex) {
            final Object[] entries = virtualSlots.get(pc);
            if (entries != null) {
                for (int i = 0; i < entries.length; i += 2) {
                    if ((int) entries[i] == stackIndex) {
                        return entries[i + 1];
                    }
                }
            }
            return null;
        }

        public CompiledCodeObject getCode() {
            return code;
        }

        public int getNumStackSlots() {
            return numStackSlots;
        }
    }

    public static void enableBytecodeDSL() {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        bytecodeDSLEnabled = true;
    }

    public static boolean isBytecodeDSLEnabled() {
        return bytecodeDSLEnabled;
    }

    public static boolean isDSLFrame(final Frame frame) {
        return bytecodeDSLEnabled && frame.getFrameDescriptor().getInfo() instanceof DSLFrameInfo;
    }

    public static Object getDSLSlotValue(final Frame frame, final int slotIndex) {
        return frame.getTag(slotIndex) == FrameSlotKind.Illegal.tag ? NilObject.SINGLETON : frame.getValue(slotIndex);
    }

    /**
     * Creates a new {@link FrameDescriptor} according to {@link SlotIndices}.
     */
    public static FrameDescriptor newFrameDescriptor(final CompiledCodeObject code, final int numStackSlots) {
        final int numSlots = SlotIndices.STACK_START + numStackSlots;
        final Builder builder = FrameDescriptor.newBuilder(numSlots).info(code);
        builder.addSlots(numSlots, FrameSlotKind.Static);
        return builder.build();
    }

    public static void copySlotsExceptContext(final MaterializedFrame source, final MaterializedFrame destination) {
        final int start = (isDSLFrame(source) ? DSLFrameInfo.THIS_CONTEXT : SlotIndices.THIS_CONTEXT) + 1;
        source.copyTo(start, destination, start, source.getFrameDescriptor().getNumberOfSlots() - start);
    }

    /* Returns the code object matching the frame's descriptor. */
    public static CompiledCodeObject getCodeObject(final Frame frame) {
        final Object info = frame.getFrameDescriptor().getInfo();
        if (bytecodeDSLEnabled && info instanceof final DSLFrameInfo dslInfo) {
            return dslInfo.code;
        }
        return (CompiledCodeObject) info;
    }

    public static Object getSender(final Frame frame) {
        return ensureValidSender(frame.getArguments()[ArgumentIndices.SENDER]);
    }

    public static Object ensureValidSender(final Object sender) {
        assert sender != null : "Sender should never be null";
        return sender;
    }

    public static ContextObject getSenderContext(final Frame frame) {
        return (ContextObject) getSender(frame);
    }

    public static void setSender(final Frame frame, final Object value) {
        frame.getArguments()[ArgumentIndices.SENDER] = value;
    }

    public static BlockClosureObject getClosure(final Frame frame) {
        return (BlockClosureObject) frame.getArguments()[ArgumentIndices.CLOSURE_OR_NULL];
    }

    public static boolean hasClosure(final Frame frame) {
        return frame.getArguments()[ArgumentIndices.CLOSURE_OR_NULL] instanceof BlockClosureObject;
    }

    public static void setClosure(final Frame frame, final BlockClosureObject closure) {
        frame.getArguments()[ArgumentIndices.CLOSURE_OR_NULL] = closure;
    }

    /*
     * Bytecode OSR: append the parent frame to a copy of the arguments, so that regular argument
     * reads work in OSR frames (including the closure of block activations). Truffle may restore the
     * parent frame several times (e.g., during stack walks), so restoring must not modify the array.
     */
    public static Object[] storeParentFrameInArguments(final VirtualFrame parentFrame) {
        final Object[] parentArguments = parentFrame.getArguments();
        final Object[] arguments = Arrays.copyOf(parentArguments, parentArguments.length + 1);
        arguments[parentArguments.length] = parentFrame;
        return arguments;
    }

    public static Frame restoreParentFrameFromArguments(final Object[] arguments) {
        return (Frame) arguments[arguments.length - 1];
    }

    public static Object getReceiver(final Frame frame) {
        return frame.getArguments()[ArgumentIndices.RECEIVER];
    }

    public static void setReceiver(final Frame frame, final Object receiver) {
        frame.getArguments()[ArgumentIndices.RECEIVER] = receiver;
    }

    public static Object getArgument(final Frame frame, final int index) {
        return frame.getArguments()[ArgumentIndices.RECEIVER + index];
    }

    public static int getReceiverStartIndex() {
        return ArgumentIndices.RECEIVER;
    }

    public static int getArgumentStartIndex() {
        return ArgumentIndices.ARGUMENTS_START;
    }

    /* Not derived from the arguments length, which includes the parent frame in OSR frames. */
    public static int getNumArguments(final Frame frame) {
        final BlockClosureObject closure = getClosure(frame);
        return closure == null ? getCodeObject(frame).getNumArgs() : closure.getNumArgs() + closure.getNumCopied();
    }

    public static Object[] getReceiverAndArguments(final Frame frame) {
        CompilerAsserts.neverPartOfCompilation();
        return Arrays.copyOfRange(frame.getArguments(), getReceiverStartIndex(), getArgumentStartIndex() + getNumArguments(frame));
    }

    public static ContextObject getContext(final Frame frame) {
        if (isDSLFrame(frame)) {
            /* The slot holds the default value of locals (nil) if it has not been initialized. */
            return frame.isObject(DSLFrameInfo.THIS_CONTEXT) && frame.getObject(DSLFrameInfo.THIS_CONTEXT) instanceof final ContextObject context ? context : null;
        }
        return (ContextObject) frame.getObjectStatic(SlotIndices.THIS_CONTEXT);
    }

    public static ContextObject getOrCreateContextWithoutFrame(final VirtualFrame frame) {
        final ContextObject context = getContext(frame);
        if (context == null && (CompilerDirectives.inInterpreter() || isDSLFrame(frame))) {
            /*
             * Frames of the Bytecode DSL interpreter can enter OSR-compiled code without a context
             * (the generated interpreter does not offer a hook before OSR).
             */
            return ContextObject.createVirtual(frame);
        } else {
            assert context != null : "Frames in compiled code must have a context (see StartContextRootNode and AbstractInterpreterNode.tryOSR)";
            return context;
        }
    }

    public static ContextObject getOrCreateContextWithFrame(final VirtualFrame frame) {
        final ContextObject context = FrameAccess.getContext(frame);
        if (context == null && (CompilerDirectives.inInterpreter() || isDSLFrame(frame))) {
            return ContextObject.createMaterialized(frame.materialize());
        } else {
            if (!context.hasTruffleFrame()) {
                context.setTruffleFrame(frame.materialize());
            }
            return context;
        }
    }

    public static boolean hasModifiedSender(final VirtualFrame frame) {
        if (isDSLFrame(frame)) {
            final ContextObject context = getContext(frame);
            return context != null && context.hasModifiedSender();
        }
        /* instanceof instead of a cast plus null check: no deopt path for the cast on every return. */
        return frame.getObjectStatic(SlotIndices.THIS_CONTEXT) instanceof final ContextObject context && context.hasModifiedSender();
    }

    /**
     * Arguments for calling a {@link de.hpi.swa.trufflesqueak.nodes.ResumeContextRootNode}: only
     * the context to resume. The actual Squeak frame is the context's materialized frame.
     */
    public static Object[] newResumeArguments(final ContextObject context) {
        if (bytecodeDSLEnabled && context.getMethodOrBlock().usesBytecodeDSL()) {
            /*
             * Resumption roots of the Bytecode DSL interpreter run in a new frame, which needs the
             * arguments of the context's frame. The context is appended as last argument.
             */
            final Object[] frameArguments = context.getTruffleFrame().getArguments();
            final int length = expectedArgumentSize(getNumArguments(context.getTruffleFrame()));
            final Object[] arguments = Arrays.copyOf(frameArguments, length + 1);
            arguments[length] = context;
            return arguments;
        }
        return new Object[]{context};
    }

    public static ContextObject getResumedContext(final Frame frame) {
        return (ContextObject) frame.getArguments()[0];
    }

    /** See {@link #newResumeArguments(ContextObject)}. */
    public static ContextObject getResumedDSLContext(final Frame frame) {
        return (ContextObject) frame.getArguments()[expectedArgumentSize(getNumArguments(frame))];
    }

    public static void setContext(final Frame frame, final ContextObject context) {
        assert getContext(frame) == null || getContext(frame) == context : "ContextObject already allocated";
        if (isDSLFrame(frame)) {
            frame.setObject(DSLFrameInfo.THIS_CONTEXT, context);
            return;
        }
        frame.setObjectStatic(SlotIndices.THIS_CONTEXT, context);
    }

    public static int getInstructionPointer(final Frame frame) {
        if (isDSLFrame(frame)) {
            return (int) frame.getLong(DSLFrameInfo.PC_AND_SP);
        }
        return frame.getIntStatic(SlotIndices.INSTRUCTION_POINTER);
    }

    public static boolean isDead(final Frame frame) {
        return getInstructionPointer(frame) < ContextObject.NIL_PC_THRESHOLD;
    }

    /**
     * Sets the pc of a frame from the outside (i.e., not by the code that executes in the frame).
     */
    public static void setInstructionPointer(final Frame frame, final int value) {
        if (isDSLFrame(frame)) {
            materializeVirtualSlots(frame);
            final long pcAndSp = frame.getLong(DSLFrameInfo.PC_AND_SP);
            frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.encodePCAndSP(value, DSLFrameInfo.decodeSP(pcAndSp)) | pcAndSp & DSLFrameInfo.MATERIALIZED_FLAG);
            return;
        }
        frame.setIntStatic(SlotIndices.INSTRUCTION_POINTER, value);
    }

    public static int getStackPointer(final Frame frame) {
        if (isDSLFrame(frame)) {
            return DSLFrameInfo.decodeSP(frame.getLong(DSLFrameInfo.PC_AND_SP));
        }
        return frame.getIntStatic(SlotIndices.STACK_POINTER);
    }

    public static void setStackPointer(final Frame frame, final int value) {
        if (isDSLFrame(frame)) {
            materializeVirtualSlots(frame);
            final long pcAndSp = frame.getLong(DSLFrameInfo.PC_AND_SP);
            frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.encodePCAndSP((int) pcAndSp, value) | pcAndSp & DSLFrameInfo.MATERIALIZED_FLAG);
            return;
        }
        frame.setIntStatic(SlotIndices.STACK_POINTER, value);
    }

    @CompilerDirectives.EarlyInline
    public static void externalizePCAndSP(final VirtualFrame frame, final int pc, final int sp) {
        if (isDSLFrame(frame)) {
            /* Stored by the code that executes in the frame: virtual slots stay valid. */
            frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.encodePCAndSP(pc, sp));
            return;
        }
        setInstructionPointer(frame, pc);
        setStackPointer(frame, sp);
    }

    public static int getStackStart() {
        return SlotIndices.STACK_START;
    }

    public static int getNumStackSlots(final Frame frame) {
        if (bytecodeDSLEnabled && frame.getFrameDescriptor().getInfo() instanceof final DSLFrameInfo dslInfo) {
            return dslInfo.numStackSlots;
        }
        return frame.getFrameDescriptor().getNumberOfSlots() - SlotIndices.STACK_START;
    }

    public static boolean slotsAreNotNilled(final Frame frame) {
        return getInstructionPointer(frame) == ContextObject.NIL_PC_STACK_NOT_NIL_VALUE;
    }

    public static void setSlotsAreNilled(final Frame frame) {
        setInstructionPointer(frame, ContextObject.NIL_PC_STACK_NIL_VALUE);
    }

    /**
     * The stack of a dead frame is unreachable. Nil it out here.
     * <p>
     * From Squeak6.0-22104 class comment for Context - eem 4/4/2017 17:45
     * <p>
     * "Contexts refer to the context in which they were created via the sender inst var. An
     * execution stack is made up of a linked list of contexts, linked through their sender inst
     * var. Returning involves returning back to the sender. When a context is returned from, its
     * sender and pc are nilled, and, if the context is still referred to, the virtual machine
     * guarantees to preserve only the arguments after a return."
     */
    private static void clearStackSlots(final Frame frame) {
        assert isDead(frame);
        /*
         * Replace all initialized stack slots with null, removing spurious references from the
         * stack.
         */
        if (slotsAreNotNilled(frame)) {
            setSlotsAreNilled(frame);
            if (isDSLFrame(frame)) {
                /*
                 * Also clear the operand stack of the Bytecode DSL interpreter, which follows the
                 * locals: it may still hold the value that the frame returned.
                 */
                final int numberOfSlots = frame.getFrameDescriptor().getNumberOfSlots();
                for (int slotIndex = DSLFrameInfo.STACK_START; slotIndex < numberOfSlots; slotIndex++) {
                    frame.clear(slotIndex);
                }
                return;
            }
            final FrameDescriptor frameDescriptor = frame.getFrameDescriptor();
            for (int slotIndex = SlotIndices.STACK_START; slotIndex < frameDescriptor.getNumberOfSlots(); slotIndex++) {
                frame.setObjectStatic(slotIndex, null);
            }
        }
    }

    /**
     * Iterates over the live stack objects of a given frame, passing them to the provided actionOrNull.
     * <p>
     * <strong>Important boundary:</strong> The {@code actionOrNull} is strictly applied to objects from
     * the stack start up to the current stack pointer (exclusive). It <em>does not</em> pass
     * objects located at or beyond the stack pointer to the action.
     * <p>
     * <strong>Write Access Required:</strong> If {@code frameHandling} is set to
     * {@link FrameHandling#SCRUB}, this method will modify the frame by nilling out unreachable
     * stack entries (or the entire stack if dead). The {@code frame} must not be read-only when
     * scrubbing is enabled (e.g., it requires {@code READ_WRITE} access).
     *
     * @param frame the frame to inspect (must be writable if scrubbing)
     * @param frameHandling the handling policy (e.g., SCAN or SCRUB)
     * @param actionOrNull the action or {@code null} to perform on each live stack object
     */
    public static void iterateStackObjects(final Frame frame, final FrameHandling frameHandling, final Consumer<Object> actionOrNull) {
        if (isDead(frame)) {
            if (frameHandling == FrameHandling.SCRUB) {
                clearStackSlots(frame);
            }
        } else if (isDSLFrame(frame)) {
            final int numStackSlots = getNumStackSlots(frame);
            final int limit = Integer.min(getStackPointer(frame), numStackSlots);
            for (int i = 0; i < limit; i++) {
                action.accept(getDSLSlotValue(frame, DSLFrameInfo.STACK_START + i));
            }
            /* Nil unreachable stack entries. */
            if (frameHandling == FrameHandling.SCRUB) {
                for (int i = limit; i < numStackSlots; i++) {
                    frame.clear(DSLFrameInfo.STACK_START + i);
                }
            }
        } else {
            /* Iterate defined stack slots only. */
            final int sp = getStackPointer(frame);
            final int slotCount = frame.getFrameDescriptor().getNumberOfSlots();
            final int slotLimit = Integer.min(SlotIndices.STACK_START + sp, slotCount);
            if (actionOrNull != null) {
                for (int slotIndex = SlotIndices.STACK_START; slotIndex < slotLimit; slotIndex++) {
                    actionOrNull.accept(frame.getObjectStatic(slotIndex));
                }
            } else {
                assert frameHandling == FrameHandling.SCRUB : "Must either SCRUB or have an action";
            }
            /* Nil unreachable stack entries. */
            if (frameHandling == FrameHandling.SCRUB) {
                for (int slotIndex = slotLimit; slotIndex < slotCount; slotIndex++) {
                    frame.setObjectStatic(slotIndex, null);
                }
            }
        }
    }

    /**
     * Iterates over the live stack objects of a given frame, allowing the provided function to
     * optionally replace their values.
     * <p>
     * <strong>Important boundary:</strong> This method strictly iterates from the stack start up to
     * the current stack pointer (exclusive). It <em>does not</em> evaluate or replace objects
     * located at or beyond the stack pointer.
     * <p>
     * <strong>Write Access Required:</strong> Because this method explicitly modifies frame slots
     * (either by applying a replacement, or by clearing slots when {@code clearStackSlots} is
     * {@code true} on a dead frame), the {@code frame} must not be a read-only instance under any
     * circumstances (e.g., it requires {@code READ_WRITE} access).
     *
     * @param frame the frame to inspect (must be writable)
     * @param clearStackSlots whether to nil out the stack if the frame is dead
     * @param action a function that returns the replacement object, or null to keep the original
     */
    public static void iterateStackObjectsWithReplacement(final Frame frame, final boolean clearStackSlots, final Function<Object, Object> action) {
        if (isDead(frame)) {
            if (clearStackSlots) {
                clearStackSlots(frame);
            }
        } else if (isDSLFrame(frame)) {
            final int limit = Integer.min(getStackPointer(frame), getNumStackSlots(frame));
            for (int i = 0; i < limit; i++) {
                final int slotIndex = DSLFrameInfo.STACK_START + i;
                if (frame.getTag(slotIndex) == FrameSlotKind.Object.tag) {
                    final Object replacement = action.apply(frame.getObject(slotIndex));
                    if (replacement != null) {
                        frame.setObject(slotIndex, replacement);
                    }
                }
            }
        } else {
            /* Iterate defined stack slots only. */
            final int sp = getStackPointer(frame);
            final FrameDescriptor frameDescriptor = frame.getFrameDescriptor();
            final int slotCount = frameDescriptor.getNumberOfSlots();
            final int slotLimit = Integer.min(SlotIndices.STACK_START + sp, slotCount);
            for (int slotIndex = SlotIndices.STACK_START; slotIndex < slotLimit; slotIndex++) {
                final Object replacement = action.apply(frame.getObjectStatic(slotIndex));
                if (replacement != null) {
                    frame.setObjectStatic(slotIndex, replacement);
                }
            }
        }
    }

    /**
     * Resolves any forwarding pointers stored in a resumed frame's receiver, arguments, copied
     * values, and live stack slots. The sender and the closure are skipped because contexts and
     * closures are never forwarded.
     *
     * @param frame the materialized frame to update (must be writable)
     */
    @TruffleBoundary
    public static void resolveForwardingPointers(final MaterializedFrame frame) {
        assert getContext(frame) == null || getContext(frame).isNotForwarded();
        final Object[] arguments = frame.getArguments();
        for (int i = getReceiverStartIndex(); i < arguments.length; i++) {
            arguments[i] = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(arguments[i]);
        }
        iterateStackObjectsWithReplacement(frame, false,
                        value -> value instanceof final AbstractSqueakObjectWithClassAndHash obj && !obj.isNotForwarded() ? obj.resolveForwardingPointer() : null);
    }

    /**
     * Stores the values of all virtual slots (see DSLFrameInfo) into the frame before the frame
     * is modified from the outside, because the recipes are only valid for the state in which the
     * code of the frame has left it. Afterwards, the frame is marked so that its slots are used.
     */
    private static void materializeVirtualSlots(final Frame frame) {
        if (frame.getFrameDescriptor().getInfo() instanceof final DSLFrameInfo info && info.virtualSlots != null && frame.isLong(DSLFrameInfo.PC_AND_SP)) {
            final long pcAndSp = frame.getLong(DSLFrameInfo.PC_AND_SP);
            if (pcAndSp >= 0) {
                info.materialize(frame, (int) pcAndSp);
                frame.setLong(DSLFrameInfo.PC_AND_SP, pcAndSp | DSLFrameInfo.MATERIALIZED_FLAG);
            }
        }
    }

    public static Object getStackValue(final Frame frame, final int sp) {
        if (bytecodeDSLEnabled && frame.getFrameDescriptor().getInfo() instanceof final DSLFrameInfo info) {
            if (info.virtualSlots != null && frame.isLong(DSLFrameInfo.PC_AND_SP) && frame.getLong(DSLFrameInfo.PC_AND_SP) >= 0) {
                final Object value = info.recomputeStackValue(frame, sp);
                if (value != null) {
                    return value;
                }
            }
            return getDSLSlotValue(frame, DSLFrameInfo.STACK_START + sp);
        }
        return frame.getObjectStatic(SlotIndices.STACK_START + sp);
    }

    public static void setStackValue(final Frame frame, final int sp, final Object value) {
        if (isDSLFrame(frame)) {
            materializeVirtualSlots(frame);
            frame.setObject(DSLFrameInfo.STACK_START + sp, value);
            return;
        }
        frame.setObjectStatic(SlotIndices.STACK_START + sp, value);
    }

    public static void clearStackValue(final Frame frame, final int sp) {
        assert !isDSLFrame(frame);
        frame.clearObjectStatic(SlotIndices.STACK_START + sp);
    }

    public static void pushToStack(final VirtualFrame frame, final Object value) {
        final int stackPointer = FrameAccess.getStackPointer(frame) + 1;
        assert stackPointer <= FrameAccess.getCodeObject(frame).getMaxStackSize() : "Bad stack pointer";
        FrameAccess.setStackPointer(frame, stackPointer);
        FrameAccess.setStackValue(frame, stackPointer - 1, value);
    }

    public static void terminateFrame(final Frame frame) {
        setInstructionPointer(frame, ContextObject.NIL_PC_STACK_NOT_NIL_VALUE);
        setSender(frame, NilObject.SINGLETON);
    }

    public static boolean isTruffleSqueakFrame(final Frame frame) {
        final Object info = frame.getFrameDescriptor().getInfo();
        return info instanceof CompiledCodeObject || bytecodeDSLEnabled && info instanceof DSLFrameInfo;
    }

    /**
     * Unlike the {@code newWith} variants, this takes the receiver and the arguments in one array
     * and accepts any object as sender (see {@code ContextObject#tryBindToFrame}).
     */
    public static Object[] newWithReceiverAndArguments(final Object sender, final BlockClosureObject closure, final Object[] receiverAndArguments) {
        final int receiverAndArgumentsLength = receiverAndArguments.length;
        final Object[] frameArguments = new Object[ArgumentIndices.RECEIVER + receiverAndArgumentsLength];
        assert sender != null : "Sender should never be null";
        assert receiverAndArgumentsLength > 0 : "At least a receiver must be provided";
        assert receiverAndArguments[0] != null : "Receiver should never be null";
        frameArguments[ArgumentIndices.SENDER] = sender;
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        ArrayUtils.arraycopy(receiverAndArguments, 0, frameArguments, ArgumentIndices.RECEIVER, receiverAndArgumentsLength);
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver) {
        return newWith(getOrCreateContextWithoutFrame(senderFrame), closure, receiver);
    }

    public static Object[] newWith(final AbstractSqueakObject sender, final BlockClosureObject closure, final Object receiver) {
        assert sender != null && receiver != null : "Sender and receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START];
        frameArguments[ArgumentIndices.SENDER] = sender;
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object arg1) {
        return newWith(getOrCreateContextWithoutFrame(senderFrame), closure, receiver, arg1);
    }

    public static Object[] newWith(final AbstractSqueakObject sender, final BlockClosureObject closure, final Object receiver, final Object arg1) {
        assert sender != null && receiver != null : "Sender and receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + 1];
        frameArguments[ArgumentIndices.SENDER] = sender;
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        frameArguments[ArgumentIndices.ARGUMENTS_START] = arg1;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object arg1, final Object arg2) {
        assert receiver != null : "Receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + 2];
        frameArguments[ArgumentIndices.SENDER] = getOrCreateContextWithoutFrame(senderFrame);
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        frameArguments[ArgumentIndices.ARGUMENTS_START] = arg1;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object arg1, final Object arg2, final Object arg3) {
        assert receiver != null : "Receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + 3];
        frameArguments[ArgumentIndices.SENDER] = getOrCreateContextWithoutFrame(senderFrame);
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        frameArguments[ArgumentIndices.ARGUMENTS_START] = arg1;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                    final Object arg4) {
        assert receiver != null : "Receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + 4];
        frameArguments[ArgumentIndices.SENDER] = getOrCreateContextWithoutFrame(senderFrame);
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        frameArguments[ArgumentIndices.ARGUMENTS_START] = arg1;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 3] = arg4;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object arg1, final Object arg2, final Object arg3,
                    final Object arg4, final Object arg5) {
        assert receiver != null : "Receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + 5];
        frameArguments[ArgumentIndices.SENDER] = getOrCreateContextWithoutFrame(senderFrame);
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        frameArguments[ArgumentIndices.ARGUMENTS_START] = arg1;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 3] = arg4;
        frameArguments[ArgumentIndices.ARGUMENTS_START + 4] = arg5;
        return frameArguments;
    }

    public static Object[] newWith(final VirtualFrame senderFrame, final BlockClosureObject closure, final Object receiver, final Object[] arguments) {
        return newWith(getOrCreateContextWithoutFrame(senderFrame), closure, receiver, arguments);
    }

    public static Object[] newWith(final AbstractSqueakObject sender, final BlockClosureObject closure, final Object receiver, final Object[] arguments) {
        assert sender != null && receiver != null : "Sender and receiver should never be null";
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + arguments.length];
        frameArguments[ArgumentIndices.SENDER] = sender;
        frameArguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        frameArguments[ArgumentIndices.RECEIVER] = receiver;
        ArrayUtils.arraycopy(arguments, 0, frameArguments, ArgumentIndices.ARGUMENTS_START, arguments.length);
        return frameArguments;
    }

    public static Object[] newWith(final int numArgs) {
        final Object[] frameArguments = new Object[ArgumentIndices.ARGUMENTS_START + numArgs];
        frameArguments[ArgumentIndices.SENDER] = NilObject.SINGLETON;
        return frameArguments;
    }

    public static Object[] newMessageFallbackWith(final VirtualFrame senderFrame, final Object receiver, final PointersObject message) {
        return newWith(senderFrame, null, receiver, message);
    }

    public static Object[] newOAMWith(final VirtualFrame senderFrame, final Object object, final NativeObject selector, final ArrayObject arguments, final Object receiver) {
        return newWith(senderFrame, null, object, selector, arguments, receiver);
    }

    /* Template because closure arguments still need to be filled in. */
    public static Object[] newClosureArgumentsTemplate(final BlockClosureObject closure, final ContextObject sender, final int numArgs) {
        final Object[] copied = closure.getCopiedValues();
        final int numCopied = copied.length;
        assert closure.getNumArgs() == numArgs : "number of required and provided block arguments do not match";
        final Object[] arguments = new Object[ArgumentIndices.ARGUMENTS_START + numArgs + numCopied];
        arguments[ArgumentIndices.SENDER] = sender;
        arguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        arguments[ArgumentIndices.RECEIVER] = closure.getReceiver();
        assert arguments[ArgumentIndices.RECEIVER] != null;
        /* Usually only a few values: a plain loop is cheaper than an arraycopy call. */
        final int copiedStart = ArgumentIndices.ARGUMENTS_START + numArgs;
        for (int i = 0; i < numCopied; i++) {
            arguments[copiedStart + i] = copied[i];
        }
        return arguments;
    }

    @ExplodeLoop
    public static Object[] newClosureArgumentsTemplateUnrolled(final BlockClosureObject closure, final ContextObject sender, final int numArgs, final int numCopied) {
        CompilerAsserts.partialEvaluationConstant(numCopied);

        final Object[] arguments = new Object[ArgumentIndices.ARGUMENTS_START + numArgs + numCopied];

        arguments[ArgumentIndices.SENDER] = sender;
        arguments[ArgumentIndices.CLOSURE_OR_NULL] = closure;
        arguments[ArgumentIndices.RECEIVER] = closure.getReceiver();

        final Object[] copied = closure.getCopiedValues();
        assert copied.length == numCopied;
        for (int i = 0; i < numCopied; i++) {
            // Shift the copied values past the explicitly passed arguments
            arguments[ArgumentIndices.ARGUMENTS_START + numArgs + i] = copied[i];
        }

        return arguments;
    }

    public static void fillClosureTemplateWith(final Object[] template, final Object arg1) {
        template[ArgumentIndices.ARGUMENTS_START + 0] = arg1;
    }

    public static void fillClosureTemplateWith(final Object[] template, final Object arg1, final Object arg2) {
        template[ArgumentIndices.ARGUMENTS_START + 0] = arg1;
        template[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
    }

    public static void fillClosureTemplateWith(final Object[] template, final Object arg1, final Object arg2, final Object arg3) {
        template[ArgumentIndices.ARGUMENTS_START + 0] = arg1;
        template[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        template[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
    }

    public static void fillClosureTemplateWith(final Object[] template, final Object arg1, final Object arg2, final Object arg3, final Object arg4) {
        template[ArgumentIndices.ARGUMENTS_START + 0] = arg1;
        template[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        template[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
        template[ArgumentIndices.ARGUMENTS_START + 3] = arg4;
    }

    public static void fillClosureTemplateWith(final Object[] template, final Object arg1, final Object arg2, final Object arg3, final Object arg4, final Object arg5) {
        template[ArgumentIndices.ARGUMENTS_START + 0] = arg1;
        template[ArgumentIndices.ARGUMENTS_START + 1] = arg2;
        template[ArgumentIndices.ARGUMENTS_START + 2] = arg3;
        template[ArgumentIndices.ARGUMENTS_START + 3] = arg4;
        template[ArgumentIndices.ARGUMENTS_START + 4] = arg5;
    }

    public static int expectedArgumentSize(final int numArgsAndCopied) {
        return ArgumentIndices.ARGUMENTS_START + numArgsAndCopied;
    }

    public static void assertSenderNotNull(final Frame frame) {
        assert getSender(frame) != null : "Sender should not be null";
    }

    public static void assertReceiverNotNull(final Frame frame) {
        assert getReceiver(frame) != null : "Receiver should not be null";
    }

    /** Answers the frame of a context that has not been materialized yet, or null if the frame does not exist anymore. */
    @TruffleBoundary
    public static MaterializedFrame findFrameForContextOrNull(final ContextObject context) {
        CompilerDirectives.bailout("Finding materializable frames should never be part of compiled code as it triggers deopts");
        LogUtils.ITERATE_FRAMES.fine("Iterating frames to find a ContextObject...");
        final MaterializedFrame frame = Truffle.getRuntime().iterateFrames(frameInstance -> {
            final Frame current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
            if (isTruffleSqueakFrame(current)) {
                if (LogUtils.ITERATE_FRAMES.isLoggable(Level.FINE)) {
                    LogUtils.ITERATE_FRAMES.fine("..." + FrameAccess.getCodeObject(current).toString());
                }
                final ContextObject contextObject = getContext(current);
                if (context == contextObject) {
                    assert contextObject == null || !contextObject.hasTruffleFrame() : "Redundant frame lookup";
                    return frameInstance.getFrame(FrameInstance.FrameAccess.MATERIALIZE).materialize();
                }
            }
            return null; // continue with next frame
        });
        return frame;
    }
}
