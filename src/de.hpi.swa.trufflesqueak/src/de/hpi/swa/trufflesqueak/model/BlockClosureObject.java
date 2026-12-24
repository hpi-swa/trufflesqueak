/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.BLOCK_CLOSURE;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;

public final class BlockClosureObject extends AbstractSqueakObjectWithHash {
    @CompilationFinal private ContextObject outerContext;
    @CompilationFinal private CompiledCodeObject block;
    @CompilationFinal private int numArgs = -1;
    @CompilationFinal private Object receiver;
    @CompilationFinal(dimensions = 0) private Object[] copiedValues;

    public BlockClosureObject(final SqueakImageChunk chunk) {
        super(chunk);
        assert chunk.getWordSize() >= BLOCK_CLOSURE.FIRST_COPIED_VALUE;
        if (chunk.getSqueakClass().isBlockClosureClass()) {
            setIsABlockClosure();
        }
        outerContext = (ContextObject) chunk.getPointer(BLOCK_CLOSURE.OUTER_CONTEXT);
        final Object startPCOrMethod = chunk.getPointer(BLOCK_CLOSURE.START_PC_OR_METHOD);
        numArgs = (int) (long) chunk.getPointer(BLOCK_CLOSURE.ARGUMENT_COUNT);
        if (startPCOrMethod instanceof final CompiledCodeObject code) {
            block = code;
            receiver = chunk.getPointer(BLOCK_CLOSURE.FULL_RECEIVER);
            copiedValues = chunk.getPointers(BLOCK_CLOSURE.FULL_FIRST_COPIED_VALUE);
        } else {
            receiver = chunk.getChunk(BLOCK_CLOSURE.OUTER_CONTEXT).getPointer(CONTEXT.RECEIVER);
            copiedValues = chunk.getPointers(BLOCK_CLOSURE.FIRST_COPIED_VALUE);
        }
    }

    public BlockClosureObject(final boolean hasBlockClosureClass, final int extraSize) {
        super();
        if (hasBlockClosureClass) {
            setIsABlockClosure();
        }
        /* All slots of a new closure are nil: it has neither a block nor a number of arguments yet. */
        receiver = NilObject.SINGLETON;
        copiedValues = extraSize == 0 ? ArrayUtils.EMPTY_ARRAY : ArrayUtils.withAll(extraSize, NilObject.SINGLETON);
    }

    public BlockClosureObject(final boolean hasBlockClosureClass, final CompiledCodeObject block, final int numArgs, final Object[] copied, final Object receiver, final ContextObject outerContext) {
        super();
        if (hasBlockClosureClass) {
            setIsABlockClosure();
        }
        this.block = block;
        this.outerContext = outerContext;
        copiedValues = copied;
        this.numArgs = numArgs;
        this.receiver = receiver;
    }

    public BlockClosureObject(final BlockClosureObject original) {
        super(original);
        block = original.block;
        outerContext = original.outerContext;
        copiedValues = ArrayUtils.clone(original.copiedValues);
        numArgs = original.numArgs;
        receiver = original.receiver;
    }

    @Override
    public void fillin(final SqueakImageChunk chunk) {
        assert chunk.getHash() == getSqueakHashInt();
        if (block == null && chunk.getPointer(BLOCK_CLOSURE.START_PC_OR_METHOD) instanceof final Long startPC) {
            block = outerContext.getMethodFromChunk().getOrCreateShadowBlock(startPC.intValue());
        }
    }

    @Override
    protected AbstractSqueakObjectWithHash getForwardingPointer() {
        return this;
    }

    @Override
    public AbstractSqueakObjectWithHash resolveForwardingPointer() {
        return this;
    }

    @Override
    public ClassObject getSqueakClass() {
        return getSqueakClass(SqueakImageContext.getSlow());
    }

    @Override
    public ClassObject getSqueakClass(final SqueakImageContext image) {
        return isABlockClosure() ? image.blockClosureClass : image.getFullBlockClosureClass();
    }

    public AbstractSqueakObject getOuterContext() {
        return NilObject.nullToNil(outerContext);
    }

    public ContextObject getOuterContextOrNull() {
        return outerContext;
    }

    public CompiledCodeObject getCompiledBlock() {
        assert block != null;
        return block;
    }

    /** The block is {@code null} until the start pc or method of a new closure has been set. */
    public CompiledCodeObject getCompiledBlockOrNull() {
        return block;
    }

    public boolean hasCompiledBlock() {
        return block != null;
    }

    public long getStartPC() {
        return block.getOuterMethodStartPC();
    }

    /** Answers -1 until the number of arguments of a new closure has been set. */
    public int getNumArgs() {
        return numArgs;
    }

    public boolean hasNumArgs() {
        return numArgs != -1;
    }

    /** A closure cannot be activated before its code and its number of arguments have been set. */
    public boolean isInitialized() {
        return hasCompiledBlock() && hasNumArgs();
    }

    public Object getCopiedValue(final int index) {
        return copiedValues[index];
    }

    public Object[] getCopiedValues() {
        return copiedValues;
    }

    public int getNumCopied() {
        return copiedValues.length;
    }

    public Object getReceiver() {
        assert receiver != null;
        return receiver;
    }

    public void setReceiver(final Object value) {
        receiver = value;
    }

    public void setOuterContext(final ContextObject outerContext) {
        this.outerContext = outerContext;
    }

