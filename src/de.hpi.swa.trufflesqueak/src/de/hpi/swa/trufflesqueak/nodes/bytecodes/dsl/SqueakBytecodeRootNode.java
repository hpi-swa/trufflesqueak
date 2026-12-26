/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.bytecode.BytecodeIndexMode;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.ConstantOperand;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.bytecode.Operation;
import com.oracle.truffle.api.bytecode.Return;
import com.oracle.truffle.api.bytecode.Variadic;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.SqueakLanguage;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.Returns.CannotReturnToTarget;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonLocalReturn;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonVirtualReturn;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAtPut0Node;
import de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl.DSLReceiverVariableNodes.WriteBooleanNode;
import de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl.DSLReceiverVariableNodes.WriteDoubleNode;
import de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl.DSLReceiverVariableNodes.WriteLongNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.Dispatch1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.Dispatch2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchDirectedSuperNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchSuperNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueWithArgNode;
import de.hpi.swa.trufflesqueak.nodes.interrupts.CheckForInterruptsNode;
import de.hpi.swa.trufflesqueak.nodes.interrupts.CheckForInterruptsNode.CheckForInterruptsQuickNode.CheckForInterruptsQuickImplNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.FrameAccess.DSLFrameInfo;

/**
 * Bytecode DSL interpreter for Squeak/Smalltalk methods and blocks. The same root node class (and
 * therefore the same generated interpreter) is used for the SistaV1 and the V3PlusClosures bytecode
 * sets: both are translated into the semantic operations defined here.
 *
 * <p>
 * Frame layout (see {@link DSLFrameInfo}): the first two DSL locals hold the {@link ContextObject}
 * and the externalized Squeak pc and sp. They are followed by one DSL local per Squeak stack slot
 * (temps and operand stack). Arguments and copied values are not copied into the frame: they are
 * read from the arguments of the frame.
 */
@GenerateBytecode(//
                languageClass = SqueakLanguage.class, //
                enableUncachedInterpreter = true, //
                defaultUncachedThreshold = "UNCACHED_THRESHOLD", //
                boxingEliminationTypes = {long.class, double.class, boolean.class}, //
                enableBlockScoping = false, //
                bytecodeIndexMode = BytecodeIndexMode.FRAME, //
                defaultLocalValue = "NIL", //
                enableTailCallHandlers = true)
@ImportStatic({DSLSendNodes.class, SlotLocation.class, ArrayObject.class, FrameAccess.class})
public abstract class SqueakBytecodeRootNode extends RootNode implements BytecodeRootNode {
    /* Sources of fused operands (see loadSource): the kind in the upper bits, an index in the lower bits. */
    public static final int SOURCE_SHIFT = 24;
    public static final int SOURCE_ARGUMENT = 1 << SOURCE_SHIFT;
    public static final int SOURCE_TEMP = 2 << SOURCE_SHIFT;
    private static final int SOURCE_INDEX_MASK = (1 << SOURCE_SHIFT) - 1;

    /* Flags of EnterMethod. */
    public static final int ENTER_CHECK_FOR_INTERRUPTS = 1;
    public static final int ENTER_MODIFIES_CONTEXT = 2;
    public static final int ENTER_COPY_COPIED_VALUES = 4;

    /* To be turned into a language option. */
    /** Temporaries that have not been stored to are nil. */
    protected static final Object NIL = NilObject.SINGLETON;
    protected static final int UNCACHED_THRESHOLD = Integer.getInteger("trufflesqueak.bytecode-dsl.uncached-threshold", 16);

    private static final int CONTEXT_SLOT = DSLFrameInfo.THIS_CONTEXT;
    private static final int PC_AND_SP_SLOT = DSLFrameInfo.PC_AND_SP;
    private static final int STACK_START = DSLFrameInfo.STACK_START;

    private final DSLFrameInfo frameInfo;
    @CompilationFinal private CompiledCodeObject code;
    @CompilationFinal private SqueakImageContext image;
    @CompilationFinal private Assumption doesNotNeedThisContext;
    /** Sorted pc/sp states (see {@link DSLFrameInfo#encodePCAndSP}) at which this root can continue execution. */
    private int[] resumableStates;

    protected SqueakBytecodeRootNode(final SqueakLanguage language, final FrameDescriptor.Builder builder) {
        this(language, builder, new DSLFrameInfo());
    }

    private SqueakBytecodeRootNode(final SqueakLanguage language, final FrameDescriptor.Builder builder, final DSLFrameInfo frameInfo) {
        super(language, builder.info(frameInfo).build());
        this.frameInfo = frameInfo;
    }

    public final void initialize(final SqueakImageContext theImage, final CompiledCodeObject theCode, final int numArgsAndCopied, final int[] theResumableStates,
                    final java.util.HashMap<Integer, Object[]> virtualSlots) {
        CompilerAsserts.neverPartOfCompilation();
        image = theImage;
        code = theCode;
        resumableStates = theResumableStates;
        doesNotNeedThisContext = theCode.getDoesNotNeedThisContextAssumption();
        /* Never let shadow blocks escape, use their outer method instead. */
        frameInfo.setRoot(this);
        frameInfo.initialize(theCode.getOuterMethod(), theCode.getMaxNumStackSlots(), numArgsAndCopied, theCode.getInitialSP(), virtualSlots == null || virtualSlots.isEmpty() ? null : virtualSlots);
    }

    public final CompiledCodeObject getCode() {
        return code;
    }

    final SqueakImageContext getImage() {
        return image;
    }

    /** Whether this root has code for the given pc and sp (resumption roots only). */
    public final boolean canResumeAt(final int pc, final int sp) {
        return 0 <= pc && pc <= DSLFrameInfo.MAX_PC && 0 <= sp && sp <= DSLFrameInfo.MAX_SP && java.util.Arrays.binarySearch(resumableStates, DSLFrameInfo.encodePCAndSP(pc, sp)) >= 0;
    }

    @Override
    public final String getName() {
        return toString();
    }

