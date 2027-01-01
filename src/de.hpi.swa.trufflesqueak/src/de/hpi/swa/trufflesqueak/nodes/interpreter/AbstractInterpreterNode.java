/*
 * Copyright (c) 2025-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.interpreter;

import java.util.Arrays;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.EarlyInline;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.CompilerDirectives.ValueType;
import com.oracle.truffle.api.bytecode.BytecodeDSLAccess;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.InstrumentableNode;
import com.oracle.truffle.api.instrumentation.StandardTags;
import com.oracle.truffle.api.instrumentation.Tag;
import com.oracle.truffle.api.nodes.BytecodeOSRNode;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeVisitor;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;
import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.Returns.AbstractStandardSendReturn;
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
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.AbstractDispatchNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.AbstractSendNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.Dispatch1Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector2Node.Dispatch2Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector3Node.Dispatch3Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector4Node.Dispatch4Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector5Node.Dispatch5Node;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchNaryNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueNodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchValueWithArgNodeGen;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterNodeFactory.ReadLiteralVariableNodeGen;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public abstract class AbstractInterpreterNode extends AbstractInterpreterInstrumentableNode implements BytecodeOSRNode, InstrumentableNode {
    private static final String[] READONLY_CLASSES = {"ClassBinding", "ReadOnlyVariableBinding"};
    public static final BytecodeDSLAccess ACCESS = BytecodeDSLAccessProvider.getBytecodeDSLAccess(true);

    /*
     * Profile bits, one short per pc (see enter()). The low byte belongs to the bytecode at a pc.
     * The high byte belongs to the helpers that every send site uses (handleReturnException() and
     * followForwarded()), so that they do not share bits with the fast paths of special-selector
     * bytecodes, which fall back to a send at the same pc.
     */
    protected static final short BRANCH1 = 1 << 0;
    protected static final short BRANCH2 = 1 << 1;
    protected static final short BRANCH3 = 1 << 2;
    protected static final short BRANCH4 = 1 << 3;
    protected static final short BRANCH5 = 1 << 4;
    private static final short RETURN_CAUGHT = 1 << 8;
    private static final short RETURN_TARGET_IS_FRAME = 1 << 9;
    private static final short RETURN_TARGET_IS_NOT_FRAME = 1 << 10;
    private static final short RETURN_NON_LOCAL = 1 << 11;
    private static final short FOLLOW_OBJECT = 1 << 12;
    private static final short FOLLOW_OTHER = 1 << 13;

    /*
     * The longest code (in bytes) that can be trivial. Almost all code without sends and loops is
     * shorter, and the limit keeps the graphs of trivial code small.
     */
    private static final int MAX_TRIVIAL_BYTES = 16;
    protected static final int[] NO_PCS = new int[0];
    private static final byte RECEIVER_ACCESS_UNKNOWN = 0;
    private static final byte RECEIVER_ACCESS_READ_WRITE = 1;
    private static final byte RECEIVER_ACCESS_READ = 2;
    private static final byte RECEIVER_ACCESS_NONE = 3;

    protected final CompiledCodeObject code;
    protected final boolean isBlock;
    private final boolean modifiesContext;
    /* Only for findTrivialSendPCsOrNull(), which runs when this node is created. */
    private byte receiverVariableAccess;
    /* The pcs to check in isTrivial(), null if this code is not trivial. */
    private int[] trivialSendPCs;

    @CompilationFinal(dimensions = 1) private final Object[] data;
    @CompilationFinal(dimensions = 1) private final short[] profiles;
    @CompilationFinal private Object osrMetadata;

    @SuppressWarnings("this-escape")
    public AbstractInterpreterNode(final SqueakImageContext image, final CompiledCodeObject code) {
        this.code = code;
        isBlock = code.isCompiledBlock() || code.isShadowBlock();
        final int startPC = code.getStartPCZeroBased();
        final int endPC = code.getMaxPCZeroBased();
        data = new Object[endPC];
        profiles = new short[endPC];
        final boolean hasPotentialContextIVStore = processBytecode(image, startPC, endPC);
        modifiesContext = couldMutateContextVariables(hasPotentialContextIVStore);
        trivialSendPCs = findTrivialSendPCsOrNull(startPC, endPC);
    }

    @SuppressWarnings("this-escape")
    public AbstractInterpreterNode(final AbstractInterpreterNode original) {
        // reusable fields
        code = original.code;
        isBlock = original.isBlock;
        modifiesContext = original.modifiesContext;
        // fresh fields
        final int startPC = code.getStartPCZeroBased();
        final int endPC = code.getMaxPCZeroBased();
        data = new Object[endPC];
        profiles = new short[endPC];
        processBytecode(code.getSqueakClass().getImage(), startPC, endPC);
        trivialSendPCs = findTrivialSendPCsOrNull(startPC, endPC);
        osrMetadata = null;
    }

    protected abstract boolean processBytecode(SqueakImageContext image, int startPC, int endPC);

    @Override
    public abstract Object execute(VirtualFrame frame, int startPC, int startSP);

    /**
     * The following Smalltalk snippet evaluates to true, proving that all methods
     * possess a valid methodClass. This allows us to reliably use
     * getMethodClassOrNullSlow() for hierarchy checks, falling back to true only
     * for edge cases like interop or polyglot messages.
     * <p>
     *  | methods |
     *  methods := OrderedCollection new.
     *  Behavior allInstances do: [ :cls |
     *      cls methodsDo: [ :meth |
     *          meth methodClass == cls ifFalse: [
     *              methods add: meth]]].
     *  methods isEmpty
     */
    private boolean couldMutateContextVariables(final boolean hasPotentialContextIVStore) {
        if (hasPotentialContextIVStore) {
            final ClassObject methodClass = code.getMethod().getMethodClassOrNullSlow();
            if (methodClass == null) {
                // Cannot prove the receiver is not a Context method.
                return true;
            }

            // Fast-path rejection: must have between 1 and Context's number of instance variables
            final ClassObject contextClass = getContext().methodContextClass;
            final int methodClassInstSize = methodClass.getBasicInstanceSize();

            if (methodClassInstSize > 0 && methodClassInstSize <= contextClass.getBasicInstanceSize()) {
                // Walk the superclass chain until we hit a class with 0 instance variables (e.g., Object)
                ClassObject current = contextClass;
                do {
                    if (methodClass == current) {
                        return true;
                    }
                    current = current.getSuperclassOrNull();
                } while (current != null && current.getBasicInstanceSize() > 0);
            }
        }
        return false;
    }

    @GenerateInline(false)
    abstract static class ReadLiteralVariableNode extends AbstractNode {
        abstract Object execute(Object literal);

        @Specialization
        protected static Object doSpecialized(final Object literal,
                        @Bind final Node node,
                        @Cached(inline = true) final SqueakObjectAt0Node at0Node) {
            final Object value = at0Node.execute(node, literal, ASSOCIATION.VALUE);
            if (value instanceof final AbstractSqueakObjectWithClassAndHash obj && !obj.isNotForwarded()) {
                CompilerDirectives.transferToInterpreter();
                final Object resolved = obj.resolveForwardingPointer();
                AbstractPointersObjectWriteNode.executeUncached((AbstractPointersObject) literal, ASSOCIATION.VALUE, resolved);
                return resolved;
            }
            return value;
        }
    }

    protected static final CompiledCodeObject createBlock(final CompiledCodeObject code, final int pc, final int numArgs, final int numCopied, final int blockSize) {
        return code.getOrCreateShadowBlock(code.getInitialPC() + pc, numArgs, numCopied, blockSize);
    }

    protected static final BlockClosureObject createBlockClosure(final VirtualFrame frame, final CompiledCodeObject block, final Object[] copiedValues, final ContextObject outerContext) {
        return new BlockClosureObject(true, block, block.getShadowBlockNumArgs(), copiedValues, FrameAccess.getReceiver(frame), outerContext);
    }

    protected static final AbstractDispatchNode createDispatchNode(final int numArgs, final NativeObject selector) {
        return switch (numArgs) {
            case 0 -> Dispatch0Node.create(selector);
            case 1 -> Dispatch1Node.create(selector);
            case 2 -> Dispatch2Node.create(selector);
            case 3 -> Dispatch3Node.create(selector);
            case 4 -> Dispatch4Node.create(selector);
            case 5 -> Dispatch5Node.create(selector);
            default -> DispatchNaryNode.create(selector);
        };
    }

    protected final Object send(final VirtualFrame frame, final int currentPC, final Object receiver) {
        return followForwarded(currentPC, dispatchHandled(frame, currentPC, receiver));
    }

    private Object dispatchHandled(final VirtualFrame frame, final int currentPC, final Object receiver) {
        try {
            return dispatch(frame, currentPC, receiver);
        } catch (final AbstractStandardSendReturn r) {
            return handleReturnException(frame, currentPC, r);
        }
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch0Node.class).execute(frame, receiver);
    }

    protected final Object send(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg) {
        return followForwarded(currentPC, dispatchHandled(frame, currentPC, receiver, arg));
    }

    private Object dispatchHandled(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg) {
        try {
            return dispatch(frame, currentPC, receiver, arg);
        } catch (final AbstractStandardSendReturn r) {
            return handleReturnException(frame, currentPC, r);
        }
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch1Node.class).execute(frame, receiver, arg);
    }

    protected final Object send(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2) {
        return followForwarded(currentPC, dispatchHandled(frame, currentPC, receiver, arg1, arg2));
    }

    private Object dispatchHandled(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2) {
        try {
            return dispatch(frame, currentPC, receiver, arg1, arg2);
        } catch (final AbstractStandardSendReturn r) {
            return handleReturnException(frame, currentPC, r);
        }
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch2Node.class).execute(frame, receiver, arg1, arg2);
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2, final Object arg3) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch3Node.class).execute(frame, receiver, arg1, arg2, arg3);
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch4Node.class).execute(frame, receiver, arg1, arg2, arg3, arg4);
    }

    protected final Object dispatch(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg1, final Object arg2, final Object arg3, final Object arg4,
                    final Object arg5) {
        return ACCESS.uncheckedCast(getData(currentPC), Dispatch5Node.class).execute(frame, receiver, arg1, arg2, arg3, arg4, arg5);
    }

    protected final Object dispatchNary(final VirtualFrame frame, final int currentPC, final Object receiver, final Object[] arguments) {
        return ACCESS.uncheckedCast(getData(currentPC), DispatchNaryNode.class).execute(frame, receiver, arguments);
    }

    protected final Object sendValue(final VirtualFrame frame, final int currentPC, final Object receiver) {
        return followForwarded(currentPC, dispatchValue(frame, currentPC, receiver));
    }

    private Object dispatchValue(final VirtualFrame frame, final int currentPC, final Object receiver) {
        try {
            return ACCESS.uncheckedCast(getData(currentPC), DispatchValueNodeGen.class).execute(frame, receiver);
        } catch (final AbstractStandardSendReturn r) {
            return handleReturnException(frame, currentPC, r);
        }
    }

    protected final Object sendValueWithArg(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg) {
        return followForwarded(currentPC, dispatchValueWithArg(frame, currentPC, receiver, arg));
    }

    private Object dispatchValueWithArg(final VirtualFrame frame, final int currentPC, final Object receiver, final Object arg) {
        try {
            return ACCESS.uncheckedCast(getData(currentPC), DispatchValueWithArgNodeGen.class).execute(frame, receiver, arg);
        } catch (final AbstractStandardSendReturn r) {
            return handleReturnException(frame, currentPC, r);
        }
    }

    protected final Object handleReturnException(final VirtualFrame frame, final int currentPC, final AbstractStandardSendReturn returnException) {
        final short profile = getProfile(currentPC);
        enter(currentPC, profile, RETURN_CAUGHT);
        if (returnException.targetIsFrame(frame)) {
            enter(currentPC, profile, RETURN_TARGET_IS_FRAME);
            return returnException.getReturnValue();
        } else {
            enter(currentPC, profile, RETURN_TARGET_IS_NOT_FRAME);
            if (returnException instanceof NonLocalReturn) {
                enter(currentPC, profile, RETURN_NON_LOCAL);
                FrameAccess.terminateFrame(frame);
            }
            throw returnException;
        }
    }

    /*
     * Literals
     */

    protected final Object getLiteralVariableOrCreateLiteralNode(final Object literal) {
        if (literal instanceof final AbstractSqueakObjectWithClassAndHash l) {
            final String squeakClassName = l.getSqueakClassName();
            if (ArrayUtils.containsEqual(READONLY_CLASSES, squeakClassName)) {
                return SqueakObjectAt0NodeGen.executeUncached(literal, ASSOCIATION.VALUE);
            } else {
                return insert(ReadLiteralVariableNodeGen.create());
            }
        } else {
            throw SqueakException.create("Unexpected literal", literal);
        }
    }

    protected final Object readLiteralVariable(final int currentPC, final int index) {
        final Object literalVariableOrNode = getData(currentPC);
        if (literalVariableOrNode instanceof final ReadLiteralVariableNodeGen node) {
            return node.execute(code.getAndResolveLiteral(index));
        } else {
            if (literalVariableOrNode instanceof final AbstractSqueakObjectWithClassAndHash obj && !obj.isNotForwarded()) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
                final Object resolved = obj.resolveForwardingPointer();
                setData(currentPC, resolved);
                return resolved;
            }
            return literalVariableOrNode;
        }
    }

    /**
     * Profiled version of {@link CompiledCodeObject#getAndResolveLiteral(long)}.
     */
    public final Object getAndResolveLiteral(final int currentPC, final long longIndex) {
        final Object litVar = code.getLiteral(longIndex);
        if (litVar instanceof final AbstractSqueakObjectWithClassAndHash obj) {
            enter(currentPC, getProfile(currentPC), BRANCH1);
            if (!obj.isNotForwarded()) {
                /* Literals are compilation final: invalidate code that folded the forwarded one. */
                CompilerDirectives.transferToInterpreterAndInvalidate();
                final AbstractSqueakObjectWithClassAndHash forwarded = obj.getForwardingPointer();
                code.setLiteral(longIndex, forwarded);
                return forwarded;
            }
        }
        return litVar;
    }

    /*
     * Bytecode
     */

    @EarlyInline
    protected static final byte getByte(final byte[] bc, final int pc) {
        return UnsafeUtils.getByte(bc, pc);
    }

    @EarlyInline
    protected static final int getUnsignedInt(final byte[] bc, final int pc) {
        return getByte(bc, pc) & 0xFF;
    }

    /**
     * Always {@code true} for valid pcs. Return bytecodes use {@code if (isValidPC(pc)) return ...;
     * break;} instead of a plain {@code return}: javac cannot fold the condition, so the return
     * handling stays inside the merge-exploded loop body, where {@code pc} is a PE constant, and
     * partial evaluation folds the condition. A plain {@code return} would place the return handling
     * behind a loop exit. MERGE_EXPLODE does not duplicate loop exits, so all return sites of the
     * same kind would be merged and {@code pc} would become a phi (e.g., in
     * {@link #handleBlockReturn}, which then fails to partially evaluate {@link #getData}).
     */
    @EarlyInline
    protected static final boolean isValidPC(final int pc) {
        return pc >= 0;
    }

    @EarlyInline
    protected final Object handleReturn(final VirtualFrame frame, final int currentPC, final int pc, final int sp, final Object result, final int loopCounter) {
        if (loopCounter > 0) {
            LoopNode.reportLoopCount(this, loopCounter);
        }
        return handleReturn(frame, currentPC, pc, sp, result);
    }

    @EarlyInline
    protected final Object handleReturn(final VirtualFrame frame, final int currentPC, final int pc, final int sp, final Object result) {
        if (isBlock) {
            return handleBlockReturn(frame, currentPC, pc, sp, result);
        } else {
            return handleNormalReturn(frame, currentPC, pc, sp, result);
        }
    }

    @EarlyInline
    protected final Object handleReturnFromBlock(final VirtualFrame frame, final int currentPC, final int pc, final int sp, final Object result, final int loopCounter) {
        if (loopCounter > 0) {
            LoopNode.reportLoopCount(this, loopCounter);
        }
        return handleNormalReturn(frame, currentPC, pc, sp, result);
    }

    @EarlyInline
    protected final Object handleNormalReturn(final VirtualFrame frame, final int currentPC, final int pc, final int sp, final Object result) {
        final short profile = getProfile(currentPC);
        if (FrameAccess.hasModifiedSender(frame)) {
            enter(currentPC, profile, BRANCH1);
            final Object sender = FrameAccess.getSender(frame);
            if (sender instanceof final ContextObject ctx && !ctx.isDead()) {
                throw new NonVirtualReturn(result, ctx);
            } else {
                throw cannotReturn(frame, pc, sp, result);
            }
        } else {
            enter(currentPC, profile, BRANCH2);
            FrameAccess.terminateFrame(frame);
            return result;
        }
    }

    @EarlyInline
    private Object handleBlockReturn(final VirtualFrame frame, final int currentPC, final int pc, final int sp, final Object result) {
        // Target is sender of closure's home context.
        final ContextObject homeContext = FrameAccess.getClosure(frame).getHomeContext();
        if (homeContext.canReturnToSender()) {
            final ContextObject firstMarkedContext = firstUnwindMarkedOrThrowNLR(FrameAccess.getSender(frame), homeContext, result);
            if (firstMarkedContext != null) {
                FrameAccess.externalizePCAndSP(frame, pc, sp);
                if (getData(currentPC) == null) {
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    setData(currentPC, insert(Dispatch2Node.create(getContext().aboutToReturnSelector)));
                }
                ((Dispatch2Node) getData(currentPC)).execute(frame, FrameAccess.getOrCreateContextWithFrame(frame), result, firstMarkedContext);
            }
        }
        throw cannotReturn(frame, pc, sp, result);
    }

    /**
     * Walk the sender chain starting at the given frame sender and terminating at homeContext.
     *
     * @return null if homeContext is not on sender chain; return first marked Context if found;
     * raise NLR otherwise
     */
    private static ContextObject firstUnwindMarkedOrThrowNLR(final Object senderOrNil, final ContextObject homeContext, final Object returnValue) {
        Object currentLink = senderOrNil;
        ContextObject firstMarkedContext = null;

        while (currentLink instanceof final ContextObject context) {
            // Exit if we've found homeContext.
            if (context == homeContext) {
                if (firstMarkedContext == null) {
                    throw new NonLocalReturn(returnValue, homeContext);
                }
                return firstMarkedContext;
            }
            // Watch for unwind-marked ContextObjects.
            if (firstMarkedContext == null && context.isUnwindMarked()) {
                firstMarkedContext = context;
            }
            // Move to the next link.
            currentLink = context.getFrameSender();
        }

        // Reached the end of the chain without finding homeContext.
        return null;
    }

    private static CannotReturnToTarget cannotReturn(final VirtualFrame frame, final int pc, final int sp, final Object returnValue) {
        CompilerDirectives.transferToInterpreter();
        FrameAccess.externalizePCAndSP(frame, pc, sp);
        throw new CannotReturnToTarget(returnValue, FrameAccess.getOrCreateContextWithFrame(frame));
    }

    protected final void ensureContextReceiverIsNotActive(final VirtualFrame frame, final int pc, final int sp) {
        if (modifiesContext && FrameAccess.getReceiver(frame) instanceof final ContextObject context && context.isPotentiallyActiveOnTruffleStack()) {
            // Fast-path optimization: Preemptively mark the Context as inactive.
            context.markAsInactiveOnTruffleStack();
            if (context.isActuallyActiveOnTruffleStack()) {
                // The context was actually active. Throwing ProcessSwitch will unwind the
                // Truffle stack and force all contexts to the heap.
                FrameAccess.externalizePCAndSP(frame, pc, sp);
                throw suspendActiveProcess(getContext(), frame.materialize());
            }
        }
    }

    /*
     * This can happen repeatedly (e.g., when a Generator switches between contexts), so do not
     * deoptimize. The resulting ProcessSwitch unwinds the Truffle stack anyway.
     */
    @TruffleBoundary
    private static ProcessSwitch suspendActiveProcess(final SqueakImageContext image, final MaterializedFrame frame) {
        final ContextObject activeContext = FrameAccess.getOrCreateContextWithFrame(frame);
        AbstractPointersObjectWriteNode.executeUncached(image.getActiveProcessSlow(), PROCESS.SUSPENDED_CONTEXT, activeContext);
        return ProcessSwitch.SINGLETON;
    }

    /*
     * Handling of forwarding pointers
     */
    private Object followForwarded(final int currentPC, final Object value) {
        final short profile = getProfile(currentPC);
        if (value instanceof final AbstractSqueakObjectWithClassAndHash object) {
            enter(currentPC, profile, FOLLOW_OBJECT);
            return object.resolveForwardingPointer();
        } else {
            enter(currentPC, profile, FOLLOW_OTHER);
            return value;
        }
    }

    /*
     * Stack operations
     */

    protected final void pushFollowed(final VirtualFrame frame, final int currentPC, final int sp, final Object value) {
        push(frame, sp, followForwarded(currentPC, value));
    }

    protected static final void push(final VirtualFrame frame, final int sp, final Object value) {
        FrameAccess.setStackValue(frame, sp, value);
    }

    protected static final Object pop(final VirtualFrame frame, final int sp) {
        final Object value = FrameAccess.getStackValue(frame, sp);
        clearStackSlot(frame, sp);
        return value;
    }

    /**
     * Clears a popped stack slot in compiled code. Otherwise, the last value popped from a slot
     * stays alive in the frame, and boxed primitives (e.g., from arithmetic in loops) have to be
     * allocated at loop back-edges and merges, where they meet the slot's value from before (e.g.,
     * {@code null}). Slots above the stack pointer are dead and never read, so the interpreter can
     * leave them untouched and avoid an extra write.
     */
    protected static final void clearStackSlot(final VirtualFrame frame, final int sp) {
        if (CompilerDirectives.inCompiledCode()) {
            FrameAccess.clearStackValue(frame, sp);
        }
    }

    protected static final Object[] popN(final VirtualFrame frame, final int sp, final int numPop) {
        return numPop == 0 ? ArrayUtils.EMPTY_ARRAY : popNExploded(frame, sp, numPop);
    }

    @ExplodeLoop
    private static Object[] popNExploded(final VirtualFrame frame, final int sp, final int numPop) {
        final int firstSlotIndex = FrameAccess.getStackStart() + sp - numPop;
        final Object[] stackValues = new Object[numPop];
        for (int i = 0; i < numPop; i++) {
            stackValues[i] = frame.getObjectStatic(firstSlotIndex + i);
            if (CompilerDirectives.inCompiledCode()) {
                frame.clearObjectStatic(firstSlotIndex + i);
            }
        }
        return stackValues;
    }

    protected static final Object top(final VirtualFrame frame, final int sp) {
        return FrameAccess.getStackValue(frame, sp - 1);
    }

    protected final Object getErrorObject() {
        final SqueakImageContext image = getContext();
        final int primFailCode = image.getPrimFailCode();
        final ArrayObject errorTable = image.primitiveErrorTable;
        if (primFailCode < errorTable.getObjectLength()) {
            return errorTable.getObject(primFailCode);
        } else {
            return (long) primFailCode;
        }
    }

    protected final SqueakException sendMustBeBooleanInInterpreter(final VirtualFrame frame, final int pc, final int sp, final Object stackValue) {
        CompilerDirectives.transferToInterpreter();
        FrameAccess.externalizePCAndSP(frame, pc, sp);
        final SqueakImageContext image = getContext();
        image.mustBeBooleanSelector.executeAsSymbolSlow(image, frame, stackValue);
        throw SqueakException.create("Should not be reached");
    }

    protected static final RuntimeException unknownBytecode() {
        CompilerDirectives.transferToInterpreter();
        throw CompilerDirectives.shouldNotReachHere("Unknown bytecode");
    }

    protected static final RuntimeException unknownBytecode(final int pc, final int b) {
        CompilerDirectives.transferToInterpreter();
        throw CompilerDirectives.shouldNotReachHere("Unknown bytecode: " + b + " at pc = " + pc);
    }

    /**
     * Primitive failures are handled by the dispatch nodes that execute primitives. A failure that
     * reaches a bytecode loop was thrown while executing a bytecode, for example by a node that is
     * shared between primitives and bytecodes. Report it here instead of letting an unrelated
     * primitive further up the stack handle it.
     */
    protected final RuntimeException unexpectedPrimitiveFailure(final PrimitiveFailed e) {
        CompilerDirectives.transferToInterpreter();
        throw CompilerDirectives.shouldNotReachHere("Unexpected primitive failure (code " + e.getPrimFailCode() + ") while executing a bytecode of " + code);
    }

    public static final int calculateShortOffset(final int bytecode) {
        return (bytecode & 7) + 1;
    }

    protected abstract boolean isFastPathedMessageSend(int bytecode);

    protected final void maybeEnabledCheckForInterruptsInLoop(final SqueakImageContext image, final int currentPC, final int nextPC, final int jumpOffset) {
        if (jumpOffset >= 0 /* not a loop */ || image.interruptHandlerDisabled()) {
            return;
        }
        // No need to check for interrupts if there is a message dispatch within the loop.
        final byte[] bc = code.getBytes();
        for (int i = nextPC + jumpOffset; i < currentPC; i++) {
            if (data[i] instanceof AbstractDispatchNode) {
                final int bytecode = getUnsignedInt(bc, i);
                if (isFastPathedMessageSend(bytecode)) {
                    // The interpreter could handle this directly and might not check for interrupts.
                    continue;
                }
                return;
            }
        }
        setActive(currentPC, BRANCH1);
    }

    @EarlyInline
    protected final boolean needsCheckForInterruptsInLoop(final int currentPC) {
        return isActive(currentPC, BRANCH1);
    }

    /**
     * Smaller than int[1], does not kill int[] on write and doesn't need bounds checks.
     */
    @ValueType
    protected static final class LoopCounter {
        protected static final int CHECK_LOOP_STRIDE = 1 << 14;
        protected static final double CHECK_LOOP_PROBABILITY = 1.0D / CHECK_LOOP_STRIDE;
        protected int value;
    }

    @Override
    public final CompiledCodeObject getCodeObject() {
        return code;
    }

    protected final Object getData(final long pc) {
        return UnsafeUtils.getObject(ACCESS.uncheckedCast(data, Object[].class), pc);
    }

    protected final void setData(final long pc, final Object value) {
        UnsafeUtils.putObject(data, pc, value);
    }

    /**
     * Returns true if this code is cheaper to inline than to call (see RootNode#isTrivial()): it is
     * short and only pushes, stores, pops, returns to its caller, jumps forward, and uses special
     * selectors with fast paths. Truffle requires trivial code to be free of calls after partial
     * evaluation, so code with a special selector that has left its fast path is no longer trivial.
     * Once this returns false, it never returns true again. Called by compiler threads.
     */
    public final boolean isTrivial() {
        final int[] sendPCs = trivialSendPCs;
        if (sendPCs == null) {
            return false;
        }
        for (final int pc : sendPCs) {
            if (!(data[pc] instanceof final AbstractSendNode sendNode && sendNode.hasNoTargets())) {
                trivialSendPCs = null;
                return false;
            }
        }
        return true;
    }

    private int[] findTrivialSendPCsOrNull(final int startPC, final int endPC) {
        if (endPC - startPC > MAX_TRIVIAL_BYTES || !code.isShadowBlock() && code.hasPrimitive()) {
            return null;
        }
        return findTrivialSendPCsOrNull(code.getBytes(), startPC, endPC);
    }

    /**
     * Returns the pcs of the special selectors with fast paths if all bytecodes from startPC to
     * endPC are trivial (see {@link #isTrivial()}), null otherwise.
     */
    protected abstract int[] findTrivialSendPCsOrNull(byte[] bc, int startPC, int endPC);

    protected static final int[] appendPC(final int[] pcs, final int pc) {
        final int[] newPCs = Arrays.copyOf(pcs, pcs.length + 1);
        newPCs[pcs.length] = pc;
        return newPCs;
    }

    /**
     * Returns true if reading (or storing into) the instance variables of the receiver is trivial.
     * Accessing the instance variables of contexts and storing into those of classes is not (e.g.,
     * changing the format or the method dictionary of a class invalidates assumptions and flushes
     * caches).
     */
    protected final boolean isReceiverVariableAccessTrivial(final boolean store) {
        if (receiverVariableAccess == RECEIVER_ACCESS_UNKNOWN) {
            receiverVariableAccess = determineReceiverVariableAccess();
        }
        return store ? receiverVariableAccess == RECEIVER_ACCESS_READ_WRITE : receiverVariableAccess != RECEIVER_ACCESS_NONE;
    }

    private byte determineReceiverVariableAccess() {
        final ClassObject methodClass = code.getMethod().getMethodClassOrNullSlow();
        if (methodClass == null) {
            return RECEIVER_ACCESS_NONE;
        }
        final SqueakImageContext image = methodClass.getImage();
        if (sharesInstanceVariables(methodClass, image.methodContextClass)) {
            return RECEIVER_ACCESS_NONE;
        } else if (sharesInstanceVariables(methodClass, image.metaClass)) {
            return RECEIVER_ACCESS_READ;
        } else {
            return RECEIVER_ACCESS_READ_WRITE;
        }
    }

    /**
     * Returns true if the methods of methodClass can access instance variables of the instances of
     * specialClass or of one of its subclasses: both have a superclass with instance variables in
     * common (e.g., Class and Metaclass have ClassDescription).
     */
    private static boolean sharesInstanceVariables(final ClassObject methodClass, final ClassObject specialClass) {
        for (ClassObject current = methodClass; current != null && current.getBasicInstanceSize() > 0; current = current.getSuperclassOrNull()) {
            for (ClassObject special = specialClass; special != null && special.getBasicInstanceSize() > 0; special = special.getSuperclassOrNull()) {
                if (current == special) {
                    return true;
                }
            }
        }
        return false;
    }

    public final void visitDataNodes(final NodeVisitor nodeVisitor) {
        for (var entry : data) {
            if (entry instanceof final Node node) {
                node.accept(nodeVisitor);
            }
        }
    }

    /*
     * Profiling
     */

    @EarlyInline
    protected final short getProfile(final int pc) {
        return UnsafeUtils.getShort(ACCESS.uncheckedCast(profiles, short[].class), pc);
    }

    /**
     * Marks the branch {@code stateBit} at {@code pc} as executed, deoptimizing the first time.
     * {@code profile} is the profile of {@code pc} as read at the start of the bytecode. It is
     * not written back because it can be stale: an earlier call for the same bytecode (e.g., for
     * an enclosing branch) may have set another bit since.
     */
    @EarlyInline
    protected final void enter(final int pc, final short profile, final short stateBit) {
        if ((profile & stateBit) == 0) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            setActive(pc, stateBit);
        }
    }

    @EarlyInline
    protected final void setActive(final int pc, final short stateBit) {
        UnsafeUtils.putShort(profiles, pc, (short) (getProfile(pc) | stateBit));
    }

    @EarlyInline
    protected final boolean isActive(final int pc, final short stateBit) {
        return (getProfile(pc) & stateBit) != 0;
    }

    /*
     * Bytecode OSR support
     */

    /* The pc gets 24 bits (more than 16 for very large methods), the sp the remaining 8. */
    protected static final int encodeOSRTarget(final int pc, final int sp) {
        assert 0 <= pc && pc <= 0xFFFFFF && 0 <= sp && sp <= 0xFF : "OSR target out of range";
        return sp << 24 | pc;
    }

    /**
     * Compiled code expects every frame to have a context: {@code StartContextRootNode} allocates
     * one on entry, and {@link FrameAccess#getOrCreateContextWithoutFrame} only creates one lazily
     * in the interpreter. A frame that reaches OSR before any send has created its context (e.g., a
     * loop over a large, mostly empty array in {@code Set>>#do:}) would otherwise pass {@code null}
     * as the sender of all sends in the OSR code.
     */
    protected final Object tryOSR(final VirtualFrame frame, final int targetPC, final int targetSP) {
        CompilerAsserts.neverPartOfCompilation();
        FrameAccess.getOrCreateContextWithoutFrame(frame);
        return BytecodeOSRNode.tryOSR(this, encodeOSRTarget(targetPC, targetSP), null, null, frame);
    }

    @Override
    public final Object executeOSR(final VirtualFrame osrFrame, final int targetPCAndSP, final Object interpreterState) {
        return execute(osrFrame, targetPCAndSP & 0xFFFFFF, targetPCAndSP >>> 24);
    }

    @Override
    public final Object getOSRMetadata() {
        return osrMetadata;
    }

    @Override
    public final void setOSRMetadata(final Object osrMetadata) {
        this.osrMetadata = osrMetadata;
    }

    @Override
    public final Object[] storeParentFrameInArguments(final VirtualFrame parentFrame) {
        return FrameAccess.storeParentFrameInArguments(parentFrame);
    }

    @Override
    public final Frame restoreParentFrameFromArguments(final Object[] arguments) {
        return FrameAccess.restoreParentFrameFromArguments(arguments);
    }

    /*
     * Node metadata
     */

    @Override
    public final boolean isInstrumentable() {
        return true;
    }

    @Override
    public final boolean hasTag(final Class<? extends Tag> tag) {
        return StandardTags.RootTag.class == tag;
    }

    @Override
    public final String getDescription() {
        return code.toString();
    }

    @Override
    public final SourceSection getSourceSection() {
        final Source source = code.getSource();
        return source.createSection(1, 1, source.getLength());
    }

    @Override
    public final String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return code.toString();
    }
}