    public void removeOuterContext() {
        outerContext = null;
    }

    public void setStartPC(final int pc) {
        /* Shadow blocks are shared, so switch to the one for the new start pc instead of changing it. */
        block = (block == null ? outerContext.getCodeObject() : block).getOrCreateShadowBlock(pc);
    }

    public void setBlock(final CompiledCodeObject value) {
        block = value;
    }

    public void setNumArgs(final int numArgs) {
        this.numArgs = numArgs;
    }

    public void setCopiedValue(final int index, final Object value) {
        copiedValues[index] = value;
    }

    public void setCopiedValues(final Object[] copied) {
        copiedValues = copied;
    }

    public void become(final BlockClosureObject other) {
        final ContextObject otherOuterContext = other.outerContext;
        final CompiledCodeObject otherBlock = other.block;
        final int otherNumArgs = other.numArgs;
        final Object otherReceiver = other.receiver;
        final Object[] otherCopied = other.copiedValues;

        other.setOuterContext(outerContext);
        other.setBlock(block);
        other.setNumArgs(numArgs);
        other.setReceiver(receiver);
        other.setCopiedValues(copiedValues);

        setOuterContext(otherOuterContext);
        setBlock(otherBlock);
        setNumArgs(otherNumArgs);
        setReceiver(otherReceiver);
        setCopiedValues(otherCopied);
    }

    @Override
    public int instsize() {
        return isAFullBlockClosure() ? BLOCK_CLOSURE.FULL_FIRST_COPIED_VALUE : BLOCK_CLOSURE.FIRST_COPIED_VALUE;
    }

    @Override
    public int size() {
        return instsize() + copiedValues.length;
    }

    private void setIsABlockClosure() {
        setBooleanABit();
    }

    public boolean isABlockClosure() {
        return isBooleanASet();
    }

    public boolean isAFullBlockClosure() {
        return !isABlockClosure();
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return "a " + getSqueakClass().getClassName() + " @" + Integer.toHexString(hashCode()) + " (with " + (numArgs == -1 ? "unknown" : numArgs) + " args and " +
                        copiedValues.length + " copied values in " + outerContext + ")";
    }

    public ContextObject getHomeContext() {
        ContextObject currentContext = outerContext;
        /* A non-executable outer context is the end of the chain; it cannot be returned from. */
        while (currentContext.canBeExecuted() && currentContext.hasClosure()) {
            currentContext = currentContext.getClosure().getOuterContextOrNull();
        }
        return currentContext;
    }

    public int getInitialSP() {
        // See Context>>#privRefresh:
        if (block.isCompiledMethod()) {
            // see BlockClosure>>#simulateValueWithArguments:caller:
            // Temporaries are nilled by push bytecodes at start of block.
            return getNumCopied() + getNumArgs();
        } else {
            // see FullBlockClosure>>#simulateValueWithArguments:caller:
            // Temporaries are nilled during Context creation.
            return block.getNumTemps();
        }
    }

    /** Whether {@link #pointersBecomeOneWay} would change this closure. */
    public boolean referencesAnyOf(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        if (receiver != null && fromToMap.containsKey(receiver) || block != null && fromToMap.containsKey(block) || outerContext != null && fromToMap.containsKey(outerContext)) {
            return true;
        }
        for (final Object value : copiedValues) {
            if (value != null && fromToMap.containsKey(value)) {
                return true;
            }
        }
        return false;
    }

    @TruffleBoundary
    public boolean pointsTo(final Object thang) {
        final int size = size();
        for (int i = 0; i < size; i++) {
            if (SqueakObjectIdentityNode.isIdentical(SqueakObjectAt0Node.executeUncached(this, i), thang)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        if (receiver != null) {
            final Object toReceiver = fromToMap.get(receiver);
            if (toReceiver != null) {
                receiver = toReceiver;
            }
        }
        if (block != null && fromToMap.get(block) instanceof final CompiledCodeObject b) {
            block = b;
        }
        if (outerContext != null && fromToMap.get(outerContext) instanceof final ContextObject c && c != outerContext) {
            setOuterContext(c);
        }
        ArrayUtils.replaceAll(copiedValues, fromToMap);
    }

    @Override
    public void tracePointers(final ObjectTracer tracer) {
        super.tracePointers(tracer);
        tracer.addIfUnmarked(receiver);
        tracer.addIfUnmarked(block);
        tracer.addIfUnmarked(outerContext);
        tracer.addAllIfUnmarked(copiedValues);
    }

    @Override
    public void trace(final SqueakImageWriter writer) {
        super.trace(writer);
        writer.traceIfNecessary(outerContext);
        if (isAFullBlockClosure()) {
            writer.traceIfNecessary(block);
            writer.traceIfNecessary(receiver);
        }
        writer.traceAllIfNecessary(copiedValues);
    }

    @Override
    public void write(final SqueakImageWriter writer) {
        if (!writeHeader(writer)) {
            throw SqueakException.create("BlockClosureObject must have slots:", this);
        }
        writer.writeObject(getOuterContext());
        if (isAFullBlockClosure()) {
            assert block != null || receiver != null;
            writer.writeObject(block);
            writer.writeSmallInteger(getNumArgs());
            writer.writeObject(receiver);
        } else {
            writer.writeSmallInteger(getStartPC());
            writer.writeSmallInteger(getNumArgs());
        }
        writer.writeObjects(getCopiedValues());
    }
}
