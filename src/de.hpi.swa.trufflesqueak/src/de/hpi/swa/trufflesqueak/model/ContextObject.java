/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import java.util.Arrays;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;

public final class ContextObject extends AbstractSqueakObjectWithHash {
    public static final int NIL_PC_THRESHOLD = 0;
    public static final int NIL_PC_STACK_NOT_NIL_VALUE = -1;
    public static final int NIL_PC_STACK_NIL_VALUE = -2;

    private static final Class<?> CONCRETE_MATERIALIZED_FRAME_CLASS = Truffle.getRuntime().createMaterializedFrame(new Object[0]).getClass();

    public enum FrameHandling {
        /** Enumerate live objects in Truffle frames (Read-Only). */
        SCAN,
        /** Enumerate live objects and nil dead objects in Truffle frames (Read-Write). */
        SCRUB
    }

    private Object senderOrFrameOrSize;

    public ContextObject(final SqueakImageChunk chunk) {
        super(chunk);
        senderOrFrameOrSize = chunk;
    }

    public ContextObject(final int size) {
        super();
        senderOrFrameOrSize = size;
        assert size == CONTEXT.SMALL_FRAMESIZE || size == CONTEXT.LARGE_FRAMESIZE || size == CONTEXT.HUGE_FRAMESIZE;
    }

    private ContextObject(final VirtualFrame frame) {
        super();
        FrameAccess.assertSenderNotNull(frame);
        this.senderOrFrameOrSize = FrameAccess.getSender(frame);
        FrameAccess.setContext(frame, this);
    }

    private ContextObject(final MaterializedFrame frame) {
        super();
        FrameAccess.assertSenderNotNull(frame);
        this.senderOrFrameOrSize = frame;
        this.setMarkedCodeFlags();
        FrameAccess.setContext(frame, this);
    }

    @TruffleBoundary
    private ContextObject(final ContextObject original) {
        super(original);
        // Copy modified sender flag and the marked code flags.
        setAllBooleanBits(original.getAllBooleanBits());
        // Create shallow copy of Truffle frame
        final FrameDescriptor frameDescriptor = original.getTruffleFrame().getFrameDescriptor();
        senderOrFrameOrSize = Truffle.getRuntime().createMaterializedFrame(original.getTruffleFrame().getArguments().clone(), frameDescriptor);
        FrameAccess.copySlotsExceptContext(original.getTruffleFrame(), getTruffleFrame());
        FrameAccess.setContext(getTruffleFrame(), this);
    }

    public static ContextObject createVirtual(final VirtualFrame frame) {
        return new ContextObject(frame);
    }

    public static ContextObject createMaterialized(final MaterializedFrame frame) {
        return new ContextObject(frame);
    }

    public static ContextObject createCopy(final ContextObject original) {
        return new ContextObject(original);
    }

    /*
     * Frameless contexts captured by closures.
     *
     * In compiled code, materializing the Truffle frame forces every slot access of the rest of the
     * activation to the heap (with GC barriers). Closures therefore capture the frameless context of
     * their outer activation and only keep a reference to the frame arguments (sender, closure,
     * receiver, arguments). A captured frameless context is always active on the Truffle stack: the
     * frame is materialized into the context when the activation is left (see
     * StartContextRootNode#execute) or found on the stack when the context is accessed otherwise
     * (see #materializeFromFrames).
     */
    public void markCapturedByClosure(final Object[] frameArguments) {
        if (!(senderOrFrameOrSize instanceof MaterializedFrame)) {
            senderOrFrameOrSize = frameArguments;
        }
    }

    public boolean isCapturedWithoutFrame() {
        return senderOrFrameOrSize instanceof Object[];
    }

    private Object[] getCapturedFrameArguments() {
        return (Object[]) senderOrFrameOrSize;
    }

    private void ensureFrameIfCaptured() {
        if (isCapturedWithoutFrame()) {
            materializeFromFrames();
        }
    }

