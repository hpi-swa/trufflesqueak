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
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.BytecodeTier;
import com.oracle.truffle.api.bytecode.Instruction;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameDescriptor.Builder;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.EncapsulatingNodeReference;
import com.oracle.truffle.api.nodes.Node;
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

    /**
     * Whether methods and blocks are executed by the Bytecode DSL interpreter
     * ({@code SqueakBytecodeRootNode}) or by the legacy interpreters. This is a constant (fixed at
     * image build time for native images), so that frame accesses do not have to distinguish
     * between the two frame layouts at run time.
     */
    public static final boolean BYTECODE_DSL = !"false".equalsIgnoreCase(System.getProperty("trufflesqueak.bytecode-dsl"));

    /**
     * Slot layout and frame descriptor info of frames in Bytecode DSL mode. All frames use this
     * layout, including frames that are created for contexts without being executed.
     *
     * <pre>
     *                       +-------------------------------------+
     * 0                  -> | reserved by the Bytecode DSL (bci)  |
     *                       +-------------------------------------+
     * thisContext        -> | ContextObject (or unset)            |
     *                       +-------------------------------------+
     * pc and sp          -> | long (see below), unset while running|
     *                       +-------------------------------------+
     * stackSlots         -> | temporaries and stack values        |
     *                       +-------------------------------------+
     *                       | operand stack of the Bytecode DSL   |
     *                       +-------------------------------------+
     * </pre>
     *
     * The first stack slots, which correspond to the arguments and copied values of the
     * activation, are not used: these temporaries only live in the arguments of the frame.
     * Stack slots are not static, values may be stored unboxed. An unset stack slot holds nil.
     * <p>
     * The pc and the sp are packed into one int: the pc in the lower {@link #PC_BITS} bits,
     * followed by the sp. The sign bit marks terminated frames. The int is stored as a long
     * because the generated interpreter only supports the slot kinds that it uses for boxing
     * elimination.
     * <p>
     * The code that executes in a frame never stores its pc or sp: as long as the slot is unset,
     * the frame is running and its state is derived from the location of the frame in the
     * bytecode (see {@code runningDSLPCAndSP}). The sp is a function of the pc. The slot is set
     * when the frame is unwound while it is still alive (e.g., on process switches), when its pc
     * is changed from the outside, and when it is terminated. Frames of the generic translation
     * always store their state. An object in the slot is a value that is to be pushed when the
     * running frame is unwound (see {@code pushToStack}). The sp of a running frame can be changed
     * from the outside for as long as the frame stays at its current pc (see RUNNING_FLAG): the
     * image pushes and pops values on contexts that wait for a send to return.
     */
    public static final class DSLFrameInfo {
        /** The slot in which the uncached interpreter stores its bytecode index. */
        public static final int BYTECODE_INDEX = 0;
        public static final int THIS_CONTEXT = 1;
        public static final int PC_AND_SP = 2;
        public static final int STACK_START = 3;
        /** Number of DSL locals preceding the Squeak stack (context, pc and sp). */
        public static final int NUM_RESERVED_LOCALS = 2;

        public static final int PC_BITS = 21;
        public static final int MAX_PC = (1 << PC_BITS) - 1;
        public static final int SP_BITS = 8;
        public static final int MAX_SP = (1 << SP_BITS) - 1;
        private static final int SP_MASK = MAX_SP << PC_BITS;
        /** Set if the virtual slots of the frame have been materialized. */
        private static final int MATERIALIZED_FLAG = 1 << PC_BITS + SP_BITS;
        /**
         * Set if the sp of a running frame has been changed from the outside: the frame is still
         * running, and the sp only applies as long as the frame is at the stored pc.
         */
        private static final int RUNNING_FLAG = 1 << PC_BITS + SP_BITS + 1;
        /** Set if the frame is terminated. */
        private static final int DEAD_FLAG = Integer.MIN_VALUE;
        /** Set in terminated frames if their stack has been nilled. */
        private static final int STACK_NILLED_FLAG = 1;

        /** Recipe for stack slots that hold the receiver of the frame. */
        public static final Object RECEIVER_RECIPE = new Object();

        @CompilationFinal private CompiledCodeObject code;
        @CompilationFinal private int numStackSlots;
        @CompilationFinal private int numArgsAndCopied;
        /** The sp of a new activation: the slots below are never virtual and always accessible. */
        @CompilationFinal private int initialSP;
        /**
         * The Bytecode DSL interpreter does not store values into their stack slots if they can be
         * recomputed at any time (e.g., the receiver and constants). This table maps the pc of a
         * suspended frame to pairs of stack index and recipe (or constant) for such slots.
         */
        @CompilationFinal private java.util.HashMap<Integer, Object[]> virtualSlots;

        /** Recipe for stack slots that hold a literal of the method. */
        public record LiteralRecipe(int index) {
        }

        /** Recipe for stack slots that hold the value of a temporary variable. */
        public record TempRecipe(int index) {
        }

        /**
         * Recipe for stack slots whose value is on the operand stack of the Bytecode DSL
         * interpreter (at the given depth) while the frame is suspended in a send.
         */
        public record OperandRecipe(int depth) {
        }

        public DSLFrameInfo() {
        }

        public DSLFrameInfo(final CompiledCodeObject code, final int numStackSlots, final int numArgsAndCopied, final int initialSP) {
            initialize(code, numStackSlots, numArgsAndCopied, initialSP, null);
        }

        /** Root nodes of the Bytecode DSL cannot receive constructor arguments. */
        public void initialize(final CompiledCodeObject theCode, final int theNumStackSlots, final int theNumArgsAndCopied, final int theInitialSP,
                        final java.util.HashMap<Integer, Object[]> theVirtualSlots) {
            CompilerAsserts.neverPartOfCompilation();
            assert code == null;
            code = theCode;
            numStackSlots = theNumStackSlots;
            numArgsAndCopied = theNumArgsAndCopied;
            initialSP = Math.max(theInitialSP, theNumArgsAndCopied);
            virtualSlots = theVirtualSlots;
        }

        public static int encodePCAndSP(final int pc, final int sp) {
            assert 0 <= pc && pc <= MAX_PC && 0 <= sp && sp <= MAX_SP;
            return sp << PC_BITS | pc;
        }

        public static int decodePC(final int pcAndSp) {
            return pcAndSp & MAX_PC;
        }

        public static int decodeSP(final int pcAndSp) {
            return (pcAndSp & SP_MASK) >>> PC_BITS;
        }

        /** Returns the value of a stack slot that is not stored in the frame, or null. */
        private Object recomputeStackValue(final Frame frame, final int pc, final int stackIndex) {
            final Object recipe = findRecipe(pc, stackIndex);
            if (recipe == RECEIVER_RECIPE) {
                return getReceiver(frame);
            } else if (recipe instanceof final LiteralRecipe literal) {
                return code.getAndResolveLiteral(literal.index);
            } else if (recipe instanceof final TempRecipe temp) {
                /* A temporary that is read is in its slot or an argument, never virtual itself. */
                return temp.index < numArgsAndCopied ? frame.getArguments()[ArgumentIndices.ARGUMENTS_START + temp.index] : getDSLSlotValue(frame, temp.index);
            } else if (recipe instanceof final OperandRecipe operand) {
                /* The operand stack follows the locals of the frame. */
                return getDSLSlotValue(frame, numStackSlots + operand.depth);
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
                    setDSLSlotValue(frame, stackIndex, recomputeStackValue(frame, pc, stackIndex));
                }
            }
        }

        private Object findRecipe(final int pc, final int stackIndex) {
            final Object[] entries = entriesAt(pc);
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

        public int getNumArgsAndCopied() {
            return numArgsAndCopied;
        }
    }

    private FrameAccess() {
    }

    private static DSLFrameInfo getDSLInfo(final Frame frame) {
        return (DSLFrameInfo) frame.getFrameDescriptor().getInfo();
    }

    /** The packed pc and sp of a frame in Bytecode DSL mode. */
    private static int getDSLPCAndSP(final Frame frame) {
        int override = 0;
        if (frame.getTag(DSLFrameInfo.PC_AND_SP) == FrameSlotKind.Long.tag) {
            final int pcAndSp = (int) frame.getLong(DSLFrameInfo.PC_AND_SP);
            if (pcAndSp < 0 || (pcAndSp & DSLFrameInfo.RUNNING_FLAG) == 0) {
                return pcAndSp;
            }
            override = pcAndSp & ~DSLFrameInfo.RUNNING_FLAG;
        }
        /* The frame is running, or it has not been started yet. */
        final int pcAndSp = runningDSLPCAndSP(frame.materialize());
        if (pcAndSp >= 0) {
            /* An sp that has been set from the outside applies as long as the frame is at the same pc. */
            return override != 0 && DSLFrameInfo.decodePC(override) == DSLFrameInfo.decodePC(pcAndSp) ? override : pcAndSp;
        } else if (override != 0) {
            return override;
        } else {
            return initialDSLPCAndSP(getClosure(frame), getCodeObject(frame));
        }
    }

    /** Whether the frame stores its pc and sp, i.e., whether it is not running. */
    private static boolean hasDSLPCAndSP(final Frame frame) {
        if (frame.getTag(DSLFrameInfo.PC_AND_SP) != FrameSlotKind.Long.tag) {
            return false;
        }
        final int pcAndSp = (int) frame.getLong(DSLFrameInfo.PC_AND_SP);
        return pcAndSp < 0 || (pcAndSp & DSLFrameInfo.RUNNING_FLAG) == 0;
    }

    public static boolean isRunningDSLFrame(final Frame frame) {
        return !hasDSLPCAndSP(frame);
    }

    @TruffleBoundary
    private static int initialDSLPCAndSP(final BlockClosureObject closure, final CompiledCodeObject method) {
        final CompiledCodeObject code = closure == null ? method : closure.getCompiledBlock();
        final int initialSP = closure == null ? code.getNumTemps() : closure.getInitialSP();
        return DSLFrameInfo.encodePCAndSP(code.getStartPCZeroBased(), initialSP);
    }

    /** Result of {@link #runningDSLPCAndSP}: the frame is not on the stack. */
    private static final int NOT_RUNNING = -1;
    /** Result of {@link #runningDSLPCAndSP}: the frame is on top of the stack, its location is unknown. */
    private static final int RUNNING_AT_UNKNOWN_LOCATION = -2;

    /**
     * Finds the pc and sp of a frame that is running: they are those of the instruction at which
     * the frame is on the stack. Only the frame on top of the stack has no such instruction if it
     * executes in the cached interpreter or in compiled code.
     */
    @TruffleBoundary
    private static int runningDSLPCAndSP(final MaterializedFrame frame) {
        final ContextObject context = getContext(frame);
        final FrameDescriptor descriptor = frame.getFrameDescriptor();
        final Integer result = Truffle.getRuntime().iterateFrames(new com.oracle.truffle.api.frame.FrameInstanceVisitor<>() {
            private boolean isTop = true;

            @Override
            public Integer visitFrame(final FrameInstance frameInstance) {
                final boolean wasTop = isTop;
                isTop = false;
                /* Cheap check first: reading the frame of a compiled activation is expensive. */
                if (!(frameInstance.getCallTarget() instanceof final RootCallTarget target) || target.getRootNode().getFrameDescriptor() != descriptor ||
                                !(target.getRootNode() instanceof final BytecodeRootNode root)) {
                    return null;
                }
                final Frame current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
                if (current != frame && (context == null || getContext(current) != context)) {
                    return null;
                }
                /*
                 * The call node locates frames below the top of the stack. The frame on top of the
                 * stack has no call node: code that inspects it sets the encapsulating node.
                 */
                final Node location = wasTop ? EncapsulatingNodeReference.getCurrent().get() : frameInstance.getCallNode();
                final BytecodeNode locatedNode = location == null ? null : BytecodeNode.get(location);
                if (locatedNode != null && locatedNode.getRootNode() == target.getRootNode()) {
                    final BytecodeLocation bytecodeLocation = locatedNode.getBytecodeLocation(current, location);
                    if (bytecodeLocation != null) {
                        return pcAndSpAt(bytecodeLocation.getBytecodeNode(), bytecodeLocation.getBytecodeIndex(), frame);
                    }
                }
                /*
                 * No location in the bytecode: the frame executes in the uncached interpreter (a
                 * call from there has no call node), which stores its bytecode index in the frame.
                 */
                final BytecodeNode currentNode = root.getBytecodeNode();
                /*
                 * The index in the frame is stale once the frame continues in the cached
                 * interpreter: only use it if all frames of the root are uncached, or if the call
                 * was made by an uncached call node.
                 */
                final boolean isUncachedFrame = currentNode.getTier() == BytecodeTier.UNCACHED || !wasTop && location != null;
                if (isUncachedFrame && current.getTag(DSLFrameInfo.BYTECODE_INDEX) == FrameSlotKind.Long.tag) {
                    return pcAndSpAt(currentNode, (int) current.getLong(DSLFrameInfo.BYTECODE_INDEX), frame);
                }
                if (!wasTop) {
                    LogUtils.BYTECODE_DSL.warning(() -> "No bytecode location for a frame of " + getCodeObject(frame) + " called from " + location);
                }
                return RUNNING_AT_UNKNOWN_LOCATION;
            }
        });
        if (result == null) {
            return NOT_RUNNING;
        }
        if (result == RUNNING_AT_UNKNOWN_LOCATION) {
            LogUtils.BYTECODE_DSL.fine(() -> "Unknown location of the running frame of " + getCodeObject(frame));
        }
        return result;
    }

    /**
     * Stores the pc and sp of a running frame temporarily, using the given node as the location of
     * the frame if it is on top of the stack. Returns whether the state has been stored: it then
     * has to be removed again with {@link #unlocateDSLFrame}.
     */
    @TruffleBoundary
    public static boolean locateDSLFrame(final MaterializedFrame frame, final Node location) {
        assert BYTECODE_DSL;
        if (hasDSLPCAndSP(frame)) {
            return false;
        }
        final int pcAndSp = runningDSLPCAndSPAt(frame, location);
        if (pcAndSp < 0) {
            return false;
        }
        frame.setLong(DSLFrameInfo.PC_AND_SP, pcAndSp);
        return true;
    }

    /** Ends {@link #locateDSLFrame}: the frame is running again. */
    public static void unlocateDSLFrame(final MaterializedFrame frame) {
        frame.clear(DSLFrameInfo.PC_AND_SP);
    }

    /** Like {@link #getDSLPCAndSP} with the given node as location of the frame on top of the stack. */
    private static int runningDSLPCAndSPAt(final MaterializedFrame frame, final Node location) {
        final EncapsulatingNodeReference encapsulating = EncapsulatingNodeReference.getCurrent();
        final Node previous = encapsulating.set(location);
        try {
            return getDSLPCAndSP(frame);
        } finally {
            encapsulating.set(previous);
        }
    }

    /**
     * Returns the pc of a frame. The node locates the frame if it is the one that the node
     * executes in (the frame on top of the stack has no other location).
     */
    @TruffleBoundary
    public static int getInstructionPointer(final MaterializedFrame frame, final Node location) {
        if (BYTECODE_DSL && isRunningDSLFrame(frame)) {
            return DSLFrameInfo.decodePC(runningDSLPCAndSPAt(frame, location));
        }
        return getInstructionPointer(frame);
    }

    /** Returns the sp of a frame (see {@link #getInstructionPointer(MaterializedFrame, Node)}). */
    @TruffleBoundary
    public static int getStackPointer(final MaterializedFrame frame, final Node location) {
        if (BYTECODE_DSL && isRunningDSLFrame(frame)) {
            return DSLFrameInfo.decodeSP(runningDSLPCAndSPAt(frame, location));
        }
        return getStackPointer(frame);
    }

    /**
     * The pc and sp of a frame that is at the given instruction: instructions during which a frame
     * can be observed have them as constant operand. All other instructions belong to the entry
     * of the activation.
     */
    private static int pcAndSpAt(final BytecodeNode bytecodeNode, final int bytecodeIndex, final Frame frame) {
        final Instruction instruction = bytecodeNode.getInstruction(bytecodeIndex);
        for (final Instruction.Argument argument : instruction.getArguments()) {
            if ("pcAndSp".equals(argument.getName())) {
                /* Constant operands are either immediates or constants of the bytecode. */
                return argument.getKind() == Instruction.Argument.Kind.INTEGER ? argument.asInteger() : (int) argument.asConstant();
            }
        }
        if (!instruction.getName().contains("EnterMethod") && !instruction.getName().contains("Return")) {
            LogUtils.BYTECODE_DSL.warning(() -> "No pc and sp for " + instruction.getName() + " in " + getCodeObject(frame));
        }
        return initialDSLPCAndSP(getClosure(frame), getCodeObject(frame));
    }

    /**
     * Called when a running frame with a context is unwound by an exception: stores the pc and sp
     * of the given location, at which the frame continues when its context is resumed, and
     * pushes the value that a primitive has left for it (see {@link #pushToStack}).
     */
    @TruffleBoundary
    public static void externalizeUnwoundDSLFrame(final MaterializedFrame frame, final BytecodeNode bytecodeNode, final int bytecodeIndex) {
        if (hasDSLPCAndSP(frame)) {
            return; // the state has been set explicitly
        }
        final byte tag = frame.getTag(DSLFrameInfo.PC_AND_SP);
        final boolean hasPendingValue = tag == FrameSlotKind.Object.tag;
        final Object pendingValue = hasPendingValue ? frame.getObject(DSLFrameInfo.PC_AND_SP) : null;
        int pcAndSp = pcAndSpAt(bytecodeNode, bytecodeIndex, frame);
        if (tag == FrameSlotKind.Long.tag) {
            /* An sp that has been set from the outside applies if the frame is still at the same pc. */
            final int override = (int) frame.getLong(DSLFrameInfo.PC_AND_SP) & ~DSLFrameInfo.RUNNING_FLAG;
            if (DSLFrameInfo.decodePC(override) == DSLFrameInfo.decodePC(pcAndSp)) {
                pcAndSp = override;
            }
        }
        frame.setLong(DSLFrameInfo.PC_AND_SP, pcAndSp);
        if (hasPendingValue) {
            final int stackPointer = getStackPointer(frame) + 1;
            assert stackPointer <= getCodeObject(frame).getMaxStackSize() : "Bad stack pointer";
            setStackPointer(frame, stackPointer);
            setStackValue(frame, stackPointer - 1, pendingValue);
        }
    }

    /** Reads a stack slot of a frame in Bytecode DSL mode (not for arguments and copied values). */
    private static Object getDSLSlotValue(final Frame frame, final int stackIndex) {
        final int slotIndex = DSLFrameInfo.STACK_START + stackIndex;
        return frame.getTag(slotIndex) == FrameSlotKind.Illegal.tag ? NilObject.SINGLETON : NilObject.nullToNil(frame.getValue(slotIndex));
    }

    private static void setDSLSlotValue(final Frame frame, final int stackIndex, final Object value) {
        frame.setObject(DSLFrameInfo.STACK_START + stackIndex, value);
    }

    /**
     * Stores the values of all virtual slots (see DSLFrameInfo) into the frame before the frame
     * is modified from the outside, because the recipes are only valid for the state in which the
     * code of the frame has left it. Afterwards, the frame is marked so that its slots are used.
     */
    private static void materializeVirtualSlots(final Frame frame) {
        final DSLFrameInfo info = getDSLInfo(frame);
        if (info.virtualSlots != null && hasDSLPCAndSP(frame)) {
            final int pcAndSp = getDSLPCAndSP(frame);
            if ((pcAndSp & (DSLFrameInfo.MATERIALIZED_FLAG | DSLFrameInfo.DEAD_FLAG)) == 0) {
                info.materialize(frame, DSLFrameInfo.decodePC(pcAndSp));
                frame.setLong(DSLFrameInfo.PC_AND_SP, pcAndSp | DSLFrameInfo.MATERIALIZED_FLAG);
            }
        }
    }

    /**
     * Creates a new {@link FrameDescriptor} according to {@link SlotIndices} or, in Bytecode DSL
     * mode, according to {@link DSLFrameInfo}.
     */
    public static FrameDescriptor newFrameDescriptor(final CompiledCodeObject code, final int numStackSlots, final int numArgsAndCopied) {
        if (BYTECODE_DSL) {
            final Builder builder = FrameDescriptor.newBuilder(DSLFrameInfo.STACK_START + numStackSlots);
            builder.defaultValueIllegal();
            builder.info(new DSLFrameInfo(code, numStackSlots, numArgsAndCopied, code.getInitialSP()));
            builder.addSlots(DSLFrameInfo.STACK_START + numStackSlots, FrameSlotKind.Illegal);
            return builder.build();
        }
        final int numSlots = SlotIndices.STACK_START + numStackSlots;
        final Builder builder = FrameDescriptor.newBuilder(numSlots).info(code);
        builder.addSlots(numSlots, FrameSlotKind.Static);
        return builder.build();
    }

    public static void copySlotsExceptContext(final MaterializedFrame source, final MaterializedFrame destination) {
        final int start = (BYTECODE_DSL ? DSLFrameInfo.THIS_CONTEXT : SlotIndices.THIS_CONTEXT) + 1;
        source.copyTo(start, destination, start, source.getFrameDescriptor().getNumberOfSlots() - start);
    }

    /* Returns the code object matching the frame's descriptor. */
    public static CompiledCodeObject getCodeObject(final Frame frame) {
        if (BYTECODE_DSL) {
            return getDSLInfo(frame).code;
        }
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
        if (BYTECODE_DSL) {
            /*
             * The number of temporaries that the code of the frame reads from the arguments. Frames
             * of blocks can exist without a closure (contexts created by the image).
             */
            return getDSLInfo(frame).numArgsAndCopied;
        }
        final BlockClosureObject closure = getClosure(frame);
        return closure == null ? getCodeObject(frame).getNumArgs() : closure.getNumArgs() + closure.getNumCopied();
    }

    public static Object[] getReceiverAndArguments(final Frame frame) {
        CompilerAsserts.neverPartOfCompilation();
        return Arrays.copyOfRange(frame.getArguments(), getReceiverStartIndex(), getArgumentStartIndex() + getNumArguments(frame));
    }

    public static ContextObject getContext(final Frame frame) {
        if (BYTECODE_DSL) {
            /* The slot is unset until a context is created for the frame. */
            return frame.getTag(DSLFrameInfo.THIS_CONTEXT) == FrameSlotKind.Object.tag ? (ContextObject) frame.getObject(DSLFrameInfo.THIS_CONTEXT) : null;
        }
        return (ContextObject) frame.getObjectStatic(SlotIndices.THIS_CONTEXT);
    }

    public static ContextObject getOrCreateContextWithoutFrame(final VirtualFrame frame) {
        final ContextObject context = getContext(frame);
        if (context == null && (BYTECODE_DSL || CompilerDirectives.inInterpreter())) {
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
        if (context == null && (BYTECODE_DSL || CompilerDirectives.inInterpreter())) {
            return ContextObject.createMaterialized(frame.materialize());
        } else {
            if (!context.hasTruffleFrame()) {
                context.setTruffleFrame(frame.materialize());
            }
            return context;
        }
    }

    public static boolean hasModifiedSender(final VirtualFrame frame) {
        if (BYTECODE_DSL) {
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
        if (BYTECODE_DSL) {
            /*
             * Resumption roots of the Bytecode DSL interpreter run in a new frame, which needs the
             * arguments of the context's frame. The context is appended as last argument.
             */
            final MaterializedFrame frame = context.getTruffleFrame();
            final int length = expectedArgumentSize(getNumArguments(frame));
            final Object[] arguments = Arrays.copyOf(frame.getArguments(), length + 1);
            arguments[length] = context;
            return arguments;
        }
        return new Object[]{context};
    }

    public static ContextObject getResumedContext(final Frame frame) {
        if (BYTECODE_DSL) {
            /* See newResumeArguments(ContextObject). */
            return (ContextObject) frame.getArguments()[expectedArgumentSize(getNumArguments(frame))];
        }
        return (ContextObject) frame.getArguments()[0];
    }

    public static void setContext(final Frame frame, final ContextObject context) {
        assert getContext(frame) == null || getContext(frame) == context : "ContextObject already allocated";
        if (BYTECODE_DSL) {
            frame.setObject(DSLFrameInfo.THIS_CONTEXT, context);
        } else {
            frame.setObjectStatic(SlotIndices.THIS_CONTEXT, context);
        }
    }

    public static int getInstructionPointer(final Frame frame) {
        if (BYTECODE_DSL) {
            final int pcAndSp = getDSLPCAndSP(frame);
            if (pcAndSp < 0) {
                return (pcAndSp & DSLFrameInfo.STACK_NILLED_FLAG) != 0 ? ContextObject.NIL_PC_STACK_NIL_VALUE : ContextObject.NIL_PC_STACK_NOT_NIL_VALUE;
            }
            return DSLFrameInfo.decodePC(pcAndSp);
        }
        return frame.getIntStatic(SlotIndices.INSTRUCTION_POINTER);
    }

    public static boolean isDead(final Frame frame) {
        if (BYTECODE_DSL) {
            /* Running frames are not dead: no need to find their state. */
            return hasDSLPCAndSP(frame) && (int) frame.getLong(DSLFrameInfo.PC_AND_SP) < 0;
        }
        return getInstructionPointer(frame) < ContextObject.NIL_PC_THRESHOLD;
    }

    /**
     * Sets the pc of a frame from the outside (i.e., not by the code that executes in the frame).
     */
    public static void setInstructionPointer(final Frame frame, final int value) {
        if (BYTECODE_DSL) {
            if (!hasDSLPCAndSP(frame)) {
                /*
                 * The frame is running or new. With its pc set from the outside, it no longer
                 * continues at its location: its state becomes explicit.
                 */
                frame.setLong(DSLFrameInfo.PC_AND_SP, getDSLPCAndSP(frame));
            }
            materializeVirtualSlots(frame);
            final int flagsAndSp = getDSLPCAndSP(frame) & (DSLFrameInfo.SP_MASK | DSLFrameInfo.MATERIALIZED_FLAG);
            final int pcAndSp;
            if (value < ContextObject.NIL_PC_THRESHOLD) {
                pcAndSp = flagsAndSp | DSLFrameInfo.DEAD_FLAG | (value == ContextObject.NIL_PC_STACK_NIL_VALUE ? DSLFrameInfo.STACK_NILLED_FLAG : 0);
            } else {
                assert value <= DSLFrameInfo.MAX_PC;
                pcAndSp = flagsAndSp | value;
            }
            frame.setLong(DSLFrameInfo.PC_AND_SP, pcAndSp);
        } else {
            frame.setIntStatic(SlotIndices.INSTRUCTION_POINTER, value);
        }
    }

    public static int getStackPointer(final Frame frame) {
        if (BYTECODE_DSL) {
            return DSLFrameInfo.decodeSP(getDSLPCAndSP(frame));
        }
        return frame.getIntStatic(SlotIndices.STACK_POINTER);
    }

    /**
     * Sets the sp of a frame from the outside (i.e., not by the code that executes in the frame).
     */
    public static void setStackPointer(final Frame frame, final int value) {
        if (BYTECODE_DSL) {
            assert 0 <= value && value <= DSLFrameInfo.MAX_SP;
            if (!hasDSLPCAndSP(frame)) {
                final int running = runningDSLPCAndSP(frame.materialize());
                if (running >= 0) {
                    /*
                     * The sp of a running frame is a function of its pc. The new sp only applies
                     * until the frame continues (e.g., a value pushed for a context that waits
                     * for a send to return).
                     */
                    frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.RUNNING_FLAG | DSLFrameInfo.decodePC(running) | value << DSLFrameInfo.PC_BITS);
                    return;
                } else if (running == RUNNING_AT_UNKNOWN_LOCATION) {
                    return; // cannot be changed
                }
                /* A new frame. */
                frame.setLong(DSLFrameInfo.PC_AND_SP, initialDSLPCAndSP(getClosure(frame), getCodeObject(frame)));
            }
            materializeVirtualSlots(frame);
            frame.setLong(DSLFrameInfo.PC_AND_SP, getDSLPCAndSP(frame) & ~DSLFrameInfo.SP_MASK | value << DSLFrameInfo.PC_BITS);
        } else {
            frame.setIntStatic(SlotIndices.STACK_POINTER, value);
        }
    }

    @CompilerDirectives.EarlyInline
    public static void externalizePCAndSP(final VirtualFrame frame, final int pc, final int sp) {
        /* Frames of the Bytecode DSL interpreter do not store their state while they are running. */
        if (!BYTECODE_DSL) {
            setInstructionPointer(frame, pc);
            setStackPointer(frame, sp);
        }
    }

    public static int getStackStart() {
        assert !BYTECODE_DSL;
        return SlotIndices.STACK_START;
    }

    public static int getNumStackSlots(final Frame frame) {
        if (BYTECODE_DSL) {
            return getDSLInfo(frame).numStackSlots;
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
            if (BYTECODE_DSL) {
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
        } else if (BYTECODE_DSL && !hasDSLPCAndSP(frame)) {
            /*
             * A running frame: finding its sp requires a stack walk. Visit all slots instead,
             * including the operand stack. The values of virtual slots are reachable otherwise.
             */
            final int numberOfSlots = frame.getFrameDescriptor().getNumberOfSlots();
            for (int slotIndex = DSLFrameInfo.STACK_START; slotIndex < numberOfSlots; slotIndex++) {
                if (frame.getTag(slotIndex) == FrameSlotKind.Object.tag) {
                    final Object value = frame.getObject(slotIndex);
                    if (value != null) {
                        action.accept(value);
                    }
                }
            }
        } else if (BYTECODE_DSL) {
            final DSLFrameInfo info = getDSLInfo(frame);
            final int limit = Integer.min(getStackPointer(frame), info.numStackSlots);
            /* Arguments and copied values are part of the arguments of the frame. */
            for (int i = info.numArgsAndCopied; i < limit; i++) {
                action.accept(getStackValue(frame, i));
            }
            /* Nil unreachable stack entries. */
            if (frameHandling == FrameHandling.SCRUB) {
                for (int i = Math.max(limit, info.numArgsAndCopied); i < info.numStackSlots; i++) {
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
        } else if (BYTECODE_DSL) {
            final DSLFrameInfo info = getDSLInfo(frame);
            /* All slots of running frames, including the operand stack (see iterateStackObjects). */
            final int limit = hasDSLPCAndSP(frame) ? Integer.min(getStackPointer(frame), info.numStackSlots) : frame.getFrameDescriptor().getNumberOfSlots() - DSLFrameInfo.STACK_START;
            /* Arguments and copied values are part of the arguments of the frame. */
            for (int i = info.numArgsAndCopied; i < limit; i++) {
                final int slotIndex = DSLFrameInfo.STACK_START + i;
                if (frame.getTag(slotIndex) == FrameSlotKind.Object.tag) {
                    final Object value = frame.getObject(slotIndex);
                    if (value != null) {
                        final Object replacement = action.apply(value);
                        if (replacement != null) {
                            frame.setObject(slotIndex, replacement);
                        }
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

    public static Object getStackValue(final Frame frame, final int sp) {
        if (BYTECODE_DSL) {
            final DSLFrameInfo info = getDSLInfo(frame);
            if (sp < info.numArgsAndCopied) {
                return frame.getArguments()[ArgumentIndices.ARGUMENTS_START + sp];
            }
            /* Temporaries are never virtual: no need to find the state of the frame for them. */
            if (info.virtualSlots != null && sp >= info.initialSP) {
                final int pcAndSp = getDSLPCAndSP(frame);
                if ((pcAndSp & (DSLFrameInfo.MATERIALIZED_FLAG | DSLFrameInfo.DEAD_FLAG)) == 0) {
                    final Object value = info.recomputeStackValue(frame, DSLFrameInfo.decodePC(pcAndSp), sp);
                    if (value != null) {
                        return value;
                    }
                }
            }
            return getDSLSlotValue(frame, sp);
        }
        return frame.getObjectStatic(SlotIndices.STACK_START + sp);
    }

    /**
     * Returns the temporary or stack value at the given index, or nil for indices at or above the
     * sp. Temporaries are always below the sp: reading them does not require the sp, which takes a
     * stack walk to find if the frame is running.
     */
    public static Object getDSLStackValueOrNil(final Frame frame, final int index) {
        assert BYTECODE_DSL;
        if (!hasDSLPCAndSP(frame) && index < getDSLInfo(frame).initialSP || index < getStackPointer(frame)) {
            return NilObject.nullToNil(getStackValue(frame, index));
        } else {
            return NilObject.SINGLETON;
        }
    }

    public static void setStackValue(final Frame frame, final int sp, final Object value) {
        if (BYTECODE_DSL) {
            final DSLFrameInfo info = getDSLInfo(frame);
            if (sp < info.numArgsAndCopied) {
                frame.getArguments()[ArgumentIndices.ARGUMENTS_START + sp] = value;
            } else {
                materializeVirtualSlots(frame);
                setDSLSlotValue(frame, sp, value);
            }
        } else {
            frame.setObjectStatic(SlotIndices.STACK_START + sp, value);
        }
    }

    public static void clearStackValue(final Frame frame, final int sp) {
        assert !BYTECODE_DSL;
        frame.clearObjectStatic(SlotIndices.STACK_START + sp);
    }

    public static void pushToStack(final VirtualFrame frame, final Object value) {
        if (BYTECODE_DSL) {
            /*
             * Used before process switches, for which the frame has to be materialized anyway.
             */
            pushToMaterializedStack(frame.materialize(), value);
            return;
        }
        final int stackPointer = FrameAccess.getStackPointer(frame) + 1;
        assert stackPointer <= FrameAccess.getCodeObject(frame).getMaxStackSize() : "Bad stack pointer";
        FrameAccess.setStackPointer(frame, stackPointer);
        FrameAccess.setStackValue(frame, stackPointer - 1, value);
    }

    @TruffleBoundary
    private static void pushToMaterializedStack(final MaterializedFrame frame, final Object value) {
        if (!hasDSLPCAndSP(frame)) {
            /*
             * The frame is running: its sp is only known when it is unwound by the process switch
             * that follows. Leave the value for externalizeUnwoundDSLFrame.
             */
            assert frame.getTag(DSLFrameInfo.PC_AND_SP) != FrameSlotKind.Object.tag : "Only one value can be pushed";
            frame.setObject(DSLFrameInfo.PC_AND_SP, value);
            return;
        }
        final int stackPointer = getStackPointer(frame) + 1;
        assert stackPointer <= getCodeObject(frame).getMaxStackSize() : "Bad stack pointer";
        setStackPointer(frame, stackPointer);
        setStackValue(frame, stackPointer - 1, value);
    }

    /**
     * Terminates a frame of the Bytecode DSL interpreter that returns with the given sp. The sp is
     * kept because the temporaries of a context can still be read after it has returned. It is
     * passed in (and not read from the frame) to keep reads of the slot out of compiled code.
     */
    public static void terminateDSLFrame(final Frame frame, final int sp) {
        assert BYTECODE_DSL;
        frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.encodePCAndSP(0, sp) | DSLFrameInfo.DEAD_FLAG);
        setSender(frame, NilObject.SINGLETON);
    }

    /** Terminates a running frame of the Bytecode DSL interpreter whose sp is not known. */
    public static void terminateRunningDSLFrame(final Frame frame) {
        terminateDSLFrame(frame, getDSLInfo(frame).initialSP);
    }

    public static void terminateFrame(final Frame frame) {
        if (BYTECODE_DSL) {
            /* Keeps the sp (see terminateDSLFrame); the temporaries of running frames are below their initial sp. */
            final int sp = hasDSLPCAndSP(frame) ? getStackPointer(frame) : getDSLInfo(frame).initialSP;
            frame.setLong(DSLFrameInfo.PC_AND_SP, DSLFrameInfo.encodePCAndSP(0, sp) | DSLFrameInfo.DEAD_FLAG);
        } else {
            setInstructionPointer(frame, ContextObject.NIL_PC_STACK_NOT_NIL_VALUE);
        }
        setSender(frame, NilObject.SINGLETON);
    }

    public static boolean isTruffleSqueakFrame(final Frame frame) {
        if (BYTECODE_DSL) {
            return frame.getFrameDescriptor().getInfo() instanceof DSLFrameInfo;
        }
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
