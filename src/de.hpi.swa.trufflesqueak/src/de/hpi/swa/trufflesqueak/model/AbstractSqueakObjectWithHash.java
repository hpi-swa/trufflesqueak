/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.interop.LookupMethodByStringNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelectorNaryNode.DispatchIndirectNaryNode.TryPrimitiveNaryNode;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;
import de.hpi.swa.trufflesqueak.util.ObjectHeaderUtils;

public abstract class AbstractSqueakObjectWithHash extends AbstractSqueakObject {
    /* Generate new hash if hash is 0 (see SpurMemoryManager>>#hashBitsOf:). */
    protected static final int HASH_UNINITIALIZED = 0;

    /*
     * The Squeak hash and the marking bits are stored in the header of the Java object (see
     * ObjectHeaderUtils).
     */

    protected AbstractSqueakObjectWithHash() {
        /* Flags are zero and hash is uninitialized. */
    }

    @SuppressWarnings("this-escape")
    protected AbstractSqueakObjectWithHash(final SqueakImageChunk chunk) {
        initializeFrom(chunk);
    }

    protected AbstractSqueakObjectWithHash(@SuppressWarnings("unused") final AbstractSqueakObjectWithHash original) {
        /* Flags are zero and hash is uninitialized. */
    }

    protected void initializeFrom(final SqueakImageChunk chunk) {
        /* The mark bit and the rest of the flags are set to zero when loading the image. */
        final int hash = chunk.getHash();
        if (hash != HASH_UNINITIALIZED) {
            ObjectHeaderUtils.setSqueakHash(this, hash);
        }
        chunk.setObject(this);
    }

    @Override
    public int getNumSlots() {
        CompilerAsserts.neverPartOfCompilation();
        return size();
    }

    public abstract ClassObject getSqueakClass();

    /**
     * Helper for accessing the class of an object from other threads (for example in
     * {@link de.hpi.swa.trufflesqueak.util.ObjectGraphUtils}). Those threads cannot access the
     * current context via {@link SqueakImageContext#get(Node)}.
     */
    public abstract ClassObject getSqueakClass(SqueakImageContext image);

    public abstract void fillin(SqueakImageChunk chunk);

    @Override
    public final long getOrCreateSqueakHash() {
        return getOrCreateSqueakHash(InlinedBranchProfile.getUncached(), null);
    }

    public final long getOrCreateSqueakHash(final InlinedBranchProfile needsHashProfile, final Node node) {
        assert assertNotForwarded();
        final int hash = ObjectHeaderUtils.getSqueakHash(this);
        if (hash == HASH_UNINITIALIZED) {
            /* Lazily initialize squeakHash. */
            needsHashProfile.enter(node);
            return ObjectHeaderUtils.createSqueakHash(this);
        }
        return hash;
    }

    public long getSqueakHash() {
        return getSqueakHashInt();
    }

    public final int getSqueakHashInt() {
        assert assertNotForwarded();
        return ObjectHeaderUtils.getSqueakHash(this);
    }

    public final boolean needsSqueakHash() {
        return getSqueakHashInt() == HASH_UNINITIALIZED;
    }

    @SuppressWarnings("this-escape")
    public final void setSqueakHash(final int newHash) {
        assert assertNotForwarded();
        ObjectHeaderUtils.setSqueakHash(this, newHash);
    }

    /**
     * The Java hash code of a Squeak object must not depend on its flags (see ObjectHeaderUtils).
     * It changes if a hashed object is given another Squeak hash (see
     * SqueakImageContext#changeSqueakHash).
     */
    @Override
    public int hashCode() {
        return ObjectHeaderUtils.identityHashCode(this);
    }

    @Override
    public boolean equals(final Object obj) {
        return this == obj;
    }

    /**
     * @return <tt>true</tt> if marked with <tt>currentMarkingFlag</tt>, <tt>false</tt> otherwise;
     *         thread safe
     */
    public final boolean isMarkedWith(final boolean currentMarkingFlag) {
        return ObjectHeaderUtils.isMarkedWith(this, currentMarkingFlag);
    }

    /**
     * Mark this object; thread safe.
     *
     * @return <tt>false</tt> if already marked, <tt>true</tt> otherwise
     */
    public final boolean tryToMarkWith(final boolean currentMarkingFlag) {
        return ObjectHeaderUtils.tryToMarkWith(this, currentMarkingFlag);
    }

    /**
     * Unmark this object; thread safe.
     */
    public final void unmarkWith(final boolean currentMarkingFlag) {
        tryToMarkWith(!currentMarkingFlag);
    }

    public abstract boolean isNotForwarded();

    @SuppressWarnings("this-escape")
    public final boolean assertNotForwarded() {
        assert isNotForwarded() : MiscUtils.toObjectString(this) + " was unexpectedly forwarded to " + MiscUtils.toObjectString(getForwardingPointer());
        return true;
    }

    public static final boolean assertNotForwarded(final Object object) {
        return !(object instanceof final AbstractSqueakObjectWithClassAndHash o) || o.assertNotForwarded();
    }

    protected abstract AbstractSqueakObjectWithHash getForwardingPointer();

    public abstract AbstractSqueakObjectWithHash resolveForwardingPointer();

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return "a " + getSqueakClass().getClassName() + " @" + Integer.toHexString(hashCode());
    }

    @TruffleBoundary
    public final Object send(final SqueakImageContext image, final String selector, final Object... arguments) {
        final Object methodObject = LookupMethodByStringNode.executeUncached(getSqueakClass(), selector);
        if (methodObject instanceof final CompiledCodeObject method) {
            final var state = image.suspendNormalExecution();
            try {
                final Object result = TryPrimitiveNaryNode.executeUncached(image.externalSenderFrame, method, this, arguments);
                if (result != null) {
                    return result;
                } else {
                    return IndirectCallNode.getUncached().call(method.getCallTarget(), FrameAccess.newWith(NilObject.SINGLETON, null, this, arguments));
                }
            } finally {
                state.close();
            }
        } else {
            throw SqueakExceptions.SqueakException.create("CompiledMethodObject expected, got: " + methodObject);
        }
    }

    public abstract void pointersBecomeOneWay(UnmodifiableEconomicMap<Object, Object> fromToMap);

    public void tracePointers(final ObjectTracer objectTracer) {
        objectTracer.addIfUnmarked(getSqueakClass(objectTracer.image));
    }

    public void trace(final SqueakImageWriter writer) {
        writer.traceIfNecessary(getSqueakClass());
    }

    public abstract void write(SqueakImageWriter writer);

    /* Returns true if more content is following. */
    protected final boolean writeHeader(final SqueakImageWriter writer) {
        return writeHeader(writer, getNumSlots(), 0);
    }

    protected final boolean writeHeader(final SqueakImageWriter writer, final int thisNumSlots, final int formatOffset) {
        long numSlots = thisNumSlots;
        if (numSlots >= SqueakImageConstants.OVERFLOW_SLOTS) {
            writer.writeLong(numSlots | SqueakImageConstants.SLOTS_MASK);
            numSlots = SqueakImageConstants.OVERFLOW_SLOTS;
        }
        writer.writeObjectHeader(numSlots, getSqueakHash(), getSqueakClass(), formatOffset);
        if (numSlots == 0) {
            writer.writePadding(SqueakImageConstants.WORD_SIZE); /* Write alignment word. */
            return false;
        } else {
            return true;
        }
    }
}