    @Override
    public void fillin(final SqueakImageChunk chunk) {
        assert chunk.getWordSize() > CONTEXT.TEMP_FRAME_START;
        final CompiledCodeObject code = (CompiledCodeObject) chunk.getPointer(CONTEXT.METHOD);
        final AbstractSqueakObject sender = (AbstractSqueakObject) chunk.getPointer(CONTEXT.SENDER_OR_NIL);
        assert sender != null : "sender should not be null";
        final Object closureOrNil = chunk.getPointer(CONTEXT.CLOSURE_OR_NIL);
        final BlockClosureObject closure;
        final int numArgs;
        final CompiledCodeObject methodOrBlock;
        if (closureOrNil == NilObject.SINGLETON) {
            closure = null;
            methodOrBlock = code;
            numArgs = code.getNumArgs();
        } else {
            closure = (BlockClosureObject) closureOrNil;
            numArgs = closure.getNumArgs() + closure.getNumCopied();
            if (code.isCompiledMethod()) {
                closure.fillin(chunk.getChunk(CONTEXT.CLOSURE_OR_NIL));
                methodOrBlock = closure.getCompiledBlock();
            } else {
                assert closure.isAFullBlockClosure();
                methodOrBlock = code;
            }
        }
        final int endArguments = CONTEXT.TEMP_FRAME_START + numArgs;
        final Object[] arguments = chunk.getPointers(CONTEXT.RECEIVER, endArguments);
        final Object[] frameArguments = FrameAccess.newWith(sender, closure, arguments);
        CompilerDirectives.transferToInterpreterAndInvalidate();
        assert senderOrFrameOrSize == chunk;
        senderOrFrameOrSize = Truffle.getRuntime().createMaterializedFrame(frameArguments, methodOrBlock.getFrameDescriptor());
        setMarkedCodeFlags();
        FrameAccess.setContext(getTruffleFrame(), this);
        final Object pc = chunk.getPointer(CONTEXT.INSTRUCTION_POINTER);
        if (pc == NilObject.SINGLETON) {
            removeInstructionPointer();
        } else {
            setInstructionPointer(MiscUtils.toIntExact((long) pc) - methodOrBlock.getInitialPC());
        }
        // OSVM interprets non-integers as zero: see Interpreter>>fetchStackPointerOf:
        final Object sp = chunk.getPointer(CONTEXT.STACKPOINTER);
        final int stackPointer = sp instanceof Long spLong ? MiscUtils.toIntExact(spLong) : 0;
        setStackPointer(stackPointer);
        for (int i = 0; i < stackPointer; i++) {
            atTempPut(i, chunk.getPointer(CONTEXT.TEMP_FRAME_START + i));
        }
    }

    public CompiledCodeObject getMethodFromChunk() {
        if (senderOrFrameOrSize instanceof final SqueakImageChunk chunk) {
            return (CompiledCodeObject) chunk.getPointer(CONTEXT.METHOD);
        } else {
            return getCodeObject();
        }
    }

    @Override
    public ClassObject getSqueakClass() {
        return getSqueakClass(SqueakImageContext.getSlow());
    }

    @Override
    public ClassObject getSqueakClass(final SqueakImageContext image) {
        return image.methodContextClass;
    }

    @Override
    protected AbstractSqueakObjectWithHash getForwardingPointer() {
        return this; // ContextObject cannot be forwarded
    }

    @Override
    public AbstractSqueakObjectWithHash resolveForwardingPointer() {
        return this; // ContextObject cannot be forwarded
    }

    public CompiledCodeObject getMethodOrBlock() {
        return hasClosure() ? getClosure().getCompiledBlock() : getCodeObject();
    }

    public CallTarget getResumptionCallTarget() {
        return getMethodOrBlock().getResumptionCallTarget();
    }

    private MaterializedFrame getOrCreateTruffleFrame() {
        ensureFrameIfCaptured();
        if (!hasTruffleFrame()) {
            senderOrFrameOrSize = createTruffleFrame(this);
            setMarkedCodeFlags();
        }
        return getTruffleFrame();
    }

    @TruffleBoundary
    private static MaterializedFrame createTruffleFrame(final ContextObject context) {
        // Method is unknown, use dummy frame instead
        final Object[] dummyArguments = FrameAccess.newWith(1);
        final CompiledCodeObject dummyMethod = SqueakImageContext.getSlow().dummyMethod;
        final MaterializedFrame truffleFrame = Truffle.getRuntime().createMaterializedFrame(dummyArguments, dummyMethod.getFrameDescriptor());
        FrameAccess.setContext(truffleFrame, context);
        FrameAccess.setInstructionPointer(truffleFrame, 0);
        FrameAccess.setStackPointer(truffleFrame, 0);
        return truffleFrame;
    }