    @Override
    public final String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return String.valueOf(code);
    }

    /*
     * Exception interception
     */

    @Override
    public final Object interceptControlFlowException(final ControlFlowException ex, final VirtualFrame frame, final BytecodeNode bytecodeNode, final int bytecodeIndex) throws Throwable {
        if (ex instanceof NonVirtualReturn || ex instanceof ProcessSwitch || ex instanceof CannotReturnToTarget) {
            /* Make sure the context of this frame is available on the heap. */
            FrameAccess.getOrCreateContextWithFrame(frame);
        }
        if (FrameAccess.getContext(frame) != null) {
            /* The frame may be observed or resumed later: it no longer has a location. */
            FrameAccess.externalizeUnwoundDSLFrame(frame.materialize(), bytecodeNode, bytecodeIndex);
        }
        exitContext(this);
        throw ex;
    }

    @Override
    public final Throwable interceptInternalException(final Throwable t, final VirtualFrame frame, final BytecodeNode bytecodeNode, final int bytecodeIndex) {
        if (FrameAccess.getContext(frame) != null) {
            FrameAccess.externalizeUnwoundDSLFrame(frame.materialize(), bytecodeNode, bytecodeIndex);
        }
        exitContext(this);
        if (t instanceof final StackOverflowError e) {
            CompilerDirectives.transferToInterpreter();
            return image.tryToSignalLowSpace(frame, e);
        }
        return t;
    }

    private static boolean isCountableStackFrame() {
        return CompilerDirectives.inInterpreter() || CompilerDirectives.inCompilationRoot();
    }

    private static void exitContext(final SqueakBytecodeRootNode root) {
        if (isCountableStackFrame()) {
            root.image.exitingContext();
        }
    }

    /*
     * Helpers shared by operations
     */

    private static CannotReturnToTarget cannotReturn(final VirtualFrame frame, final Object returnValue) {
        CompilerDirectives.transferToInterpreter();
        throw new CannotReturnToTarget(returnValue, FrameAccess.getOrCreateContextWithFrame(frame));
    }

    @TruffleBoundary
    private static ContextObject firstUnwindMarkedOrThrowNLR(final Object senderOrNil, final ContextObject homeContext, final Object returnValue) {
        Object currentLink = senderOrNil;
        ContextObject firstMarkedContext = null;
        while (currentLink instanceof final ContextObject context) {
            if (context == homeContext) {
                if (firstMarkedContext == null) {
                    throw new NonLocalReturn(returnValue, homeContext);
                }
                return firstMarkedContext;
            }
            if (firstMarkedContext == null && context.isUnwindMarked()) {
                firstMarkedContext = context;
            }
            currentLink = context.getFrameSender();
        }
        return null;
    }

    private static void suspendAndSwitch(final VirtualFrame frame, final SqueakImageContext image) {
        CompilerDirectives.transferToInterpreter();
        final ContextObject activeContext = FrameAccess.getOrCreateContextWithFrame(frame);
        AbstractPointersObjectWriteNode.executeUncached(image.getActiveProcessSlow(), PROCESS.SUSPENDED_CONTEXT, activeContext);
        throw ProcessSwitch.SINGLETON;
    }

    private static void ensureContextReceiverIsNotActive(final VirtualFrame frame, final SqueakImageContext image) {
        if (FrameAccess.getReceiver(frame) instanceof final ContextObject context && context.isPotentiallyActiveOnTruffleStack()) {
            context.markAsInactiveOnTruffleStack();
            if (context.isActuallyActiveOnTruffleStack()) {
                suspendAndSwitch(frame, image);
            }
        }
    }

    /**
     * Copies the copied values of a block from the arguments into their stack slots. Only used for
     * blocks whose number of copied values is not known when they are translated.
     */
    @TruffleBoundary
    private static void copyCopiedValues(final MaterializedFrame frame) {
        final BlockClosureObject closure = FrameAccess.getClosure(frame);
        final Object[] arguments = frame.getArguments();
        final int numArgs = closure.getNumArgs();
        for (int i = numArgs; i < numArgs + closure.getNumCopied(); i++) {
            frame.setObject(STACK_START + i, arguments[FrameAccess.getArgumentStartIndex() + i]);
        }
    }

    private static Object readLiteralVariable(final SqueakBytecodeRootNode root, final int index, final Node node, final SqueakObjectAt0Node at0Node) {
        final Object literal = root.code.getAndResolveLiteral(index);
        final Object value = at0Node.execute(node, literal, ASSOCIATION.VALUE);
        if (value instanceof final AbstractSqueakObjectWithClassAndHash obj && !obj.isNotForwarded()) {
            CompilerDirectives.transferToInterpreter();
            return resolveAndPatchLiteralVariable(literal, obj);
        }
        return value;
    }

    @TruffleBoundary
    private static Object resolveAndPatchLiteralVariable(final Object literal, final AbstractSqueakObjectWithClassAndHash obj) {
        final Object resolved = obj.resolveForwardingPointer();
        AbstractPointersObjectWriteNode.executeUncached((AbstractPointersObject) literal, ASSOCIATION.VALUE, resolved);
        return resolved;
    }

    private static Object slotValue(final VirtualFrame frame, final int slot) {
        if (frame.isObject(slot)) {
            return frame.getObject(slot);
        } else if (frame.isLong(slot)) {
            return frame.getLong(slot);
        } else if (frame.isDouble(slot)) {
            return frame.getDouble(slot);
        } else if (frame.isBoolean(slot)) {
            return frame.getBoolean(slot);
        } else {
            return NilObject.SINGLETON; // unset
        }
    }

    /*
     * ========================================================================================
     * Method entry
     * ========================================================================================
     */

    /** Prepares a fresh method or block activation. The frame does not need any setup. */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "flags")
    public static final class EnterMethod {
        @Specialization
        static void doEnter(final VirtualFrame frame, final int flags,
                        @Bind final SqueakBytecodeRootNode root) {
            if (!root.doesNotNeedThisContext.isValid()) {
                FrameAccess.getOrCreateContextWithFrame(frame);
            } else if (CompilerDirectives.inCompiledCode()) {
                /* Eagerly allocate a (frameless) context in compiled code (see StartContextRootNode). */
                ContextObject.createVirtual(frame);
            }
            if (isCountableStackFrame()) {
                final SqueakImageContext image = root.image;
                if (image.enteringContextExceedsDepth()) {
                    suspendAndSwitch(frame, image);
                } else if ((flags & ENTER_CHECK_FOR_INTERRUPTS) != 0) {
                    /* Only check for interrupts in non-inlined activations (see StartContextRootNode). */
                    CheckForInterruptsQuickImplNode.create().execute(frame, image);
                }
            }
            if ((flags & ENTER_COPY_COPIED_VALUES) != 0) {
                copyCopiedValues(frame.materialize());
            }
            if ((flags & ENTER_MODIFIES_CONTEXT) != 0) {
                ensureContextReceiverIsNotActive(frame, root.image);
            }
        }
    }

    /**
     * Sets up the frame of a resumption root from its {@link ContextObject}: the frame of the
     * context is copied into the new frame, which then becomes the frame of the context.
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "flags")
    public static final class ResumeContext {
        @Specialization
        static void doResume(final VirtualFrame frame, final int flags,
                        @Bind final SqueakBytecodeRootNode root) {
            final ContextObject context = FrameAccess.getResumedContext(frame);
            assert !context.isDead() : "Terminated contexts cannot be resumed";
            final SqueakImageContext image = root.image;
            /* Resolve any forwarding pointers installed while this Context was suspended off the stack. */
            if (image.objectGraphUtils.isUnfollowNeeded()) {
                FrameAccess.resolveForwardingPointers(context.getTruffleFrame());
            }
            transferFrame(context, frame.materialize(), root.frameInfo);
            context.markAsPotentiallyActiveOnTruffleStack();
            context.clearModifiedSender();
            if (isCountableStackFrame()) {
                image.enteringContextExceedsDepth();
            }
            if ((flags & ENTER_MODIFIES_CONTEXT) != 0) {
                ensureContextReceiverIsNotActive(frame, image);
            }
        }

        @TruffleBoundary
        private static void transferFrame(final ContextObject context, final MaterializedFrame target, final DSLFrameInfo targetInfo) {
            final MaterializedFrame source = context.getTruffleFrame();
            final int sp = FrameAccess.getStackPointer(source);
            /* Arguments and copied values are part of the arguments, which the frames share. */
            final int limit = Math.min(Math.min(sp, targetInfo.getNumStackSlots()), FrameAccess.getNumStackSlots(source));
            for (int i = targetInfo.getNumArgsAndCopied(); i < limit; i++) {
                target.setObject(STACK_START + i, NilObject.nullToNil(FrameAccess.getStackValue(source, i)));
            }
            /* The values of virtual slots have been stored above. */
            target.setLong(PC_AND_SP_SLOT, DSLFrameInfo.encodePCAndSP(FrameAccess.getInstructionPointer(source), sp));
            target.setObject(CONTEXT_SLOT, context);
            context.replaceTruffleFrame(target);
        }
    }

    /** Used by the resume dispatch at the beginning of resumption roots and their loops. */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "pc")
    public static final class ResumePCLessThan {
        @Specialization
        static boolean doCheck(final VirtualFrame frame, final int pc) {
            return DSLFrameInfo.decodePC((int) frame.getLong(PC_AND_SP_SLOT)) < pc;
        }
    }

    /**
     * Ends the resume dispatch: from here on, the frame is running and its pc and sp are derived
     * from its location again.
     */
    @Operation(storeBytecodeIndex = false)
    public static final class ResumeDone {
        @Specialization
        static void doClear(final VirtualFrame frame) {
            frame.clear(PC_AND_SP_SLOT);
        }
    }

    /*
     * Operations for the generic translation, which dispatches on the pc and sp stored in the
     * frame (see SqueakBytecodeTranslator). Its frames always store their state.
     */

    private static int currentState(final VirtualFrame frame) {
        /* Only the pc and the sp. Terminated frames do not match any state. */
        return (int) frame.getLong(PC_AND_SP_SLOT) & (Integer.MIN_VALUE | DSLFrameInfo.encodePCAndSP(DSLFrameInfo.MAX_PC, DSLFrameInfo.MAX_SP));
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class StateLessThan {
        @Specialization
        static boolean doCheck(final VirtualFrame frame, final int pcAndSp) {
            return currentState(frame) < pcAndSp;
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class StateEquals {
        @Specialization
        static boolean doCheck(final VirtualFrame frame, final int pcAndSp) {
            return currentState(frame) == pcAndSp;
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class SetState {
        @Specialization
        static void doSet(final VirtualFrame frame, @SuppressWarnings("unused") final int pcAndSp) {
            frame.setLong(PC_AND_SP_SLOT, pcAndSp);
        }
    }

    /** Raised when execution reaches bytecode that cannot be executed (e.g., unknown bytecodes). */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = String.class, name = "message")
    public static final class UnsupportedBytecode {
        @Specialization
        static void doFail(final VirtualFrame frame, final String message,
                        @Bind final SqueakBytecodeRootNode root) {
            CompilerDirectives.transferToInterpreter();
            throw SqueakException.create(message, "in", root.code, "at pc", FrameAccess.getInstructionPointer(frame), "sp", FrameAccess.getStackPointer(frame));
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class CheckForInterruptsInLoop {
        @Specialization
        static void doCheck(final VirtualFrame frame, final int pcAndSp,
                        @Bind final SqueakBytecodeRootNode root) {
            CheckForInterruptsNode.checkInLoop(frame, root.image, DSLFrameInfo.decodePC(pcAndSp), DSLFrameInfo.decodeSP(pcAndSp));
        }
    }

    /*
     * ========================================================================================
     * Pushes
     * ========================================================================================
     */

    /**
     * Pushes a temporary variable and follows its forwarding pointer. This is a single instruction
     * (instead of a load followed by a check) to keep the number of dispatches low.
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "slot")
    public static final class PushTemp {
        /*
         * The frame slot is read directly (and not through a LocalAccessor) because stack slots
         * are also written from outside of the bytecode (context modifications).
         */
        /*
         * Two specializations for objects, so that compiled code only checks for forwarding
         * pointers if the temporary has held an object that can be forwarded.
         */
        @Specialization(guards = {"frame.isObject(slot)", "isForwardable(frame.getObject(slot))"})
        static Object doForwardable(final VirtualFrame frame, final int slot) {
            return DSLSendNodes.followForwarded((AbstractSqueakObjectWithClassAndHash) frame.getObject(slot));
        }

        @Specialization(guards = {"frame.isObject(slot)", "!isForwardable(frame.getObject(slot))"})
        static Object doOther(final VirtualFrame frame, final int slot) {
            /* Slots with an object never hold null. */
            return frame.getObject(slot);
        }

        @Specialization(guards = "frame.isLong(slot)")
        static long doLong(final VirtualFrame frame, final int slot) {
            return frame.getLong(slot);
        }

        @Specialization(guards = "frame.isDouble(slot)")
        static double doDouble(final VirtualFrame frame, final int slot) {
            return frame.getDouble(slot);
        }

        @Specialization(guards = "frame.isBoolean(slot)")
        static boolean doBoolean(final VirtualFrame frame, final int slot) {
            return frame.getBoolean(slot);
        }

        @Fallback
        @SuppressWarnings("unused")
        static Object doUnset(final VirtualFrame frame, final int slot) {
            return NilObject.SINGLETON;
        }
    }

    /**
     * Pushes the receiver, an argument, or a copied value. These are not stored in frame slots:
     * they are read from the arguments of the frame.
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class PushArgument {
        /* Two specializations: see PushTemp. */
        @Specialization(guards = "isForwardable(getArgument(frame, index))")
        static Object doForwardable(final VirtualFrame frame, final int index) {
            return DSLSendNodes.followForwarded((AbstractSqueakObjectWithClassAndHash) DSLSendNodes.getArgument(frame, index));
        }

        @Specialization(guards = "!isForwardable(getArgument(frame, index))")
        static Object doOther(final VirtualFrame frame, final int index) {
            return DSLSendNodes.getArgument(frame, index);
        }
    }

    /** Stores into an argument or a copied value (only used by unusual bytecode). */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class StoreArgument {
        @Specialization
        static void doStore(final VirtualFrame frame, final int index, final Object value) {
            frame.getArguments()[index] = value;
        }
    }

    /**
     * Pushes an instance variable of the receiver. For receivers that are plain pointers objects,
     * the location of the variable is cached per layout and read directly. Variables that are
     * stored unboxed are also pushed unboxed.
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class PushReceiverVariable {
        @Specialization(guards = {"isPointersObject(receiverObject)", "asPointersObject(receiverObject).getLayout() == cachedLayout",
                        "location.isGeneric()"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT")
        static Object doObject(@SuppressWarnings("unused") final VirtualFrame frame, @SuppressWarnings("unused") final int index,
                        @Bind("getReceiver(frame)") final Object receiverObject,
                        @SuppressWarnings("unused") @Cached("asPointersObject(receiverObject).getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @Bind final Node node,
                        @Exclusive @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.followForwarded(SlotLocation.readObject(DSLSendNodes.asPointersObject(receiverObject), isExtension, addressOrOffset), node, followProfile);
        }

        @Specialization(guards = {"isPointersObject(receiverObject)", "asPointersObject(receiverObject).getLayout() == cachedLayout", "location.isLong()",
                        "isSet(asPointersObject(receiverObject), usedMask)"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT")
        static long doLong(@SuppressWarnings("unused") final VirtualFrame frame, @SuppressWarnings("unused") final int index,
                        @Bind("getReceiver(frame)") final Object receiverObject,
                        @SuppressWarnings("unused") @Cached("asPointersObject(receiverObject).getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @SuppressWarnings("unused") @Cached("location.getUsedMask()") final int usedMask) {
            return SlotLocation.readLong(DSLSendNodes.asPointersObject(receiverObject), isExtension, addressOrOffset);
        }

        @Specialization(guards = {"isPointersObject(receiverObject)", "asPointersObject(receiverObject).getLayout() == cachedLayout", "location.isDouble()",
                        "isSet(asPointersObject(receiverObject), usedMask)"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT")
        static double doDouble(@SuppressWarnings("unused") final VirtualFrame frame, @SuppressWarnings("unused") final int index,
                        @Bind("getReceiver(frame)") final Object receiverObject,
                        @SuppressWarnings("unused") @Cached("asPointersObject(receiverObject).getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @SuppressWarnings("unused") @Cached("location.getUsedMask()") final int usedMask) {
            return SlotLocation.readDouble(DSLSendNodes.asPointersObject(receiverObject), isExtension, addressOrOffset);
        }

        @Specialization(guards = {"isPointersObject(receiverObject)", "asPointersObject(receiverObject).getLayout() == cachedLayout", "location.isBool()",
                        "isSet(asPointersObject(receiverObject), usedMask)"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT")
        static boolean doBoolean(@SuppressWarnings("unused") final VirtualFrame frame, @SuppressWarnings("unused") final int index,
                        @Bind("getReceiver(frame)") final Object receiverObject,
                        @SuppressWarnings("unused") @Cached("asPointersObject(receiverObject).getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @SuppressWarnings("unused") @Cached("location.getUsedMask()") final int usedMask) {
            return SlotLocation.readBoolean(DSLSendNodes.asPointersObject(receiverObject), isExtension, addressOrOffset);
        }

        @Specialization(replaces = {"doObject", "doLong", "doDouble", "doBoolean"})
        static Object doGeneric(final VirtualFrame frame, final int index,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAt0Node at0Node,
                        @Exclusive @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.followForwarded(at0Node.execute(node, FrameAccess.getReceiver(frame), index), node, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class PushLiteralConstant {
        @Specialization
        static Object doPush(final int index,
                        @Bind final SqueakBytecodeRootNode root) {
            return root.code.getAndResolveLiteral(index);
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class PushLiteralVariable {
        /* The value of a read-only binding (e.g., of a class) is cached. */
        @Specialization(guards = {"cachedValue != null", "!isForwarded(cachedValue)"}, excludeForUncached = true)
        static Object doReadOnly(@SuppressWarnings("unused") final int index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @Cached(value = "readOnlyBindingValueOrNull(root, index)", neverDefault = false) final Object cachedValue) {
            return cachedValue;
        }

        @Specialization(replaces = "doReadOnly")
        static Object doGeneric(final int index,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAt0Node at0Node) {
            return readLiteralVariable(root, index, node, at0Node);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PushActiveContext {
        @Specialization
        static Object doPush(final VirtualFrame frame) {
            return FrameAccess.getOrCreateContextWithFrame(frame);
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "size")
    public static final class PushNewArray {
        @Specialization
        static Object doPush(final int size,
                        @Bind final SqueakBytecodeRootNode root) {
            final Object[] values = new Object[size];
            java.util.Arrays.fill(values, NilObject.SINGLETON);
            return ArrayObject.createWithStorage(root.image.arrayClass, values);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PushNewArrayWithValues {
        @Specialization
        static Object doPush(@Variadic final Object[] values,
                        @Bind final SqueakBytecodeRootNode root) {
            return ArrayObject.createWithStorage(root.image.arrayClass, values);
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "indexInVector")
    public static final class PushRemoteTemp {
        @Specialization
        static Object doPush(final int indexInVector, final Object tempVector,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAt0Node at0Node,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.followForwarded(at0Node.execute(node, tempVector, indexInVector), node, followProfile);
        }
    }

    /** Full block closure (SistaV1); the receiver is the receiver of the current frame. */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "literalIndex")
    @ConstantOperand(type = boolean.class, name = "ignoreOuterContext")
    public static final class PushFullClosure {
        @Specialization
        static Object doPush(final VirtualFrame frame, final int literalIndex, final boolean ignoreOuterContext, @Variadic final Object[] copiedValues,
                        @Bind final SqueakBytecodeRootNode root) {
            final CompiledCodeObject block = (CompiledCodeObject) root.code.getLiteral(literalIndex);
            final ContextObject outerContext = ignoreOuterContext ? null : FrameAccess.getOrCreateContextWithFrame(frame);
            return new BlockClosureObject(false, block, block.getNumArgs(), copiedValues, FrameAccess.getReceiver(frame), outerContext);
        }
    }

    /** Full block closure (SistaV1) with an explicit receiver. */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "literalIndex")
    @ConstantOperand(type = boolean.class, name = "ignoreOuterContext")
    public static final class PushFullClosureWithReceiver {
        @Specialization
        static Object doPush(final VirtualFrame frame, final int literalIndex, final boolean ignoreOuterContext, final Object receiver, @Variadic final Object[] copiedValues,
                        @Bind final SqueakBytecodeRootNode root) {
            final CompiledCodeObject block = (CompiledCodeObject) root.code.getLiteral(literalIndex);
            final ContextObject outerContext = ignoreOuterContext ? null : FrameAccess.getOrCreateContextWithFrame(frame);
            return new BlockClosureObject(false, block, block.getNumArgs(), copiedValues, receiver, outerContext);
        }
    }

    /** Embedded ("shadow") block closure. */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = CompiledCodeObject.class, name = "shadowBlock")
    public static final class PushClosure {
        @Specialization
        static Object doPush(final VirtualFrame frame, final CompiledCodeObject shadowBlock, @Variadic final Object[] copiedValues) {
            final ContextObject outerContext = FrameAccess.getOrCreateContextWithFrame(frame);
            return new BlockClosureObject(true, shadowBlock, shadowBlock.getShadowBlockNumArgs(), copiedValues, FrameAccess.getReceiver(frame), outerContext);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PushErrorObject {
        @Specialization
        @TruffleBoundary
        static Object doPush(@Bind final SqueakBytecodeRootNode root) {
            final SqueakImageContext image = root.image;
            final int primFailCode = image.getPrimFailCode();
            final ArrayObject errorTable = image.primitiveErrorTable;
            if (primFailCode < errorTable.getObjectLength()) {
                return errorTable.getObject(primFailCode);
            } else {
                return (long) primFailCode;
            }
        }
    }

    /*
     * ========================================================================================
     * Stores
     * ========================================================================================
     */

    /**
     * Stores into an instance variable of the receiver (see PushReceiverVariable). Only the
     * specialization for objects caches the location itself: specializations with unboxed
     * operands must not have guards on cached values (see DSLReceiverVariableNodes).
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class StoreReceiverVariable {
        @Specialization(guards = {"isPointersObject(receiverObject)", "asPointersObject(receiverObject).getLayout() == cachedLayout",
                        "location.isGeneric()"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT", excludeForUncached = true)
        static void doObject(@SuppressWarnings("unused") final VirtualFrame frame, @SuppressWarnings("unused") final int index, final Object value,
                        @Bind("getReceiver(frame)") final Object receiverObject,
                        @SuppressWarnings("unused") @Cached("asPointersObject(receiverObject).getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset) {
            SlotLocation.writeObject(DSLSendNodes.asPointersObject(receiverObject), isExtension, addressOrOffset, value);
        }

        @Specialization
        static void doLong(final VirtualFrame frame, final int index, final long value,
                        @Bind final Node node,
                        @Cached final WriteLongNode writeNode) {
            writeNode.execute(node, FrameAccess.getReceiver(frame), index, value);
        }

        @Specialization
        static void doDouble(final VirtualFrame frame, final int index, final double value,
                        @Bind final Node node,
                        @Cached final WriteDoubleNode writeNode) {
            writeNode.execute(node, FrameAccess.getReceiver(frame), index, value);
        }

        @Specialization
        static void doBoolean(final VirtualFrame frame, final int index, final boolean value,
                        @Bind final Node node,
                        @Cached final WriteBooleanNode writeNode) {
            writeNode.execute(node, FrameAccess.getReceiver(frame), index, value);
        }

        /*
         * Also handles objects that the current location of the variable cannot store. Does not
         * replace doObject: the first store into a variable changes the layout.
         */
        @Specialization
        static void doGeneric(final VirtualFrame frame, final int index, final Object value,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, FrameAccess.getReceiver(frame), index, value);
        }
    }

    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "index")
    public static final class StoreLiteralVariable {
        @Specialization
        static void doStore(final int index, final Object value,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, root.code.getAndResolveLiteral(index), ASSOCIATION.VALUE, value);
        }
    }

    /**
     * The value is the first operand: nothing but the values of the Squeak stack may be on the
     * operand stack while the value is computed (see DSLFrameInfo.OperandRecipe).
     */
    @Operation(storeBytecodeIndex = false)
    @ConstantOperand(type = int.class, name = "indexInVector")
    public static final class StoreRemoteTemp {
        @Specialization
        static void doStore(final int indexInVector, final Object value, final Object tempVector,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, tempVector, indexInVector, value);
        }
    }

    /*
     * ========================================================================================
     * Sends
     *
     * The operations hold the dispatch nodes directly (see DSLSendNodes). The frame can be
     * observed during a send: its pc and sp are then found through the constant operand of the
     * instruction (see FrameAccess), they are never stored by the send itself.
     * ========================================================================================
     */

    private static boolean testBoolean(final VirtualFrame frame, final int jumpPcAndSp, final boolean expected, final Object value, final SqueakBytecodeRootNode root) {
        if (value instanceof final Boolean booleanValue) {
            return booleanValue == expected;
        } else {
            throw sendMustBeBoolean(frame, jumpPcAndSp, value, root);
        }
    }

    private static SqueakException sendMustBeBoolean(final VirtualFrame frame, final int pcAndSp, final Object value, final SqueakBytecodeRootNode root) {
        CompilerDirectives.transferToInterpreter();
        /* A send without a call node, and with another state than the one of the instruction: store it. */
        frame.setLong(PC_AND_SP_SLOT, pcAndSp);
        final SqueakImageContext image = root.image;
        image.mustBeBooleanSelector.executeAsSymbolSlow(image, frame, value);
        throw SqueakException.create("Should not be reached");
    }

    /*
     * Some sends read their receiver (and argument) directly from a simple source (the receiver,
     * an argument, or a temporary) instead of from the
     * operand stack. This saves the instructions that push these values. The translator only uses
     * them if nothing can change the source between the original push and the send.
     */
    private static Object loadSource(final VirtualFrame frame, final int source, final Node node, final InlinedConditionProfile followProfile) {
        CompilerAsserts.partialEvaluationConstant(source);
        final int index = source & SOURCE_INDEX_MASK;
        final int kind = source >>> SOURCE_SHIFT;
        final Object value;
        if (kind == SOURCE_ARGUMENT >>> SOURCE_SHIFT) {
            value = frame.getArguments()[index];
        } else {
            assert kind == SOURCE_TEMP >>> SOURCE_SHIFT;
            if (CompilerDirectives.injectBranchProbability(CompilerDirectives.LIKELY_PROBABILITY, frame.isObject(index))) {
                value = frame.getObject(index);
            } else {
                /* Receivers and arguments of sends are rarely unboxed or unset. */
                return slotValue(frame, index);
            }
        }
        return DSLSendNodes.followForwarded(value, node, followProfile);
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class Send0 {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver,
                        @Bind final Node node,
                        @Cached(value = "createDispatch0(selector)", uncached = "noDispatch0()") final Dispatch0Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send0(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class Send1 {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class Send2 {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1, final Object arg2,
                        @Bind final Node node,
                        @Cached(value = "createDispatch2(selector)", uncached = "noDispatch2()") final Dispatch2Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send2(frame, node, selector, receiver, arg1, arg2, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "receiverSource")
    public static final class Send0From {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int receiverSource,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached(value = "createDispatch0(selector)", uncached = "noDispatch0()") final Dispatch0Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            return DSLSendNodes.send0(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "receiverSource")
    public static final class Send1From {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int receiverSource, final Object arg1,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "receiverSource")
    @ConstantOperand(type = int.class, name = "argumentSource")
    public static final class Send1From2 {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int receiverSource, final int argumentSource,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached final InlinedConditionProfile argumentProfile,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            final Object arg1 = loadSource(frame, argumentSource, node, argumentProfile);
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "receiverSource")
    public static final class Send2From {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int receiverSource, final Object arg1, final Object arg2,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached(value = "createDispatch2(selector)", uncached = "noDispatch2()") final Dispatch2Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            return DSLSendNodes.send2(frame, node, selector, receiver, arg1, arg2, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class Send0Test {
        @Specialization
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch0(selector)", uncached = "noDispatch0()") final Dispatch0Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send0(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class Send1Test {
        @Specialization
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    @ConstantOperand(type = int.class, name = "receiverSource")
    public static final class Send0TestFrom {
        @Specialization
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final int receiverSource,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached(value = "createDispatch0(selector)", uncached = "noDispatch0()") final Dispatch0Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send0(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    @ConstantOperand(type = int.class, name = "receiverSource")
    public static final class Send1TestFrom {
        @Specialization
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final int receiverSource, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    @ConstantOperand(type = int.class, name = "receiverSource")
    @ConstantOperand(type = int.class, name = "argumentSource")
    public static final class Send1TestFrom2 {
        @Specialization
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final int receiverSource,
                        final int argumentSource,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile receiverProfile,
                        @Cached final InlinedConditionProfile argumentProfile,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final Object receiver = loadSource(frame, receiverSource, node, receiverProfile);
            final Object arg1 = loadSource(frame, argumentSource, node, argumentProfile);
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class SendN {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, @Variadic final Object[] arguments,
                        @Bind final Node node,
                        @Cached(value = "createDispatchNary(selector)", uncached = "noDispatchNary()") final DispatchNaryNode dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.sendN(frame, node, selector, receiver, arguments, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(forceCached = true, storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class SuperSend {
        @Specialization
        static Object doSend(final VirtualFrame frame, @SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver,
                        @Variadic final Object[] arguments,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached("createDispatchSuper(root, selector)") final DispatchSuperNaryNode dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.sendSuper(frame, node, receiver, arguments, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(forceCached = true, storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class DirectedSuperSend {
        @Specialization
        static Object doSend(final VirtualFrame frame, @SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object lookupClass,
                        final Object receiver,
                        @Variadic final Object[] arguments,
                        @Bind final Node node,
                        @Cached("createDispatchDirectedSuper(selector)") final DispatchDirectedSuperNaryNode dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.sendDirectedSuper(frame, node, ((ClassObject) lookupClass).getResolvedSuperclass(), receiver, arguments, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class SendValue {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver,
                        @Bind final Node node,
                        @Cached(value = "createDispatchValue()", uncached = "noDispatchValue()") final DispatchValueNode dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.sendValue(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class SendValueWithArg {
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatchValueWithArg()", uncached = "noDispatchValueWithArg()") final DispatchValueWithArgNode dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.sendValueWithArg(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    /*
     * ========================================================================================
     * Special selectors with fast paths
     * ========================================================================================
     */

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimAdd {
        @Specialization(rewriteOn = ArithmeticException.class)
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return Math.addExact(lhs, rhs);
        }

        @Specialization(replaces = "doLong")
        static Object doLongWithOverflow(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs,
                        @Bind final SqueakBytecodeRootNode root) {
            return LargeIntegers.add(root.image, lhs, rhs);
        }

        /* Results that cannot be represented as SmallFloat64 are boxed by the primitive. */
        @Specialization(guards = "isUnboxableResult(lhs, rhs)")
        static double doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs + rhs;
        }

        static boolean isUnboxableResult(final double lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs + rhs);
        }

        /*
         * Like the float primitives, which accept SmallIntegers that are exactly representable as
         * doubles.
         */
        @Specialization(guards = {"isExactDouble(lhs)", "isUnboxableLongDoubleResult(lhs, rhs)"})
        static double doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs + rhs;
        }

        @Specialization(guards = {"isExactDouble(rhs)", "isUnboxableDoubleLongResult(lhs, rhs)"})
        static double doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs + rhs;
        }

        static boolean isUnboxableLongDoubleResult(final long lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs + rhs);
        }

        static boolean isUnboxableDoubleLongResult(final double lhs, final long rhs) {
            return FloatObject.isUnboxable(lhs + rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimSubtract {
        @Specialization(rewriteOn = ArithmeticException.class)
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return Math.subtractExact(lhs, rhs);
        }

        @Specialization(replaces = "doLong")
        static Object doLongWithOverflow(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs,
                        @Bind final SqueakBytecodeRootNode root) {
            return LargeIntegers.subtract(root.image, lhs, rhs);
        }

        /* Results that cannot be represented as SmallFloat64 are boxed by the primitive. */
        @Specialization(guards = "isUnboxableResult(lhs, rhs)")
        static double doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs - rhs;
        }

        static boolean isUnboxableResult(final double lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs - rhs);
        }

        /*
         * Like the float primitives, which accept SmallIntegers that are exactly representable as
         * doubles.
         */
        @Specialization(guards = {"isExactDouble(lhs)", "isUnboxableLongDoubleResult(lhs, rhs)"})
        static double doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs - rhs;
        }

        @Specialization(guards = {"isExactDouble(rhs)", "isUnboxableDoubleLongResult(lhs, rhs)"})
        static double doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs - rhs;
        }

        static boolean isUnboxableLongDoubleResult(final long lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs - rhs);
        }

        static boolean isUnboxableDoubleLongResult(final double lhs, final long rhs) {
            return FloatObject.isUnboxable(lhs - rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimMultiply {
        @Specialization(rewriteOn = ArithmeticException.class)
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return Math.multiplyExact(lhs, rhs);
        }

        @Specialization(replaces = "doLong")
        static Object doLongWithOverflow(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs,
                        @Bind final SqueakBytecodeRootNode root) {
            return LargeIntegers.multiply(root.image, lhs, rhs);
        }

        /* Results that cannot be represented as SmallFloat64 are boxed by the primitive. */
        @Specialization(guards = "isUnboxableResult(lhs, rhs)")
        static double doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs * rhs;
        }

        static boolean isUnboxableResult(final double lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs * rhs);
        }

        /*
         * Like the float primitives, which accept SmallIntegers that are exactly representable as
         * doubles.
         */
        @Specialization(guards = {"isExactDouble(lhs)", "isUnboxableLongDoubleResult(lhs, rhs)"})
        static double doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs * rhs;
        }

        @Specialization(guards = {"isExactDouble(rhs)", "isUnboxableDoubleLongResult(lhs, rhs)"})
        static double doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs * rhs;
        }

        static boolean isUnboxableLongDoubleResult(final long lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs * rhs);
        }

        static boolean isUnboxableDoubleLongResult(final double lhs, final long rhs) {
            return FloatObject.isUnboxable(lhs * rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    /** Smalltalk {@code /}: exact integer division and float division. */
    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimDivide {
        @Specialization(guards = {"rhs != 0", "!isOverflowDivision(lhs, rhs)", "isExact(lhs, rhs)"})
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs / rhs;
        }

        @Specialization(guards = "isUnboxableResult(lhs, rhs)")
        static double doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs / rhs;
        }

        /*
         * Like the float primitives, which accept SmallIntegers that are exactly representable as
         * doubles.
         */
        @Specialization(guards = {"isExactDouble(lhs)", "isUnboxableLongDoubleResult(lhs, rhs)"})
        static double doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs / rhs;
        }

        @Specialization(guards = {"isExactDouble(rhs)", "isUnboxableDoubleLongResult(lhs, rhs)"})
        static double doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs / rhs;
        }

        static boolean isUnboxableLongDoubleResult(final long lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs / rhs);
        }

        static boolean isUnboxableDoubleLongResult(final double lhs, final long rhs) {
            return FloatObject.isUnboxable(lhs / rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }

        static boolean isOverflowDivision(final long lhs, final long rhs) {
            return lhs == Long.MIN_VALUE && rhs == -1;
        }

        static boolean isExact(final long lhs, final long rhs) {
            return lhs % rhs == 0;
        }

        /* Division by zero does not produce a finite result. */
        static boolean isUnboxableResult(final double lhs, final double rhs) {
            return FloatObject.isUnboxable(lhs / rhs);
        }
    }

    /** Smalltalk {@code \\} (floored modulo). */
    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimMod {
        @Specialization(guards = "rhs != 0")
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return Math.floorMod(lhs, rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimBitShift {
        @Specialization(guards = {"0 <= rhs", "rhs < 64", "isLosslessShift(lhs, rhs)"})
        static long doLeft(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs << rhs;
        }

        @Specialization(guards = "isRightShift(rhs)")
        static long doRight(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs >> -rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }

        static boolean isLosslessShift(final long lhs, final long rhs) {
            return lhs << rhs >> rhs == lhs;
        }

        static boolean isRightShift(final long rhs) {
            return -Long.SIZE < rhs && rhs < 0;
        }
    }

    /**
     * {@code at:} with fast paths for instances of Array, as long as its {@code at:} is the basic
     * primitive (the assumptions are the ones of a regular send). The guards do not use cached
     * values on purpose (see DSLReceiverVariableNodes).
     */
    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimAt {
        @Specialization(guards = {"isArray(root, receiver)", "receiver.isObjectType()",
                        "isInBounds(index, receiver.getObjectLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static Object doObjects(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 1, 60)", dimensions = 1, neverDefault = true) final Assumption[] assumptions,
                        @Bind final Node node,
                        @Exclusive @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.followForwarded(receiver.getObject(index - 1), node, followProfile);
        }

        @Specialization(guards = {"isArray(root, receiver)", "receiver.isLongType()", "isInBounds(index, receiver.getLongLength())",
                        "hasLongAt(receiver, index)"}, assumptions = "assumptions", excludeForUncached = true)
        static long doLongs(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 1, 60)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            return receiver.getLong(index - 1);
        }

        @Specialization(guards = {"isArray(root, receiver)", "receiver.isBooleanType()", "isInBounds(index, receiver.getBooleanLength())",
                        "hasBooleanAt(receiver, index)"}, assumptions = "assumptions", excludeForUncached = true)
        static boolean doBooleans(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 1, 60)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            return receiver.getByte(index - 1) == ArrayObject.BOOLEAN_TRUE_TAG;
        }

        @Specialization(guards = {"isArray(root, receiver)", "receiver.isEmptyType()",
                        "isInBounds(index, receiver.getEmptyLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static Object doEmpty(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final ArrayObject receiver,
                        @SuppressWarnings("unused") final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 1, 60)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            return NilObject.SINGLETON;
        }

        /* Byte strings and byte arrays, like the at: fast path of other VMs. */
        @Specialization(guards = {"isByteString(root, receiver)", "isInBounds(index, receiver.getByteLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static Object doByteString(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final NativeObject receiver, final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(byteStringClass(root), selector, 1, 63)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            return (char) (receiver.getByte(index - 1) & 0xFF);
        }

        @Specialization(guards = {"isByteArray(root, receiver)", "isInBounds(index, receiver.getByteLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static long doByteArray(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final NativeObject receiver, final long index,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(byteArrayClass(root), selector, 1, 60)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            return receiver.getByte(index - 1) & 0xFF;
        }

        /* Not a fallback: its guard would have to check the cached guards of the other specializations. */
        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Exclusive @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    /** {@code at:put:} with fast paths for arrays (see PrimAt). */
    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimAtPut {
        @Specialization(guards = {"isArray(root, receiver)", "receiver.isObjectType()",
                        "isInBounds(index, receiver.getObjectLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static Object doObjects(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index,
                        final Object value,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 2, 61)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            receiver.setObject(index - 1, value);
            return value;
        }

        @Specialization(guards = {"isArray(root, receiver)", "receiver.isLongType()", "isInBounds(index, receiver.getLongLength())",
                        "!isLongNilTag(value)"}, assumptions = "assumptions", excludeForUncached = true)
        static long doLongs(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index, final long value,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 2, 61)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            receiver.setLong(index - 1, value);
            return value;
        }

        @Specialization(guards = {"isArray(root, receiver)", "receiver.isBooleanType()",
                        "isInBounds(index, receiver.getBooleanLength())"}, assumptions = "assumptions", excludeForUncached = true)
        static boolean doBooleans(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver, final long index,
                        final boolean value,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @SuppressWarnings("unused") @Cached(value = "primitiveAssumptions(arrayClass(root), selector, 2, 61)", dimensions = 1, neverDefault = true) final Assumption[] assumptions) {
            receiver.setByte(index - 1, value ? ArrayObject.BOOLEAN_TRUE_TAG : ArrayObject.BOOLEAN_FALSE_TAG);
            return value;
        }

        @Specialization
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1, final Object arg2,
                        @Bind final Node node,
                        @Cached(value = "createDispatch2(selector)", uncached = "noDispatch2()") final Dispatch2Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send2(frame, node, selector, receiver, arg1, arg2, dispatchNode, returnProfile, followProfile);
        }
    }

    /** Smalltalk {@code //} (floored division). */
    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimDiv {
        @Specialization(guards = {"rhs != 0", "!isOverflowDivision(lhs, rhs)"})
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return Math.floorDiv(lhs, rhs);
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }

        static boolean isOverflowDivision(final long lhs, final long rhs) {
            return lhs == Long.MIN_VALUE && rhs == -1;
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimBitAnd {
        @Specialization
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs & rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimBitOr {
        @Specialization
        static long doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs | rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimLessThan {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs < rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs < rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs < rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs < rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimGreaterThan {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs > rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs > rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs > rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs > rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimLessOrEqual {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs <= rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs <= rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs <= rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs <= rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimGreaterOrEqual {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs >= rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs >= rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs >= rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs >= rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimEqual {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs == rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs == rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs == rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs == rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimNotEqual {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final long rhs) {
            return lhs != rhs;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final double rhs) {
            return lhs != rhs;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final long lhs, final double rhs) {
            return lhs != rhs;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final double lhs, final long rhs) {
            return lhs != rhs;
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class PrimSize {
        @Specialization(guards = "isByteString(root, receiver)")
        static long doByteString(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final NativeObject receiver,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root) {
            return receiver.getByteLength();
        }

        @Specialization(guards = "isArray(root, receiver)")
        static long doArray(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final ArrayObject receiver,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(inline = true) final ArrayObjectSizeNode sizeNode) {
            return sizeNode.execute(node, receiver);
        }

        @Specialization(guards = "isByteArray(root, receiver)")
        static long doByteArray(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final NativeObject receiver,
                        @SuppressWarnings("unused") @Bind final SqueakBytecodeRootNode root) {
            return receiver.getByteLength();
        }

        @Fallback
        static Object doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final Object receiver,
                        @Bind final Node node,
                        @Cached(value = "createDispatch0(selector)", uncached = "noDispatch0()") final Dispatch0Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return DSLSendNodes.send0(frame, node, selector, receiver, dispatchNode, returnProfile, followProfile);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PrimIdentical {
        @Specialization
        static boolean doIdentical(final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectIdentityNode identityNode) {
            return identityNode.execute(node, receiver, arg1);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PrimNotIdentical {
        @Specialization
        static boolean doNotIdentical(final Object receiver, final Object arg1,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectIdentityNode identityNode) {
            return !identityNode.execute(node, receiver, arg1);
        }
    }

    @Operation(storeBytecodeIndex = false)
    public static final class PrimClass {
        @Specialization
        static Object doClass(final Object receiver,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectClassNode classNode) {
            return classNode.executeLookup(node, receiver);
        }
    }

    /*
     * ========================================================================================
     * Control flow
     * ========================================================================================
     */

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class IsTrue {
        @Specialization
        static boolean doBoolean(@SuppressWarnings("unused") final int pcAndSp, final boolean value) {
            return value;
        }

        @Fallback
        static boolean doMustBeBoolean(final VirtualFrame frame, final int pcAndSp, final Object value,
                        @Bind final SqueakBytecodeRootNode root) {
            throw sendMustBeBoolean(frame, pcAndSp, value, root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = int.class, name = "pcAndSp")
    public static final class IsFalse {
        @Specialization
        static boolean doBoolean(@SuppressWarnings("unused") final int pcAndSp, final boolean value) {
            return !value;
        }

        @Fallback
        static boolean doMustBeBoolean(final VirtualFrame frame, final int pcAndSp, final Object value,
                        @Bind final SqueakBytecodeRootNode root) {
            throw sendMustBeBoolean(frame, pcAndSp, value, root);
        }
    }

    /*
     * Comparisons whose result is only used by a conditional jump: they directly produce the
     * condition, which saves a separate instruction for the conversion (see also the sends above).
     */

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimLessThanTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs < rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs < rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs < rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs < rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimGreaterThanTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs > rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs > rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs > rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs > rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimLessOrEqualTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs <= rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs <= rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs <= rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs <= rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimGreaterOrEqualTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs >= rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs >= rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs >= rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs >= rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimEqualTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs == rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs == rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs == rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs == rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    @Operation(storeBytecodeIndex = true)
    @ConstantOperand(type = NativeObject.class, name = "selector")
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @ConstantOperand(type = int.class, name = "jumpPcAndSp")
    @ConstantOperand(type = boolean.class, name = "expected")
    public static final class PrimNotEqualTest {
        @Specialization
        static boolean doLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final long rhs) {
            return lhs != rhs == expected;
        }

        @Specialization
        static boolean doDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final double rhs) {
            return lhs != rhs == expected;
        }

        /* Integers that are exactly representable as doubles compare like the float primitives do. */
        @Specialization(guards = "isExactDouble(lhs)")
        static boolean doLongDouble(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final long lhs, final double rhs) {
            return lhs != rhs == expected;
        }

        @Specialization(guards = "isExactDouble(rhs)")
        static boolean doDoubleLong(@SuppressWarnings("unused") final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, @SuppressWarnings("unused") final int jumpPcAndSp,
                        final boolean expected, final double lhs, final long rhs) {
            return lhs != rhs == expected;
        }

        @Fallback
        static boolean doSend(final VirtualFrame frame, final NativeObject selector, @SuppressWarnings("unused") final int pcAndSp, final int jumpPcAndSp, final boolean expected,
                        final Object receiver, final Object arg1,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch1(selector)", uncached = "noDispatch1()") final Dispatch1Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            return testBoolean(frame, jumpPcAndSp, expected, DSLSendNodes.send1(frame, node, selector, receiver, arg1, dispatchNode, returnProfile, followProfile), root);
        }
    }

    /**
     * Return from a method, or local return from a block (i.e., return to the sender).
     */
    @Return
    @ConstantOperand(type = int.class, name = "sp")
    @SuppressWarnings("truffle") // @Return has no storeBytecodeIndex attribute in this Truffle version
    public static final class NormalReturn {
        @Specialization
        static Object doReturn(final VirtualFrame frame, final int sp, final Object value,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached final InlinedBranchProfile modifiedSenderProfile) {
            final ContextObject context = FrameAccess.getContext(frame);
            /* Without a context, nothing can refer to the frame after the return. */
            if (context != null) {
                if (context.hasModifiedSender()) {
                    modifiedSenderProfile.enter(node);
                    final Object sender = FrameAccess.getSender(frame);
                    if (sender instanceof final ContextObject ctx && !ctx.isDead()) {
                        throw new NonVirtualReturn(value, ctx);
                    } else {
                        throw cannotReturn(frame, value);
                    }
                }
                FrameAccess.terminateDSLFrame(frame, sp);
            }
            exitContext(root);
            return value;
        }
    }

    /**
     * Method return ("^") executed in a block: returns to the sender of the block's home context.
     */
    @Return
    @ConstantOperand(type = int.class, name = "pcAndSp")
    @SuppressWarnings("truffle")
    public static final class NonLocalReturnFromBlock {
        @Specialization
        static Object doReturn(final VirtualFrame frame, @SuppressWarnings("unused") final int pcAndSp, final Object value,
                        @Bind final SqueakBytecodeRootNode root,
                        @Bind final Node node,
                        @Cached(value = "createDispatch2(root.getAboutToReturnSelector())", uncached = "noDispatch2()") final Dispatch2Node dispatchNode,
                        @Cached final InlinedBranchProfile returnProfile,
                        @Cached final InlinedConditionProfile followProfile) {
            final ContextObject homeContext = FrameAccess.getClosure(frame).getHomeContext();
            if (homeContext.canReturnToSender()) {
                final ContextObject firstMarkedContext = firstUnwindMarkedOrThrowNLR(FrameAccess.getSender(frame), homeContext, value);
                if (firstMarkedContext != null) {
                    DSLSendNodes.send2(frame, node, root.getAboutToReturnSelector(), FrameAccess.getOrCreateContextWithFrame(frame), value, firstMarkedContext, dispatchNode, returnProfile,
                                    followProfile);
                }
            }
            throw cannotReturn(frame, value);
        }
    }

    protected final NativeObject getAboutToReturnSelector() {
        return image.aboutToReturnSelector;
    }
}
