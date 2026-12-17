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
import java.util.function.IntConsumer;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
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

    private FrameAccess() {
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
        final int start = SlotIndices.THIS_CONTEXT + 1;
        source.copyTo(start, destination, start, source.getFrameDescriptor().getNumberOfSlots() - start);
    }

    /* Returns the code object matching the frame's descriptor. */
    public static CompiledCodeObject getCodeObject(final Frame frame) {
        return (CompiledCodeObject) frame.getFrameDescriptor().getInfo();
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
        return (ContextObject) frame.getObjectStatic(SlotIndices.THIS_CONTEXT);
    }

    public static ContextObject getOrCreateContextWithoutFrame(final VirtualFrame frame) {
        final ContextObject context = getContext(frame);
        if (CompilerDirectives.inInterpreter() && context == null) {
            return ContextObject.createVirtual(frame);
        } else {
            assert context != null : "Frames in compiled code must have a context (see StartContextRootNode and AbstractInterpreterNode.tryOSR)";
            return context;
        }
    }

    public static ContextObject getOrCreateContextWithFrame(final VirtualFrame frame) {
        final ContextObject context = FrameAccess.getContext(frame);
        if (CompilerDirectives.inInterpreter() && context == null) {
            return ContextObject.createMaterialized(frame.materialize());
        } else {
            if (!context.hasTruffleFrame()) {
                context.setTruffleFrame(frame.materialize());
            }
            return context;
        }
    }

    public static boolean hasModifiedSender(final VirtualFrame frame) {
        /* instanceof instead of a cast plus null check: no deopt path for the cast on every return. */
        return frame.getObjectStatic(SlotIndices.THIS_CONTEXT) instanceof final ContextObject context && context.hasModifiedSender();
    }

    /**
     * Arguments for calling a {@link de.hpi.swa.trufflesqueak.nodes.ResumeContextRootNode}: only
     * the context to resume. The actual Squeak frame is the context's materialized frame.
     */
    public static Object[] newResumeArguments(final ContextObject context) {
        return new Object[]{context};
    }

    public static ContextObject getResumedContext(final Frame frame) {
        return (ContextObject) frame.getArguments()[0];
    }

    public static void setContext(final Frame frame, final ContextObject context) {
        assert getContext(frame) == null || getContext(frame) == context : "ContextObject already allocated";
        frame.setObjectStatic(SlotIndices.THIS_CONTEXT, context);
    }

    public static int getInstructionPointer(final Frame frame) {
        return frame.getIntStatic(SlotIndices.INSTRUCTION_POINTER);
    }

    public static boolean isDead(final Frame frame) {
        return getInstructionPointer(frame) < ContextObject.NIL_PC_THRESHOLD;
    }

    public static void setInstructionPointer(final Frame frame, final int value) {
        frame.setIntStatic(SlotIndices.INSTRUCTION_POINTER, value);
    }

    public static int getStackPointer(final Frame frame) {
        return frame.getIntStatic(SlotIndices.STACK_POINTER);
    }

    public static void setStackPointer(final Frame frame, final int value) {
        frame.setIntStatic(SlotIndices.STACK_POINTER, value);
    }

    @CompilerDirectives.EarlyInline
    public static void externalizePCAndSP(final VirtualFrame frame, final int pc, final int sp) {
        setInstructionPointer(frame, pc);
        setStackPointer(frame, sp);
    }

    public static int getStackStart() {
        return SlotIndices.STACK_START;
    }

    public static int getNumStackSlots(final Frame frame) {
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
            final FrameDescriptor frameDescriptor = frame.getFrameDescriptor();
            for (int slotIndex = SlotIndices.STACK_START; slotIndex < frameDescriptor.getNumberOfSlots(); slotIndex++) {
                frame.setObjectStatic(slotIndex, null);
            }
        }
    }

    /**
     * Iterates over the active stack slot indices of a given frame.
     * <p>
     * <strong>Important boundary:</strong> This method strictly iterates from the stack start up to
     * the current stack pointer (exclusive). It <em>does not</em> yield indices at or beyond the
     * active stack pointer.
     * <p>
     * <strong>Write Access Required:</strong> If the frame is dead (terminated), this method will
     * modify the frame by explicitly clearing the remaining slots. Therefore, the {@code frame}
     * must not be read-only in this state (e.g., it requires {@code READ_WRITE} access if obtained
     * via a Truffle {@code FrameInstance}).
     *
     * @param frame the frame to inspect (must be writable if the frame is dead)
     * @param sp the current stack pointer defining the upper boundary
     * @param action the action to perform on each valid slot index
     */
    public static void iterateStackSlots(final Frame frame, final int sp, final IntConsumer action) {
        if (isDead(frame)) {
            clearStackSlots(frame);
        } else {
            /* Iterate defined stack slots only. */
            final int slotLimit = Integer.min(SlotIndices.STACK_START + sp, frame.getFrameDescriptor().getNumberOfSlots());
            for (int slotIndex = SlotIndices.STACK_START; slotIndex < slotLimit; slotIndex++) {
                action.accept(slotIndex);
            }
        }
    }

    /**
     * Iterates over the live stack objects of a given frame, passing them to the provided action.
     * <p>
     * <strong>Important boundary:</strong> The {@code action} is strictly applied to objects from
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
     * @param action the action to perform on each live stack object
     */
    public static void iterateStackObjects(final Frame frame, final FrameHandling frameHandling, final Consumer<Object> action) {
        if (isDead(frame)) {
            if (frameHandling == FrameHandling.SCRUB) {
                clearStackSlots(frame);
            }
        } else {
            /* Iterate defined stack slots only. */
            final int sp = getStackPointer(frame);
            final FrameDescriptor frameDescriptor = frame.getFrameDescriptor();
            final int slotCount = frameDescriptor.getNumberOfSlots();
            final int slotLimit = Integer.min(SlotIndices.STACK_START + sp, slotCount);
            for (int slotIndex = SlotIndices.STACK_START; slotIndex < slotLimit; slotIndex++) {
                action.accept(frame.getObjectStatic(slotIndex));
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

    /*
     * The receiver, the arguments, and the temporaries of a method activation are never forwarded
     * objects, so the interpreter does not check them when it pushes them. Become updates the
     * frames of active contexts, other frames are resolved when they are resumed, and the values of
     * a send were in the sender's frame. The remaining sources are resolved where their values are
     * turned into frame arguments: argument arrays of perform primitives, arguments from outside
     * (interop), and the arguments of a primitive that failed (it may have run a become). The
     * exception are block activations: their receiver and copied values come from the closure, a
     * heap object, and are checked when they are pushed (see
     * AbstractInterpreterNode#pushFrameValue).
     */

    /** Resolves receiver and arguments (in place), see above. */
    public static Object[] resolveForwardedFrameArguments(final Object[] frameArguments) {
        for (int i = ArgumentIndices.RECEIVER; i < frameArguments.length; i++) {
            frameArguments[i] = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(frameArguments[i]);
        }
        return frameArguments;
    }

    /** Answers the values without forwarded objects (a copy if there were any), see above. */
    public static Object[] resolveForwarded(final Object[] values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof final AbstractSqueakObjectWithClassAndHash object && !object.isNotForwarded()) {
                return resolveForwardedCopy(values);
            }
        }
        return values;
    }

    @TruffleBoundary
    private static Object[] resolveForwardedCopy(final Object[] values) {
        final Object[] copy = values.clone();
        for (int i = 0; i < copy.length; i++) {
            copy[i] = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(copy[i]);
        }
        return copy;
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

    public static Object getStackValue(final Frame frame, final int sp) {
        return frame.getObjectStatic(SlotIndices.STACK_START + sp);
    }

    public static void setStackValue(final Frame frame, final int sp, final Object value) {
        frame.setObjectStatic(SlotIndices.STACK_START + sp, value);
    }

    public static void clearStackValue(final Frame frame, final int sp) {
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
        return frame.getFrameDescriptor().getInfo() instanceof CompiledCodeObject;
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