    public Object getFrameSender() {
        if (hasTruffleFrame()) {
            return FrameAccess.getSender(getTruffleFrame());
        } else if (isCapturedWithoutFrame()) {
            return FrameAccess.ensureValidSender(getCapturedFrameArguments()[FrameAccess.getSenderIndex()]);
        } else {
            return FrameAccess.ensureValidSender(senderOrFrameOrSize);
        }
    }

    public Object getSender() {
        final Object sender = getFrameSender();
        if (sender instanceof final ContextObject senderContext && !senderContext.hasTruffleFrame()) {
            senderContext.materializeFromFrames();
        }
        return sender;
    }

    @TruffleBoundary
    public void materializeFromFrames() {
        senderOrFrameOrSize = FrameAccess.findFrameForContext(this);
        setMarkedCodeFlags();
        getCodeObject().getDoesNotNeedThisContextAssumption().invalidate();
    }

    /* Context has modified sender flag */
    public boolean hasModifiedSender() {
        return isBooleanASet();
    }

    public void clearModifiedSender() {
        clearBooleanABit();
    }

    public void setModifiedSender() {
        setBooleanABit();
    }

    /* Marked code flags (implemented in object header flags). */
    private void setMarkedCodeFlags() {
        if (getCodeObject().isUnwindMarked() && !hasClosure()) {
            setUnwindMarked();
        } else if (getCodeObject().isExceptionHandlerMarked()) {
            setExceptionHandlerMarked();
        }
    }

    private void resetMarkedCodeFlags() {
        clearUnwindMarked();
        clearExceptionHandlerMarked();
    }

    /**
     * Returns <code>true</code> if method is unwind-marked. In this case, the ContextObject must
     * always have a frame.
     */
    public boolean isUnwindMarked() {
        return isBooleanBSet();
    }

    private void setUnwindMarked() {
        setBooleanBBit();
    }

    private void clearUnwindMarked() {
        clearBooleanBBit();
    }

    /**
     * Returns <code>true</code> if method is exception-handler-marked. In this case, the
     * ContextObject must always have a frame.
     */
    public boolean isExceptionHandlerMarked() {
        return isBooleanCSet();
    }

    private void setExceptionHandlerMarked() {
        setBooleanCBit();
    }

    private void clearExceptionHandlerMarked() {
        clearBooleanCBit();
    }

    /**
     * Returns true if the Context might be currently executing on the Truffle stack. This acts as a
     * fast-path flag to avoid expensive {@link #isActuallyActiveOnTruffleStack()} checks. Returns false
     * if it is guaranteed to have been forced to the heap or suspended.
     * <p>
     * Note: We use inverted bit logic (0 = potentially active, 1 = inactive) to take advantage of
     * default zero-initialization. This ensures newly created Contexts safely default to requiring
     * a stack check.
     */
    public boolean isPotentiallyActiveOnTruffleStack() {
        return !isBooleanDSet();
    }

    /**
     * Caches the state indicating this Context is no longer active on the stack. Used to avoid
     * repeated Truffle frame iterations when a suspended context is modified multiple times.
     */
    public void markAsInactiveOnTruffleStack() {
        setBooleanDBit();
    }

    /**
     * Indicates that this Context has resumed execution. Resets the flag so that future external
     * modifications to this Context will trigger a proper stack check.
     */
    public void markAsPotentiallyActiveOnTruffleStack() {
        clearBooleanDBit();
    }

    /**
     * Sets the sender of a ContextObject.
     */
    public void setSender(final AbstractSqueakObject value) {
        if (!hasModifiedSender() && hasTruffleFrame() && FrameAccess.getSender(getTruffleFrame()) != value) {
            setModifiedSender();
        }
        setSenderUnsafe(value);
    }

    public void setSenderUnsafe(final AbstractSqueakObject value) {
        FrameAccess.setSender(getOrCreateTruffleFrame(), value);
    }

    public void removeSender() {
        if (hasModifiedSender()) {
            clearModifiedSender();
        }
        setSenderUnsafe(NilObject.SINGLETON);
    }

    public Object getInstructionPointer(final InlinedConditionProfile nilProfile, final Node node) {
        final int pc = FrameAccess.getInstructionPointer(getTruffleFrame());
        if (nilProfile.profile(node, pc < NIL_PC_THRESHOLD)) {
            return NilObject.SINGLETON;
        } else {
            return getCodeObject().getInitialPC() + (long) pc; // Must be a long.
        }
    }

