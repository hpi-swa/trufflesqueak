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

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.BLOCK_CLOSURE;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;

public final class BlockClosureObject extends AbstractSqueakObjectWithHash {
    @CompilationFinal private ContextObject outerContext;
    @CompilationFinal private CompiledCodeObject block;
    /**
     * The compiled block of a full closure whose number of arguments does not match the closure's.
     * Such a closure cannot be activated: block value primitives fail as if there was no block.
     */
    private CompiledCodeObject mismatchedBlock;
    @CompilationFinal private int numArgs = -1;
    @CompilationFinal private Object receiver;
    @CompilationFinal(dimensions = 0) private Object[] copiedValues;
    /**
     * The class of this closure if it is an instance of a subclass of BlockClosure or
     * FullBlockClosure (e.g., CleanBlockClosure in Pharo), null otherwise.
     */
    @CompilationFinal private ClassObject customClass;

    public BlockClosureObject(final SqueakImageChunk chunk) {
        super(chunk);
        assert chunk.getWordSize() >= BLOCK_CLOSURE.FIRST_COPIED_VALUE;
        final ClassObject chunkClass = chunk.getSqueakClass();
        final Object startPCOrMethod = chunk.getPointer(BLOCK_CLOSURE.START_PC_OR_METHOD);
        if (chunkClass.isBlockClosureClass()) {
            setIsABlockClosure();
        } else if (!chunk.getImage().isFullBlockClosureClass(chunkClass)) {
            setCustomClass(chunkClass);
            if (startPCOrMethod instanceof Long) {
                setIsABlockClosure();
            }
        }
        outerContext = chunk.getPointer(BLOCK_CLOSURE.OUTER_CONTEXT) instanceof final ContextObject c ? c : null;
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
        copiedValues = extraSize == 0 ? ArrayUtils.EMPTY_ARRAY : new Object[extraSize];
    }

    public BlockClosureObject(final ClassObject customClass, final boolean hasBlockClosureLayout, final int extraSize) {
        this(hasBlockClosureLayout, extraSize);
        setCustomClass(customClass);
        /* Clean blocks do not have a receiver and their receiver slot is not necessarily initialized. */
        receiver = NilObject.SINGLETON;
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
        mismatchedBlock = original.mismatchedBlock;
        outerContext = original.outerContext;
        copiedValues = ArrayUtils.clone(original.copiedValues);
        numArgs = original.numArgs;
        receiver = original.receiver;
        customClass = original.customClass;
    }

    @Override
    public void fillin(final SqueakImageChunk chunk) {
        assert chunk.getHash() == getSqueakHashInt();
        if (block == null && chunk.getPointer(BLOCK_CLOSURE.START_PC_OR_METHOD) instanceof final Long startPC) {
            block = outerContext.getMethodFromChunk().createShadowBlock(startPC.intValue());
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
        if (hasCustomClass()) {
            return customClass;
        }
        return isABlockClosure() ? image.blockClosureClass : image.getFullBlockClosureClass();
    }

    private void setCustomClass(final ClassObject classObject) {
        customClass = classObject;
        setBooleanBBit();
    }

    /** Answers true for instances of subclasses of the closure classes known to the VM. */
    public boolean hasCustomClass() {
        return isBooleanBSet();
    }

    public ClassObject getCustomClass() {
        assert hasCustomClass();
        return customClass;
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

    /** Closures without a block cannot be activated (e.g., while they are being materialized by a serializer). */
    public boolean hasCompiledBlock() {
        return block != null;
    }

    public Object getCompiledBlockOrNil() {
        return NilObject.nullToNil(getCompiledBlockOrMismatched());
    }

    private CompiledCodeObject getCompiledBlockOrMismatched() {
        return block != null ? block : mismatchedBlock;
    }

    public Object getNumArgsOrNil() {
        return numArgs == -1 ? NilObject.SINGLETON : (long) numArgs;
    }

    public long getStartPC() {
        return block.getOuterMethodStartPC();
    }

    public int getNumArgs() {
        assert numArgs != -1;
        return numArgs;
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
        if (block == null) {
            block = outerContext.getCodeObject().createShadowBlock(pc);
        } else {
            block.setOuterMethodStartPC(pc);
        }
    }

    public void setBlock(final CompiledCodeObject value) {
        updateBlockAndNumArgs(value, numArgs);
    }

    public void setNumArgs(final int numArgs) {
        updateBlockAndNumArgs(getCompiledBlockOrMismatched(), numArgs);
    }

    private void updateBlockAndNumArgs(final CompiledCodeObject newBlock, final int newNumArgs) {
        numArgs = newNumArgs;
        if (newBlock != null && newNumArgs != -1 && !newBlock.isShadowBlock() && newBlock.getNumArgs() != newNumArgs) {
            block = null;
            mismatchedBlock = newBlock;
        } else {
            block = newBlock;
            mismatchedBlock = null;
        }
    }

    public void setCopiedValue(final int index, final Object value) {
        copiedValues[index] = value;
    }

    public void setCopiedValues(final Object[] copied) {
        copiedValues = copied;
    }

    public void become(final BlockClosureObject other) {
        final ContextObject otherOuterContext = other.outerContext;
        final CompiledCodeObject otherBlock = other.getCompiledBlockOrMismatched();
        final int otherNumArgs = other.numArgs;
        final Object otherReceiver = other.receiver;
        final Object[] otherCopied = other.copiedValues;

        other.setOuterContext(outerContext);
        other.updateBlockAndNumArgs(getCompiledBlockOrMismatched(), numArgs);
        other.setReceiver(receiver);
        other.setCopiedValues(copiedValues);

        setOuterContext(otherOuterContext);
        updateBlockAndNumArgs(otherBlock, otherNumArgs);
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
        return "a " + getSqueakClass().getClassName() + " @" + Integer.toHexString(hashCode()) + " (with " + (numArgs == -1 && block == null ? "no block" : getNumArgs() + " args") + " and " +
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

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        if (receiver != null) {
            final Object toReceiver = fromToMap.get(receiver);
            if (toReceiver != null) {
                receiver = toReceiver;
            }
        }
        final CompiledCodeObject currentBlock = getCompiledBlockOrMismatched();
        if (currentBlock != null && fromToMap.get(currentBlock) instanceof final CompiledCodeObject b) {
            updateBlockAndNumArgs(b, numArgs);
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
        tracer.addIfUnmarked(getCompiledBlockOrMismatched());
        tracer.addIfUnmarked(outerContext);
        tracer.addAllIfUnmarked(copiedValues);
    }

    @Override
    public void trace(final SqueakImageWriter writer) {
        super.trace(writer);
        writer.traceIfNecessary(outerContext);
        if (isAFullBlockClosure()) {
            writer.traceIfNecessary(getCompiledBlockOrMismatched());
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
            assert getCompiledBlockOrMismatched() != null || receiver != null;
            writer.writeObject(getCompiledBlockOrMismatched());
            writer.writeSmallInteger(getNumArgs());
            writer.writeObject(receiver);
        } else {
            writer.writeSmallInteger(getStartPC());
            writer.writeSmallInteger(getNumArgs());
        }
        writer.writeObjects(getCopiedValues());
    }
}
