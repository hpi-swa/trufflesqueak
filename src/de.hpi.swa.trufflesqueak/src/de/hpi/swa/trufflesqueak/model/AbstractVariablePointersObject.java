/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public abstract class AbstractVariablePointersObject extends AbstractPointersObject {
    @CompilationFinal(dimensions = 0) protected Object[] variablePart;

    public AbstractVariablePointersObject(final SqueakImageChunk chunk) {
        super(chunk);
    }

    public AbstractVariablePointersObject(final ClassObject classObject, final ObjectLayout layout, final int variableSize) {
        super(classObject, layout);
        variablePart = variableSize == 0 ? ArrayUtils.EMPTY_ARRAY : ArrayUtils.withAll(variableSize, NilObject.SINGLETON);
    }

    protected AbstractVariablePointersObject(final AbstractVariablePointersObject original) {
        super(original);
        variablePart = original.variablePart.clone();
    }

    @Override
    protected void fillInVariablePart(final SqueakImageChunk chunk, final int instSize) {
        variablePart = chunk.getPointers(instSize);
    }

    public final void become(final AbstractVariablePointersObject other) {
        becomeLayout(other);
        final Object[] otherVariablePart = other.variablePart;
        other.variablePart = variablePart;
        variablePart = otherVariablePart;
    }

    @Override
    public final int size() {
        return instsize() + variablePart.length;
    }

    public boolean pointsTo(final SqueakObjectIdentityNode identityNode, final Node inlineTarget, final Object thang) {
        return layoutValuesPointTo(identityNode, inlineTarget, thang) || SqueakObjectIdentityNode.containsIdentical(variablePart, thang);
    }

    public final Object[] getVariablePart() {
        return variablePart;
    }

    public final int getVariablePartSize() {
        return variablePart.length;
    }

    protected final Object getObjectFromVariablePart(final long index) {
        return UnsafeUtils.getObject(variablePart, index);
    }

    protected final void putObjectFromVariablePart(final long index, final Object value) {
        UnsafeUtils.putObject(variablePart, index, value);
    }
}