    public int getInstructionPointerForBytecodeLoop() {
        return FrameAccess.getInstructionPointer(getTruffleFrame());
    }

    public void setInstructionPointer(final int value) {
        FrameAccess.setInstructionPointer(getTruffleFrame(), value);
    }

    public void removeInstructionPointer() {
        FrameAccess.setInstructionPointer(getTruffleFrame(), NIL_PC_STACK_NOT_NIL_VALUE);
    }

    public int getStackPointerOrZero() {
        return hasTruffleFrame() ? FrameAccess.getStackPointer(getTruffleFrame()) : 0;
    }

    public int getStackPointer() {
        return FrameAccess.getStackPointer(getTruffleFrame());
    }

    public void setStackPointer(final int value) {
        assert 0 <= value && value <= size() : value + " not between 0 and " + getCodeObject().getSqueakContextSize() + " in " + this;
        FrameAccess.setStackPointer(getOrCreateTruffleFrame(), value);
    }

    private boolean hasMethod() {
        return hasTruffleFrame() && getCodeObject() != null;
    }

    public CompiledCodeObject getCodeObject() {
        return FrameAccess.getCodeObject(getTruffleFrame());
    }

    public void overwriteCodeObject(final CompiledCodeObject value) {
        resetMarkedCodeFlags();
        setCodeObject(value);
    }

    public void setCodeObject(final CompiledCodeObject value) {
        senderOrFrameOrSize = createTruffleFrame(value);
        setMarkedCodeFlags();
    }

    @TruffleBoundary
    private MaterializedFrame createTruffleFrame(final CompiledCodeObject method) {
        final Object[] frameArguments;
        final int instructionPointer;
        final int stackPointer;
        if (hasTruffleFrame()) {
            final MaterializedFrame currentFrame = getTruffleFrame();
            FrameAccess.assertSenderNotNull(currentFrame);
            FrameAccess.assertReceiverNotNull(currentFrame);

            final Object[] dummyArguments = currentFrame.getArguments();
            final int expectedArgumentSize = FrameAccess.expectedArgumentSize(method.getNumArgs());
            if (dummyArguments.length != expectedArgumentSize) {
                // Adjust arguments.
                frameArguments = Arrays.copyOf(dummyArguments, expectedArgumentSize);
            } else {
                frameArguments = currentFrame.getArguments();
            }
            assert currentFrame.getFrameDescriptor().getNumberOfSlots() > 0;
            instructionPointer = FrameAccess.getInstructionPointer(currentFrame);
            stackPointer = FrameAccess.getStackPointer(currentFrame);
        } else {
            frameArguments = FrameAccess.newWith(method.getNumArgs());
            instructionPointer = 0;
            stackPointer = method.getNumTemps();
        }
        final MaterializedFrame truffleFrame = Truffle.getRuntime().createMaterializedFrame(frameArguments, method.getFrameDescriptor());
        FrameAccess.setContext(truffleFrame, this);
        FrameAccess.setInstructionPointer(truffleFrame, instructionPointer);
        FrameAccess.setStackPointer(truffleFrame, stackPointer);
        return truffleFrame;
    }

    public boolean isActuallyActiveOnTruffleStack() {
        if (isCapturedWithoutFrame()) {
            return true; // Captured frameless contexts are always active.
        }
        if (!hasTruffleFrame()) {
            return false; // No Truffle frame means the receiver is not yet executing.
        }
        final Object result = Truffle.getRuntime().iterateFrames(frameInstance -> {
            final Frame current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
            if (current != null && FrameAccess.isTruffleSqueakFrame(current) && this == FrameAccess.getContext(current)) {
                return this;
            }
            return null;
        });
        return result == this;
    }

    public BlockClosureObject getClosure() {
        if (isCapturedWithoutFrame()) {
            return (BlockClosureObject) getCapturedFrameArguments()[FrameAccess.getClosureIndex()];
        }
        return FrameAccess.getClosure(getTruffleFrame());
    }

    public boolean hasClosure() {
        if (isCapturedWithoutFrame()) {
            return getCapturedFrameArguments()[FrameAccess.getClosureIndex()] != null;
        }
        return FrameAccess.hasClosure(getTruffleFrame());
    }

    public void removeClosure() {
        if (hasClosure()) {
            throw SqueakException.create("Not yet implemented/support");
        }
    }

