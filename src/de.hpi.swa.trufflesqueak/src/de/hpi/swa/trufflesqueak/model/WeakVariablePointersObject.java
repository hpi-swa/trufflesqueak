/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;
import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.utilities.TruffleWeakReference;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;

public final class WeakVariablePointersObject extends AbstractVariablePointersObject {
    public WeakVariablePointersObject(final SqueakImageChunk chunk) {
        super(chunk);
    }

    public WeakVariablePointersObject(final ClassObject classObject, final ObjectLayout layout, final int variableSize) {
        super(classObject, layout, variableSize);
    }

    public WeakVariablePointersObject(final WeakVariablePointersObject original) {
        super(original);
    }

    @Override
    protected void fillInVariablePart(final SqueakImageChunk chunk, final int instSize) {
        final SqueakImageContext image = chunk.getImage();
        final int numVariableSlots = chunk.getWordSize() - instSize;
        variablePart = new Object[numVariableSlots];
        /* Share weak-reference wrappers for repeated references to the same Smalltalk object. */
        final EconomicMap<AbstractSqueakObjectWithHash, TruffleWeakReference<AbstractSqueakObject>> weakRefs = EconomicMap.create(Equivalence.IDENTITY);
        for (int i = 0; i < numVariableSlots; i++) {
            final Object value = chunk.getPointer(instSize + i);
            if (value instanceof final AbstractSqueakObjectWithHash o) {
                TruffleWeakReference<AbstractSqueakObject> weakRef = weakRefs.get(o);
                if (weakRef == null) {
                    weakRef = new TruffleWeakReference<>(o, image.weakPointersQueue);
                    weakRefs.put(o, weakRef);
                }
                variablePart[i] = weakRef;
            } else {
                variablePart[i] = value;
            }
        }
    }

    public Object getFromWeakVariablePart(final Node node, final long index, final InlinedConditionProfile weakRefProfile) {
        final Object value = getObjectFromVariablePart(index);
        if (weakRefProfile.profile(node, value instanceof TruffleWeakReference<?>)) {
            final Object referent = ((TruffleWeakReference<?>) value).get();
            if (referent == null) {
                /* Drop the cleared weak reference so that it does not linger until the slot is overwritten. */
                putObjectFromVariablePart(index, NilObject.SINGLETON);
                return NilObject.SINGLETON;
            } else {
                return referent;
            }
        } else {
            assert value != null;
            return value;
        }
    }

    public void putIntoWeakVariablePart(final Node node, final long index, final Object value, final SqueakImageContext image, final InlinedConditionProfile profile) {
        putObjectFromVariablePart(index,
                        profile.profile(node, value instanceof AbstractSqueakObjectWithHash) ? new TruffleWeakReference<>((AbstractSqueakObjectWithHash) value, image.weakPointersQueue) : value);
    }

    @Override
    public boolean pointsTo(final SqueakObjectIdentityNode identityNode, final Node inlineTarget, final Object thang) {
        return layoutValuesPointTo(identityNode, inlineTarget, thang) || variablePartPointsTo(thang);
    }

    private boolean variablePartPointsTo(final Object thang) {
        for (final Object value : variablePart) {
            if (value == thang || value instanceof final TruffleWeakReference<?> o && o.get() == thang) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        super.pointersBecomeOneWay(fromToMap);
        for (int i = 0; i < variablePart.length; i++) {
            if (variablePart[i] instanceof final TruffleWeakReference<?> weakRef &&
                            weakRef.get() instanceof final AbstractSqueakObjectWithClassAndHash object &&
                            fromToMap.get(object) instanceof final AbstractSqueakObjectWithClassAndHash replacement) {
                variablePart[i] = new TruffleWeakReference<>(replacement, replacement.getSqueakClass().getImage().weakPointersQueue);
            }
        }
    }

    @Override
    protected void traceVariablePart(final ObjectTracer tracer) {
        /* Weak pointers are excluded from tracing, but their referents are marked after all other objects. */
        tracer.addWeakObject(this);
    }

    /** See {@link ObjectTracer#addWeakObject}. */
    public void traceWeakPointers(final ObjectTracer tracer) {
        for (final Object value : variablePart) {
            tracer.addIfUnmarked(value instanceof final TruffleWeakReference<?> weakRef ? weakRef.get() : value);
        }
    }

    @Override
    protected void traceVariablePart(final SqueakImageWriter tracer) {
        /* Weak pointers excluded from tracing. */
    }

    @Override
    protected void writeVariablePart(final SqueakImageWriter writer) {
        for (long i = 0; i < variablePart.length; i++) {
            writer.writeObjectIfTracedElseNil(getFromWeakVariablePart(null, i, InlinedConditionProfile.getUncached()));
        }
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return "a " + getSqueakClassName() + " @" + Integer.toHexString(hashCode()) + " of size " + variablePart.length;
    }
}
