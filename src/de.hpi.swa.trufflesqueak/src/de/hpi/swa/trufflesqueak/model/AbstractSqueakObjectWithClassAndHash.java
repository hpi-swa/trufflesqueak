/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import org.graalvm.collections.UnmodifiableEconomicMap;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants.ObjectHeader;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public abstract class AbstractSqueakObjectWithClassAndHash extends AbstractSqueakObjectWithHash {
    /**
     * Spur uses an 64-bit object header (see {@link ObjectHeader}). In TruffleSqueak, we only care
     * about the hash, the class, and a few bits (e.g., the marking state for {@code #allInstances}
     * et al.). Instead of storing the original object header, we directly reference the class,
     * which avoids additional class table lookups. The 22-bit hash and the marking bits are stored
     * in the header of the Java object (see ObjectHeaderUtils).
     *
     * <p>
     * This field holds the {@link ClassObject} of this object, or {@link #FORWARDED} if this object
     * is forwarded. The forwarded state is deliberately not a bit in the object header: every send
     * checks its result for forwarding, and a read of the object header forces the allocation of
     * an object that could otherwise be escape analyzed. A read of this field folds for such
     * objects, and the check is a comparison with a constant otherwise.
     */
    private Object squeakClass;

    /** The value of {@link #squeakClass} in forwarded objects. */
    private static final Object FORWARDED = new Object();

    /**
     * The targets of forwarded objects. A forwarded object can still be in use (e.g., a method that
     * is being executed), so none of its fields can hold the target. Only slow paths follow
     * forwarding pointers.
     */
    private static final Map<AbstractSqueakObjectWithClassAndHash, AbstractSqueakObjectWithClassAndHash> FORWARDING_POINTERS = Collections.synchronizedMap(new WeakHashMap<>());

    // For special/well-known objects only.
    protected AbstractSqueakObjectWithClassAndHash() {
        /* Flags are zero and hash is uninitialized. squeakClass is null. */
        super();
    }

    @SuppressWarnings("this-escape")
    protected AbstractSqueakObjectWithClassAndHash(final SqueakImageChunk chunk) {
        initializeFrom(chunk);
    }

    protected AbstractSqueakObjectWithClassAndHash(final ClassObject klass) {
        /* Flags are zero and hash is uninitialized. */
        super();
        squeakClass = klass;
    }

    @SuppressWarnings("this-escape")
    protected AbstractSqueakObjectWithClassAndHash(final AbstractSqueakObjectWithClassAndHash original) {
        super(original);
        assert original.assertNotForwarded() && original.getSqueakClass().assertNotForwarded();
        squeakClass = original.squeakClass;
    }

    @Override
    public void initializeFrom(final SqueakImageChunk chunk) {
        super.initializeFrom(chunk);
        squeakClass = chunk.getSqueakClass();
    }

    @Override
    public final ClassObject getSqueakClass() {
        assert assertNotForwarded() && squeakClass instanceof ClassObject;
        return UnsafeUtils.uncheckedCast(squeakClass, ClassObject.class);
    }

    /**
     * Checks the class of this object by identity. Unlike {@code getSqueakClass() == klass}, this
     * does not cast the class field (which also holds forwarding pointers) to {@link ClassObject},
     * so compiled code needs no type check and no deoptimization path for a cast that cannot fail
     * when the identity check succeeds.
     */
    public final boolean hasSqueakClass(final ClassObject klass) {
        assert assertNotForwarded();
        return squeakClass == klass;
    }

    @Override
    public final ClassObject getSqueakClass(final SqueakImageContext image) {
        return getSqueakClass();
    }

    public final boolean needsSqueakClass() {
        return squeakClass == null;
    }

    public final String getSqueakClassName() {
        if (!isNotForwarded()) {
            return "forward to " + getForwardingPointer().getSqueakClassName();
        }
        return getSqueakClass().getClassName();
    }

    public final void setSqueakClass(final ClassObject newClass) {
        assert assertNotForwarded();
        squeakClass = newClass;
    }

    public final void becomeOtherClass(final AbstractSqueakObjectWithClassAndHash other) {
        final ClassObject otherSqClass = other.getSqueakClass();
        other.setSqueakClass(getSqueakClass());
        setSqueakClass(otherSqClass);
    }

    public final boolean hasFormatOf(final ClassObject other) {
        return getSqueakClass().getFormat() == other.getFormat();
    }

    public void forwardTo(final AbstractSqueakObjectWithClassAndHash pointer) {
        assert this != pointer && pointer.isNotForwarded() : "Forwarding pointer should neither be the same nor a forwarded object itself (" + this + "->" + pointer + ")";
        setForwardingPointer(pointer);
        squeakClass = FORWARDED;
    }

    @TruffleBoundary
    private void setForwardingPointer(final AbstractSqueakObjectWithClassAndHash pointer) {
        FORWARDING_POINTERS.put(this, pointer);
    }

    @Override
    public final boolean isNotForwarded() {
        return squeakClass != FORWARDED;
    }

    @Override
    public final AbstractSqueakObjectWithHash resolveForwardingPointer() {
        if (isNotForwarded()) {
            return this;
        } else {
            CompilerDirectives.transferToInterpreter();
            final AbstractSqueakObjectWithClassAndHash target = getForwardingPointer();
            assert target.isNotForwarded() : "Forwarding pointer should not be a forwarded object (" + MiscUtils.toObjectString(this) + "->" + MiscUtils.toObjectString(target) + ")";
            return target;
        }
    }

    @Override
    @TruffleBoundary
    public final AbstractSqueakObjectWithClassAndHash getForwardingPointer() {
        assert !isNotForwarded();
        final AbstractSqueakObjectWithClassAndHash target = FORWARDING_POINTERS.get(this);
        assert target != null : "Forwarded object without forwarding pointer: " + MiscUtils.toObjectString(this);
        return target;
    }

    public static final Object resolveForwardingPointer(final Object pointer) {
        return pointer instanceof final AbstractSqueakObjectWithClassAndHash p ? p.resolveForwardingPointer() : pointer;
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        final Object replacement = fromToMap.get(getSqueakClass());
        if (replacement != null) {
            setSqueakClass((ClassObject) replacement);
        }
    }
}