    @TruffleBoundary
    public void setClosure(final BlockClosureObject value) {
        final MaterializedFrame oldFrame = getOrCreateTruffleFrame();
        final int pc = FrameAccess.getInstructionPointer(oldFrame);
        final int sp = FrameAccess.getStackPointer(oldFrame);
        // Prepare arguments
        final int numArgs = value.getNumArgs();
        final int numCopied = value.getNumCopied();
        final int expectedFrameArgumentSize = FrameAccess.expectedArgumentSize(numArgs);
        final Object[] arguments = Arrays.copyOf(oldFrame.getArguments(), expectedFrameArgumentSize + numCopied);
        System.arraycopy(value.getCopiedValues(), 0, arguments, expectedFrameArgumentSize, numCopied);
        final FrameDescriptor frameDescriptor = value.getCompiledBlock().getFrameDescriptor();
        // Create and initialize new frame
        final MaterializedFrame frame = Truffle.getRuntime().createMaterializedFrame(arguments, frameDescriptor);
        senderOrFrameOrSize = frame;
        setMarkedCodeFlags();
        FrameAccess.assertSenderNotNull(frame);
        FrameAccess.assertReceiverNotNull(frame);
        FrameAccess.setContext(frame, this);
        FrameAccess.setInstructionPointer(frame, pc);
        FrameAccess.setStackPointer(frame, sp);
        FrameAccess.setClosure(frame, value);
        // Cannot use copyTo here as frame descriptors may be different
        // ToDo: This does not handle any stack slots held in auxiliarySlots.
        FrameAccess.iterateStackSlots(oldFrame, sp, slotIndex -> {
            final Object stackValue = oldFrame.getObjectStatic(slotIndex);
            if (stackValue != null) {
                frame.setObjectStatic(slotIndex, stackValue);
            }
        });
    }

    public Object getReceiver() {
        if (isCapturedWithoutFrame()) {
            return getCapturedFrameArguments()[FrameAccess.getReceiverStartIndex()];
        }
        return FrameAccess.getReceiver(getTruffleFrame());
    }

    public void setReceiver(final Object value) {
        FrameAccess.setReceiver(getOrCreateTruffleFrame(), value);
    }

    /**
     * Accesses a temporary variable or stack value at the given 0-based index.
     * <p>
     * If the index falls within the range of the initial arguments/copied values, it is retrieved
     * from the frame arguments. Otherwise, it is fetched from the actual stack slots.
     *
     * @param index the 0-based index of the temporary variable to retrieve.
     * @return the object at the specified index, or {@link NilObject#SINGLETON} if null.
     */
    @TruffleBoundary
    public Object atTemp(final int index) {
        final MaterializedFrame frame = getTruffleFrame();
        final Object[] args = frame.getArguments();
        if (FrameAccess.getArgumentStartIndex() + index < args.length) {
            return args[FrameAccess.getArgumentStartIndex() + index];
        } else if (index < FrameAccess.getStackPointer(frame)) {
            return NilObject.nullToNil(FrameAccess.getStackValue(frame, index));
        } else {
            /* Slots above the stack pointer are nil (compiled code may have cleared their frame slots). */
            return NilObject.SINGLETON;
        }
    }

    /**
     * Sets a temporary variable or stack value at the given 0-based index.
     * <p>
     * This method performs a dual-write if the index falls within the range of initial arguments or
     * copied values. It updates the value in the {@code frame.getArguments()} array and
     * consistently updates the corresponding indexed stack slot in the Truffle frame.
     *
     * @param index the 0-based index of the temporary variable or stack slot to update.
     * @param value the object to store at the specified index.
     */
    @TruffleBoundary
    public void atTempPut(final int index, final Object value) {
        final MaterializedFrame frame = getOrCreateTruffleFrame();
        final Object[] args = frame.getArguments();
        if (FrameAccess.getArgumentStartIndex() + index < args.length) {
            args[FrameAccess.getArgumentStartIndex() + index] = value;
        }
        FrameAccess.setStackValue(frame, index, value);
    }

    public void terminate() {
        removeInstructionPointer();
        removeSender();
    }

    /* Context>>#isDead */
    public boolean isDead() {
        if (isCapturedWithoutFrame()) {
            return false; // Captured frameless contexts are always active.
        }
        return FrameAccess.isDead(getTruffleFrame());
    }

