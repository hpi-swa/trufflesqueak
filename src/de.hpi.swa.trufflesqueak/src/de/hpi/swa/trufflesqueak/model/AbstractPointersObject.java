/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import java.util.Arrays;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectIdentityNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public abstract class AbstractPointersObject extends AbstractSqueakObjectWithClassAndHash {
    /*
     * Field addresses for Unsafe access. `static final` allows SubstrateVM to intercept and
     * recalculate addresses before native image generation.
     */
    public static final long PRIMITIVE_USED_MAP_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "primitiveUsedMap");
    public static final long PRIMITIVE_0_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "primitive0");
    public static final long PRIMITIVE_1_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "primitive1");
    public static final long OBJECT_0_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "object0");
    public static final long OBJECT_1_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "object1");
    public static final long OBJECT_2_ADDRESS = UnsafeUtils.getAddress(AbstractPointersObject.class, "object2");

    @CompilationFinal private ObjectLayout layout;

    public int primitiveUsedMap;
    public long primitive0;
    public long primitive1;

    public Object object0 = NilObject.SINGLETON;
    public Object object1 = NilObject.SINGLETON;
    public Object object2 = NilObject.SINGLETON;

    @CompilationFinal(dimensions = 0) public long[] primitiveExtension;
    @CompilationFinal(dimensions = 0) public Object[] objectExtension;

    protected AbstractPointersObject() {
        super();
    }

    protected AbstractPointersObject(final SqueakImageChunk chunk) {
        super(chunk);
    }

    protected AbstractPointersObject(final ClassObject classObject, final ObjectLayout layout) {
        super(classObject);
        this.layout = layout;
        assert classObject.getLayout() == this.layout : "Layout mismatch";
        primitiveExtension = this.layout.getFreshPrimitiveExtension();
        objectExtension = this.layout.getFreshObjectExtension();
    }

    protected AbstractPointersObject(final AbstractPointersObject original) {
        super(original);
        layout = original.layout;

        primitiveUsedMap = original.primitiveUsedMap;
        primitive0 = original.primitive0;
        primitive1 = original.primitive1;

        object0 = original.object0;
        object1 = original.object1;
        object2 = original.object2;

        if (original.primitiveExtension != null) {
            primitiveExtension = original.primitiveExtension.clone();
        }
        if (original.objectExtension != null) {
            objectExtension = original.objectExtension.clone();
        }
    }

    public final void copyLayoutValuesFrom(final AbstractPointersObject anotherObject) {
        if (layout != anotherObject.layout) {
            /* Instances of the same class may still have different (outdated) layouts. */
            copyLayoutValuesFromSlow(anotherObject);
            return;
        }
        primitiveUsedMap = anotherObject.primitiveUsedMap;
        primitive0 = anotherObject.primitive0;
        primitive1 = anotherObject.primitive1;
        object0 = anotherObject.object0;
        object1 = anotherObject.object1;
        object2 = anotherObject.object2;
        if (anotherObject.primitiveExtension != null) {
            UnsafeUtils.copyLongs(anotherObject.primitiveExtension, 0, primitiveExtension, 0, anotherObject.primitiveExtension.length);
        }
        if (anotherObject.objectExtension != null) {
            ArrayUtils.arraycopy(anotherObject.objectExtension, 0, objectExtension, 0, anotherObject.objectExtension.length);
        }
    }

    @TruffleBoundary
    private void copyLayoutValuesFromSlow(final AbstractPointersObject anotherObject) {
        assert getSqueakClass() == anotherObject.getSqueakClass() && layout.getInstSize() == anotherObject.layout.getInstSize();
        final int instSize = anotherObject.layout.getInstSize();
        for (int i = 0; i < instSize; i++) {
            instVarAtPut0Slow(i, anotherObject.instVarAt0Slow(i));
        }
    }

    @Override
    public final void fillin(final SqueakImageChunk chunk) {
        layout = getSqueakClass().getLayout();
        primitiveExtension = layout.getFreshPrimitiveExtension();
        objectExtension = layout.getFreshObjectExtension();
        final AbstractPointersObjectWriteNode writeNode = AbstractPointersObjectWriteNode.getUncached();
        final int instSize = instsize();
        for (int i = 0; i < instSize; i++) {
            writeNode.execute(this, i, chunk.getPointer(i));
        }
        fillInVariablePart(chunk, instSize);
        assert size() == chunk.getWordSize();
    }

    protected abstract void fillInVariablePart(SqueakImageChunk chunk, int instSize);

    public final ObjectLayout getLayout() {
        assert layout != null;
        return layout;
    }

    public final void changeClassTo(final ClassObject newClass) {
        setSqueakClass(newClass);
        migrateToLayout(newClass.getLayout());
    }

    @TruffleBoundary
    public final void updateLayout() {
        final ObjectLayout latestLayout = getSqueakClass().getLayout();
        assert !layout.isValid() && layout != latestLayout : "Layout upgrade requested, but layout is latest";
        migrateToLayout(latestLayout);
    }

    @TruffleBoundary
    public final void updateLayout(final long index, final Object value) {
        assert !layout.getLocation(index).canStore(value);
        final ClassObject squeakClass = getSqueakClass();
        ObjectLayout latestLayout = squeakClass.getLayout();
        if (!latestLayout.getLocation(index).canStore(value)) {
            latestLayout = latestLayout.evolveLocation(squeakClass, index, value);
        } else {
            assert !layout.isValid() && layout != latestLayout : "Layout must have changed";
        }
        if (layout != latestLayout) { // layout may have evolved in place
            migrateToLayout(latestLayout);
        }
    }

    @TruffleBoundary
    private void migrateToLayout(final ObjectLayout targetLayout) {
        assert targetLayout.isValid() : "Should not migrate to outdated layout";
        ObjectLayout newLayout = targetLayout;
        final ObjectLayout oldLayout = layout;
        assert oldLayout.getInstSize() == newLayout.getInstSize();
        final int instSize = oldLayout.getInstSize();
        final ClassObject squeakClass = getSqueakClass();
        final Object[] values = new Object[instSize];
        for (int i = 0; i < instSize; i++) {
            final SlotLocation oldLocation = oldLayout.getLocation(i);
            final SlotLocation newLocation = newLayout.getLocation(i);
            if (oldLocation.isSet(this)) {
                final Object oldValue = oldLocation.read(this);
                oldLocation.unset(this);
                if (!newLocation.canStore(oldValue)) {
                    newLayout = newLayout.evolveLocation(squeakClass, i, oldValue);
                }
                values[i] = oldValue;
            }
        }
        final int oldLayoutNumPrimitiveExtension = oldLayout.getNumPrimitiveExtension();
        final int newLayoutNumPrimitiveExtension = newLayout.getNumPrimitiveExtension();
        if (oldLayoutNumPrimitiveExtension != newLayoutNumPrimitiveExtension) {
            // primitiveExtension has grown ...
            if (primitiveExtension == null) {
                assert oldLayoutNumPrimitiveExtension == 0;
                // ... primitiveExtension now needed
                primitiveExtension = newLayout.getFreshPrimitiveExtension();
            } else {
                if (newLayoutNumPrimitiveExtension == 0) {
                    // ... primitiveExtension no longer needed
                    primitiveExtension = null;
                } else {
                    // ... resize primitiveExtension
                    primitiveExtension = Arrays.copyOf(primitiveExtension, newLayoutNumPrimitiveExtension);
                }
            }
        }
        final int oldLayoutNumObjectExtension = oldLayout.getNumObjectExtension();
        final int newLayoutNumObjectExtension = newLayout.getNumObjectExtension();
        if (oldLayoutNumObjectExtension != newLayoutNumObjectExtension) {
            // objectExtension has grown ...
            if (objectExtension == null) {
                assert oldLayoutNumObjectExtension == 0;
                // ... objectExtension now needed
                objectExtension = newLayout.getFreshObjectExtension();
            } else if (newLayoutNumObjectExtension == 0) {
                // ... objectExtension no longer needed
                objectExtension = null;
            } else {
                // ... resize objectExtension
                objectExtension = Arrays.copyOf(objectExtension, newLayoutNumObjectExtension);
                for (int i = oldLayoutNumObjectExtension; i < newLayoutNumObjectExtension; i++) {
                    objectExtension[i] = NilObject.SINGLETON;
                }
            }
        }
        assert newLayoutNumPrimitiveExtension == 0 || newLayoutNumPrimitiveExtension == primitiveExtension.length;
        assert newLayoutNumObjectExtension == 0 || newLayoutNumObjectExtension == objectExtension.length;

        for (int i = 0; i < instSize; i++) {
            final Object value = values[i];
            if (value != null) {
                final SlotLocation newLocation = newLayout.getLocation(i);
                assert newLocation.canStore(value) : "Evolved new location must be able to store value";
                newLocation.writeMustSucceed(this, value);
            }
        }
        layout = newLayout;
        assert layout.getNumPrimitiveExtension() == 0 || layout.getNumPrimitiveExtension() == primitiveExtension.length;
        assert layout.getNumObjectExtension() == 0 || layout.getNumObjectExtension() == objectExtension.length;
    }

    public final void becomeLayout(final AbstractPointersObject other) {
        assert getClass() == other.getClass();
        becomeOtherClass(other);

        CompilerDirectives.transferToInterpreterAndInvalidate();

        // Copy all values.
        final ObjectLayout otherLayout = other.layout;

        final int otherPrimitiveUsedMap = other.primitiveUsedMap;
        final long otherPrimitive0 = other.primitive0;
        final long otherPrimitive1 = other.primitive1;

        final Object otherObject0 = other.object0;
        final Object otherObject1 = other.object1;
        final Object otherObject2 = other.object2;

        final long[] otherPrimitiveExtension = other.primitiveExtension;
        final Object[] otherObjectExtension = other.objectExtension;

        // Move content from this object to the other.
        other.layout = layout;

        other.primitiveUsedMap = primitiveUsedMap;
        other.primitive0 = primitive0;
        other.primitive1 = primitive1;

        other.object0 = object0;
        other.object1 = object1;
        other.object2 = object2;

        other.primitiveExtension = primitiveExtension;
        other.objectExtension = objectExtension;

        // Move copied content to this object.
        layout = otherLayout;

        primitiveUsedMap = otherPrimitiveUsedMap;
        primitive0 = otherPrimitive0;
        primitive1 = otherPrimitive1;

        object0 = otherObject0;
        object1 = otherObject1;
        object2 = otherObject2;

        primitiveExtension = otherPrimitiveExtension;
        objectExtension = otherObjectExtension;
    }

    @Override
    public final int instsize() {
        assert getSqueakClass().getBasicInstanceSize() == getLayout().getInstSize();
        return getLayout().getInstSize();
    }

    public final Object instVarAt0Slow(final long index) {
        CompilerAsserts.neverPartOfCompilation();
        return AbstractPointersObjectReadNode.executeUncached(this, index);
    }

    public final void instVarAtPut0Slow(final long index, final Object value) {
        CompilerAsserts.neverPartOfCompilation();
        AbstractPointersObjectWriteNode.executeUncached(this, index, value);
    }

    protected final boolean layoutValuesPointTo(final SqueakObjectIdentityNode identityNode, final Node inlineTarget, final Object thang) {
        if (thang instanceof AbstractSqueakObjectWithHash) {
            /* Such objects are only stored in object locations and are compared by reference. */
            return object0 == thang || object1 == thang || object2 == thang || objectExtension != null && ArrayUtils.contains(objectExtension, thang);
        } else {
            return locationsPointTo(identityNode, inlineTarget, thang);
        }
    }

    /**
     * Slow path for nil and immediates: unused fields are nil, and immediates are stored in
     * primitive locations or as boxed objects in object locations.
     */
    @TruffleBoundary
    private boolean locationsPointTo(final SqueakObjectIdentityNode identityNode, final Node inlineTarget, final Object thang) {
        for (final SlotLocation slotLocation : getLayout().getLocations()) {
            if (identityNode.execute(inlineTarget, slotLocation.read(this), thang)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        super.pointersBecomeOneWay(fromToMap);
        final Object migratedObject0 = fromToMap.get(object0);
        if (migratedObject0 != null) {
            object0 = migratedObject0;
        }
        final Object migratedObject1 = fromToMap.get(object1);
        if (migratedObject1 != null) {
            object1 = migratedObject1;
        }
        final Object migratedObject2 = fromToMap.get(object2);
        if (migratedObject2 != null) {
            object2 = migratedObject2;
        }
        if (objectExtension != null) {
            ArrayUtils.replaceAll(objectExtension, fromToMap);
        }
    }

    @Override
    public final void tracePointers(final ObjectTracer tracer) {
        super.tracePointers(tracer);
        tracer.addIfUnmarked(object0);
        tracer.addIfUnmarked(object1);
        tracer.addIfUnmarked(object2);
        if (objectExtension != null) {
            tracer.addAllIfUnmarked(objectExtension);
        }
        traceVariablePart(tracer);
    }

    protected abstract void traceVariablePart(ObjectTracer tracer);

    @Override
    public final void trace(final SqueakImageWriter writer) {
        super.trace(writer);
        writer.traceIfNecessary(object0);
        writer.traceIfNecessary(object1);
        writer.traceIfNecessary(object2);
        if (objectExtension != null) {
            writer.traceAllIfNecessary(objectExtension);
        }
        traceVariablePart(writer);
    }

    protected abstract void traceVariablePart(SqueakImageWriter tracer);

    @Override
    public final void write(final SqueakImageWriter writer) {
        if (writeHeader(writer)) {
            final AbstractPointersObjectReadNode readNode = AbstractPointersObjectReadNode.getUncached();
            final int instsize = instsize();
            for (int i = 0; i < instsize; i++) {
                writer.writeObject(readNode.execute(this, i));
            }
            writeVariablePart(writer);
        }
    }

    protected abstract void writeVariablePart(SqueakImageWriter writer);
}
