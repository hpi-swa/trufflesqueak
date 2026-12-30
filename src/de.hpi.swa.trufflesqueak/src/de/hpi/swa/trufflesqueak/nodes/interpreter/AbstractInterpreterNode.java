/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.interpreter;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.EarlyInline;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.CompilerDirectives.ValueType;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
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
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0NodeGen;
import de.hpi.swa.trufflesqueak.nodes.dispatch.AbstractDispatchNode;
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
     * Profile bits, one short per pc (see enter()). The low byte and the two most significant bits
     * belong to the bytecode at a pc. The other bits of the high byte belong to the helpers that
     * every send site uses (handleReturnException() and followForwarded()), so that they do not
     * share bits with the fast paths of special-selector bytecodes, which fall back to a send at the
     * same pc.
     */
    protected static final short BRANCH1 = 1 << 0;
    protected static final short BRANCH2 = 1 << 1;
    protected static final short BRANCH3 = 1 << 2;
    protected static final short BRANCH4 = 1 << 3;
    protected static final short BRANCH5 = 1 << 4;
    protected static final short BRANCH6 = 1 << 5;
    protected static final short BRANCH7 = 1 << 6;
    protected static final short BRANCH8 = 1 << 7;
    protected static final short BRANCH9 = 1 << 14;
    protected static final short BRANCH10 = (short) (1 << 15);
    /* For the slow paths that mark a branch as seen and then execute it. */
    private static final short ALL_BRANCHES = -1;
    private static final short RETURN_CAUGHT = 1 << 8;
    private static final short RETURN_TARGET_IS_FRAME = 1 << 9;
    private static final short RETURN_TARGET_IS_NOT_FRAME = 1 << 10;
    private static final short RETURN_NON_LOCAL = 1 << 11;
    private static final short FOLLOW_OBJECT = 1 << 12;
    private static final short FOLLOW_OTHER = 1 << 13;

    protected final CompiledCodeObject code;
    protected final boolean isBlock;
    private final boolean modifiesContext;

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
    protected final Object followForwarded(final int currentPC, final Object value) {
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

    /*
     * Element access without a send for the special selectors #at: and #at:put:
     */

    /**
     * Pushes the element that {@code #at:} answers if the receiver is an Array, ByteString,
     * ByteArray, or Bitmap, and {@code #at:} is the primitive expected for its class.
     *
     * @return {@code false} if nothing was pushed and {@code #at:} must be sent
     */
    @EarlyInline
    protected final boolean pushElement(final VirtualFrame frame, final int sp, final int pc, final short profile, final Object receiver, final long index) {
        if (receiver instanceof final ArrayObject array) {
            final SqueakImageContext image = getContext();
            return image.isArray(array) && image.arrayAt.findsPrimitive() && pushArrayElement(frame, sp, pc, profile, array, index);
        } else if (receiver instanceof final NativeObject object) {
            return pushNativeElement(frame, sp, pc, profile, object, index);
        } else {
            return false;
        }
    }

    /**
     * Stores the element like {@code #at:put:} does if the receiver is an Array, ByteString,
     * ByteArray, or Bitmap, and {@code #at:put:} is the primitive expected for its class.
     *
     * @return {@code false} if nothing was stored and {@code #at:put:} must be sent
     */
    @EarlyInline
    protected final boolean atPut(final int pc, final short profile, final Object receiver, final long index, final Object value) {
        if (receiver instanceof final ArrayObject array) {
            final SqueakImageContext image = getContext();
            return image.isArray(array) && image.arrayAtPut.findsPrimitive() && arrayAtPut(pc, profile, array, index, value);
        } else if (receiver instanceof final NativeObject object) {
            return nativeAtPut(pc, profile, object, index, value);
        } else {
            return false;
        }
    }

    /*
     * Array access (primitives 60 and 61). Every storage strategy has a profile bit, and only the
     * strategies that were seen at a pc are checked there. Compiled code therefore tests the storage
     * for the strategies in use, not for all of them in turn. A strategy that is new at a pc is
     * marked as seen on a slow path, which then accesses the element itself: sending instead would
     * make the send part of the compiled code of every pc.
     *
     * These methods mirror ArrayObjectReadNode and ArrayObjectWriteNode, which define how each
     * storage strategy is read and written, and must be kept in sync with them. A strategy that is
     * not handled here is not accessed (see arrayStorageBranch()): the interpreter sends instead.
     */

    /**
     * Pushes an element of an Array like primitive 60 does.
     *
     * @return {@code false} if nothing was pushed and {@code #at:} must be sent
     */
    @EarlyInline
    private boolean pushArrayElement(final VirtualFrame frame, final int sp, final int pc, final short profile, final ArrayObject array, final long index) {
        if ((profile & BRANCH2) != 0 && array.isObjectType()) {
            if (SqueakGuards.inBounds1(index, array.getObjectLength())) {
                pushFollowed(frame, pc, sp, array.getObject(index - 1));
                return true;
            }
        } else if ((profile & BRANCH3) != 0 && array.isLongType()) {
            if (SqueakGuards.inBounds1(index, array.getLongLength())) {
                final long value = array.getLong(index - 1);
                if (ArrayObject.isLongNilTag(value)) {
                    enter(pc, profile, BRANCH8);
                    push(frame, sp, NilObject.SINGLETON);
                } else {
                    push(frame, sp, value);
                }
                return true;
            }
        } else if ((profile & BRANCH4) != 0 && array.isDoubleType()) {
            if (SqueakGuards.inBounds1(index, array.getDoubleLength())) {
                final double value = array.getDouble(index - 1);
                if (ArrayObject.isDoubleNilTag(value)) {
                    enter(pc, profile, BRANCH8);
                    push(frame, sp, NilObject.SINGLETON);
                } else {
                    push(frame, sp, value);
                }
                return true;
            }
        } else if ((profile & BRANCH5) != 0 && array.isBooleanType()) {
            if (SqueakGuards.inBounds1(index, array.getBooleanLength())) {
                final byte value = array.getByte(index - 1);
                if (value == ArrayObject.BOOLEAN_NIL_TAG) {
                    enter(pc, profile, BRANCH8);
                    push(frame, sp, NilObject.SINGLETON);
                } else {
                    push(frame, sp, BooleanObject.wrap(value == ArrayObject.BOOLEAN_TRUE_TAG));
                }
                return true;
            }
        } else if ((profile & BRANCH6) != 0 && array.isCharType()) {
            if (SqueakGuards.inBounds1(index, array.getCharLength())) {
                final char value = array.getChar(index - 1);
                if (ArrayObject.isCharNilTag(value)) {
                    enter(pc, profile, BRANCH8);
                    push(frame, sp, NilObject.SINGLETON);
                } else {
                    push(frame, sp, value);
                }
                return true;
            }
        } else if ((profile & BRANCH7) != 0 && array.isEmptyType()) {
            if (SqueakGuards.inBounds1(index, array.getEmptyLength())) {
                push(frame, sp, NilObject.SINGLETON);
                return true;
            }
        } else {
            return pushArrayElementOfNewStorage(frame, sp, pc, array, index);
        }
        return false;
    }

    @InliningCutoff
    private boolean pushArrayElementOfNewStorage(final VirtualFrame frame, final int sp, final int pc, final ArrayObject array, final long index) {
        final short branch = arrayStorageBranch(array);
        if (branch == 0) {
            return false;
        }
        CompilerDirectives.transferToInterpreterAndInvalidate();
        setActive(pc, branch);
        return pushArrayElement(frame, sp, pc, ALL_BRANCHES, array, index);
    }

    /**
     * Stores into an Array like primitive 61 does, unless the store needs another storage strategy.
     *
     * @return {@code false} if nothing was stored and {@code #at:put:} must be sent
     */
    @EarlyInline
    private boolean arrayAtPut(final int pc, final short profile, final ArrayObject array, final long index, final Object value) {
        if ((profile & BRANCH2) != 0 && array.isObjectType()) {
            if (SqueakGuards.inBounds1(index, array.getObjectLength())) {
                array.setObject(index - 1, value);
                return true;
            }
        } else if ((profile & BRANCH3) != 0 && array.isLongType()) {
            if (value instanceof final Long longValue && !ArrayObject.isLongNilTag(longValue) && SqueakGuards.inBounds1(index, array.getLongLength())) {
                array.setLong(index - 1, longValue);
                return true;
            }
        } else if ((profile & BRANCH4) != 0 && array.isDoubleType()) {
            if (value instanceof final Double doubleValue && !ArrayObject.isDoubleNilTag(doubleValue) && SqueakGuards.inBounds1(index, array.getDoubleLength())) {
                array.setDouble(index - 1, doubleValue);
                return true;
            }
        } else if ((profile & BRANCH5) != 0 && array.isBooleanType()) {
            if (value instanceof final Boolean booleanValue && SqueakGuards.inBounds1(index, array.getBooleanLength())) {
                array.setByte(index - 1, booleanValue ? ArrayObject.BOOLEAN_TRUE_TAG : ArrayObject.BOOLEAN_FALSE_TAG);
                return true;
            }
        } else if ((profile & BRANCH6) != 0 && array.isCharType()) {
            if (value instanceof final Character charValue && !ArrayObject.isCharNilTag(charValue) && SqueakGuards.inBounds1(index, array.getCharLength())) {
                array.setChar(index - 1, charValue);
                return true;
            }
        } else if ((profile & BRANCH7) != 0 && array.isEmptyType()) {
            if (SqueakGuards.inBounds1(index, array.getEmptyLength())) {
                /* The first store selects the storage strategy (see ArrayObjectWriteNode). */
                if (value instanceof final Long longValue && !ArrayObject.isLongNilTag(longValue)) {
                    array.transitionFromEmptyToLongs();
                    array.setLong(index - 1, longValue);
                } else if (value instanceof final Double doubleValue && !ArrayObject.isDoubleNilTag(doubleValue)) {
                    array.transitionFromEmptyToDoubles();
                    array.setDouble(index - 1, doubleValue);
                } else if (value instanceof final Boolean booleanValue) {
                    array.transitionFromEmptyToBooleans();
                    array.setByte(index - 1, booleanValue ? ArrayObject.BOOLEAN_TRUE_TAG : ArrayObject.BOOLEAN_FALSE_TAG);
                } else if (value instanceof final Character charValue && !ArrayObject.isCharNilTag(charValue)) {
                    array.transitionFromEmptyToChars();
                    array.setChar(index - 1, charValue);
                } else if (value != NilObject.SINGLETON) {
                    array.transitionFromEmptyToObjects();
                    array.setObject(index - 1, value);
                }
                return true;
            }
        } else {
            return arrayAtPutForNewStorage(pc, array, index, value);
        }
        return false;
    }

    @InliningCutoff
    private boolean arrayAtPutForNewStorage(final int pc, final ArrayObject array, final long index, final Object value) {
        final short branch = arrayStorageBranch(array);
        if (branch == 0) {
            return false;
        }
        CompilerDirectives.transferToInterpreterAndInvalidate();
        setActive(pc, branch);
        return arrayAtPut(pc, ALL_BRANCHES, array, index, value);
    }

    /**
     * Returns the profile bit of the array's storage strategy, or 0 for a strategy whose elements
     * are not accessed here.
     */
    private static short arrayStorageBranch(final ArrayObject array) {
        if (array.isObjectType()) {
            return BRANCH2;
        } else if (array.isLongType()) {
            return BRANCH3;
        } else if (array.isDoubleType()) {
            return BRANCH4;
        } else if (array.isBooleanType()) {
            return BRANCH5;
        } else if (array.isCharType()) {
            return BRANCH6;
        } else if (array.isEmptyType()) {
            return BRANCH7;
        } else {
            return 0;
        }
    }

    /*
     * Access to ByteStrings (primitives 63 and 64) and to ByteArrays and Bitmaps (primitives 60 and
     * 61). As for Arrays, only the classes that were seen at a pc are checked there. The interpreter
     * calls these methods instead of inlining them into the bytecode handlers, which keeps the
     * handlers small for Arrays.
     */

    /**
     * Pushes an element of a ByteString, ByteArray, or Bitmap like the primitive of {@code #at:}
     * does.
     *
     * @return {@code false} if nothing was pushed and {@code #at:} must be sent
     */
    @InliningCutoff
    private boolean pushNativeElement(final VirtualFrame frame, final int sp, final int pc, final short profile, final NativeObject object, final long index) {
        final SqueakImageContext image = getContext();
        if ((profile & BRANCH9) != 0 && object.hasSqueakClass(image.byteStringClass)) {
            if (image.byteStringAt.findsPrimitive() && object.isByteType() && SqueakGuards.inBounds1(index, object.getByteLength())) {
                push(frame, sp, (char) object.getByteUnsigned(index - 1));
                return true;
            }
        } else if ((profile & BRANCH10) != 0 && object.hasSqueakClass(image.byteArrayClass)) {
            if (image.byteArrayAt.findsPrimitive() && object.isByteType() && SqueakGuards.inBounds1(index, object.getByteLength())) {
                push(frame, sp, (long) object.getByteUnsigned(index - 1));
                return true;
            }
        } else if ((profile & BRANCH10) != 0 && object.hasSqueakClass(image.bitmapClass)) {
            if (image.bitmapAt.findsPrimitive() && object.isIntType() && SqueakGuards.inBounds1(index, object.getIntLength())) {
                push(frame, sp, Integer.toUnsignedLong(object.getInt(index - 1)));
                return true;
            }
        } else if (nativeClassBranch(image, object) != 0) {
            return pushNativeElementOfNewClass(frame, sp, pc, image, object, index);
        }
        return false;
    }

    private boolean pushNativeElementOfNewClass(final VirtualFrame frame, final int sp, final int pc, final SqueakImageContext image, final NativeObject object, final long index) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        setActive(pc, nativeClassBranch(image, object));
        return pushNativeElement(frame, sp, pc, ALL_BRANCHES, object, index);
    }

    /**
     * Stores into a ByteString, ByteArray, or Bitmap like the primitive of {@code #at:put:} does.
     *
     * @return {@code false} if nothing was stored and {@code #at:put:} must be sent
     */
    @InliningCutoff
    private boolean nativeAtPut(final int pc, final short profile, final NativeObject object, final long index, final Object value) {
        final SqueakImageContext image = getContext();
        if ((profile & BRANCH9) != 0 && object.hasSqueakClass(image.byteStringClass)) {
            if (value instanceof final Character charValue && charValue <= NativeObject.BYTE_MAX && image.byteStringAtPut.findsPrimitive() && object.isByteType() &&
                            SqueakGuards.inBounds1(index, object.getByteLength())) {
                object.setByte(index - 1, (byte) (char) charValue);
                return true;
            }
        } else if ((profile & BRANCH10) != 0 && object.hasSqueakClass(image.byteArrayClass)) {
            if (value instanceof final Long longValue && 0 <= longValue && longValue <= NativeObject.BYTE_MAX && image.byteArrayAtPut.findsPrimitive() && object.isByteType() &&
                            SqueakGuards.inBounds1(index, object.getByteLength())) {
                object.setByte(index - 1, (byte) (long) longValue);
                return true;
            }
        } else if ((profile & BRANCH10) != 0 && object.hasSqueakClass(image.bitmapClass)) {
            if (value instanceof final Long longValue && 0 <= longValue && longValue <= NativeObject.INTEGER_MAX && image.bitmapAtPut.findsPrimitive() && object.isIntType() &&
                            SqueakGuards.inBounds1(index, object.getIntLength())) {
                object.setInt(index - 1, (int) (long) longValue);
                return true;
            }
        } else if (nativeClassBranch(image, object) != 0) {
            return nativeAtPutForNewClass(pc, image, object, index, value);
        }
        return false;
    }

    private boolean nativeAtPutForNewClass(final int pc, final SqueakImageContext image, final NativeObject object, final long index, final Object value) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        setActive(pc, nativeClassBranch(image, object));
        return nativeAtPut(pc, ALL_BRANCHES, object, index, value);
    }

    /** Returns the profile bit of the object's class, or 0 if its elements are not accessed here. */
    private static short nativeClassBranch(final SqueakImageContext image, final NativeObject object) {
        if (object.hasSqueakClass(image.byteStringClass)) {
            return BRANCH9;
        } else if (object.hasSqueakClass(image.byteArrayClass) || object.hasSqueakClass(image.bitmapClass)) {
            return BRANCH10;
        } else {
            return 0;
        }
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