    /**
     * Returns true if this Context is alive and its sender is a valid, live Context. Senders
     * without a Truffle frame are executing JVM frames and are guaranteed to be alive. Senders with
     * a Truffle frame must not be dead.
     */
    public boolean canReturnToSender() {
        if (isDead()) {
            return false;
        }
        final Object sender = getFrameSender();
        if (sender instanceof ContextObject senderContext) {
            return !senderContext.hasTruffleFrame() || !senderContext.isDead();
        }
        return false;
    }

    public void push(final Object value) {
        assert value != null : "Unexpected `null` value";
        final int currentStackPointer = getStackPointer();
        assert currentStackPointer <= getCodeObject().getMaxStackSize() : "curSP " + currentStackPointer + " > maxStackSize " + getCodeObject().getMaxStackSize();
        setStackPointer(currentStackPointer + 1);
        atTempPut(currentStackPointer, value);
    }

    public Object pop() {
        final int newStackPointer = getStackPointer() - 1;
        assert 0 <= newStackPointer;
        final Object value = atTemp(newStackPointer);
        assert value != null : "Unexpected `null` value";
        atTempPut(newStackPointer, NilObject.SINGLETON);
        setStackPointer(newStackPointer);
        return value;
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        if (hasMethod()) {
            if (hasClosure()) {
                return "CTX [] in " + getCodeObject() + " @" + Integer.toHexString(hashCode());
            } else {
                return "CTX " + getCodeObject() + " @" + Integer.toHexString(hashCode());
            }
        } else {
            return "CTX without method @" + Integer.toHexString(hashCode());
        }
    }

    @Override
    public int getNumSlots() {
        return CONTEXT.INST_SIZE + getCodeObject().getSqueakContextSize();
    }

    @Override
    public int instsize() {
        return CONTEXT.INST_SIZE;
    }

    @Override
    public int size() {
        if (senderOrFrameOrSize instanceof final Integer size) {
            return size;
        } else {
            return getCodeObject().getSqueakContextSize();
        }
    }

    public void become(final ContextObject other) {
        ensureFrameIfCaptured();
        other.ensureFrameIfCaptured();
        final Object otherSenderOrFrame = other.senderOrFrameOrSize;
        final int otherBooleans = other.getAllBooleanBits();
        other.setFields(senderOrFrameOrSize, getAllBooleanBits());
        setFields(otherSenderOrFrame, otherBooleans);
    }

    private void setFields(final Object otherSenderOrFrame, final int otherBooleanBits) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        senderOrFrameOrSize = otherSenderOrFrame;
        setAllBooleanBits(otherBooleanBits);
    }

    public Object[] getReceiverAndNArguments() {
        CompilerAsserts.neverPartOfCompilation("For debugging purposes only");
        final int numArgs = hasClosure() ? getClosure().getNumArgs() : getCodeObject().getNumArgs();
        return getReceiverAndNArguments(numArgs);
    }

    private Object[] getReceiverAndNArguments(final int numArgs) {
        final Object[] arguments = new Object[1 + numArgs];
        arguments[0] = getReceiver();
        for (int i = 0; i < numArgs; i++) {
            arguments[1 + i] = atTemp(i);
        }
        return arguments;
    }

    /**
     * Since {@link MaterializedFrame} is an interface, the Graal compiler needs help to find the
     * concrete class, and which concrete implementation is used depends on the GraalVM edition (CE
     * vs. EE). This in turn means that the concrete class can be cached statically and injected via
     * {@link CompilerDirectives#castExact(Object, Class)}.
     */
    public MaterializedFrame getTruffleFrame() {
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, isCapturedWithoutFrame())) {
            materializeFromFrames();
        }
        return (MaterializedFrame) CompilerDirectives.castExact(senderOrFrameOrSize, CONCRETE_MATERIALIZED_FRAME_CLASS);
    }

    public boolean hasTruffleFrame() {
        return senderOrFrameOrSize instanceof MaterializedFrame;
    }

    public void setTruffleFrame(final MaterializedFrame frame) {
        assert !hasTruffleFrame();
        senderOrFrameOrSize = frame;
    }

    @TruffleBoundary
    public boolean pointsTo(final Object thang) {
        // TODO: make sure this works correctly
        ensureFrameIfCaptured();
        if (hasTruffleFrame()) {
            final int stackPointer = getStackPointer();
            if (getSender() == thang || thang.equals(getInstructionPointer(InlinedConditionProfile.getUncached(), null)) || thang.equals(stackPointer) || getCodeObject() == thang ||
                            getClosure() == thang ||
                            getReceiver() == thang) {
                return true;
            }
            for (int i = 0; i < stackPointer; i++) {
                if (atTemp(i) == thang) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        if (hasTruffleFrame()) {
            final MaterializedFrame frame = getTruffleFrame();
            final CompiledCodeObject compiledCodeObject = FrameAccess.getCodeObject(frame);
            if (compiledCodeObject != null && fromToMap.get(compiledCodeObject) instanceof final CompiledCodeObject o) {
                overwriteCodeObject(o);
            }
            final Object sender = FrameAccess.getSender(frame);
            if (sender != null && fromToMap.get(sender) instanceof final ContextObject o) {
                setSender(o);
            }
            final Object closure = FrameAccess.getClosure(frame);
            if (closure != null && fromToMap.get(closure) instanceof final BlockClosureObject o) {
                setClosure(o);
            }
            final Object[] arguments = frame.getArguments();
            for (int i = FrameAccess.getReceiverStartIndex(); i < arguments.length; i++) {
                final Object argument = arguments[i];
                if (argument != null) {
                    final Object migratedValue = fromToMap.get(argument);
                    if (migratedValue != null) {
                        arguments[i] = migratedValue;
                    }
                }
            }
            FrameAccess.iterateStackObjectsWithReplacement(frame, true, stackValue -> {
                if (stackValue != null) {
                    return fromToMap.get(stackValue);
                } else {
                    return null;
                }
            });
        }
    }

    @Override
    public void tracePointers(final ObjectTracer tracer) {
        super.tracePointers(tracer);
        if (hasTruffleFrame()) {
            final MaterializedFrame frame = getTruffleFrame();
            tracer.addIfUnmarked(FrameAccess.getCodeObject(frame));
            tracer.addAllIfUnmarked(frame.getArguments());
            FrameAccess.iterateStackObjects(frame, tracer.frameHandling, tracer::addIfUnmarked);
        } else if (isCapturedWithoutFrame()) {
            tracer.addAllIfUnmarked(getCapturedFrameArguments());
        } else {
            tracer.addIfUnmarked(senderOrFrameOrSize);
        }
    }

    @Override
    public void trace(final SqueakImageWriter writer) {
        super.trace(writer);
        ensureFrameIfCaptured();
        if (hasTruffleFrame()) {
            final MaterializedFrame frame = getTruffleFrame();
            getSender(); /* May materialize sender. */
            writer.traceIfNecessary(FrameAccess.getCodeObject(frame));
            writer.traceAllIfNecessary(frame.getArguments());
            FrameAccess.iterateStackObjects(frame, FrameHandling.SCRUB, writer::traceIfNecessary);
        } else if (senderOrFrameOrSize instanceof AbstractSqueakObject o) {
            writer.traceIfNecessary(o);
        }
    }

    @Override
    public void write(final SqueakImageWriter writer) {
        if (!writeHeader(writer)) {
            throw SqueakException.create("ContextObject must have slots:", this);
        }
        writer.writeObject(getSender());
        writer.writeObject(getInstructionPointer(InlinedConditionProfile.getUncached(), null));
        writer.writeSmallInteger(getStackPointer());
        writer.writeObject(getCodeObject());
        writer.writeObject(NilObject.nullToNil(getClosure()));
        final MaterializedFrame frame = getTruffleFrame();
        final Object[] args = frame.getArguments();
        final int numArgs = FrameAccess.getNumArguments(frame);
        // Write receiver and arguments
        for (int i = 0; i < 1 + numArgs; i++) {
            writer.writeObject(args[FrameAccess.getReceiverStartIndex() + i]);
        }
        // Write stack values from frame slots (slots above the stack pointer as nil, see #atTemp)
        final int numSlots = FrameAccess.getNumStackSlots(frame);
        final int stackPointer = FrameAccess.getStackPointer(frame);
        for (int i = numArgs; i < numSlots; i++) {
            final Object stackValue = i < stackPointer ? FrameAccess.getStackValue(frame, i) : null;
            if (stackValue == null) {
                writer.writeNil();
            } else {
                writer.writeObject(stackValue);
            }
        }
        // Write nil values for remaining stack values
        final int contextSize = getCodeObject().getSqueakContextSize();
        for (int i = numSlots; i < contextSize; i++) {
            writer.writeNil();
        }
    }
}
