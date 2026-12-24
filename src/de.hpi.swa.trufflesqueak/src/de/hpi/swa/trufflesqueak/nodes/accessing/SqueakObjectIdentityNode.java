/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.accessing;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@GenerateInline
@GenerateCached(true)
public abstract class SqueakObjectIdentityNode extends AbstractNode {

    public abstract boolean execute(Node node, Object left, Object right);

    /**
     * Identity of two Squeak objects outside of nodes. Immediates are boxed in Java and must be
     * compared by value. Foreign objects are compared by reference.
     */
    public static boolean isIdentical(final Object left, final Object right) {
        if (left == right) {
            return true;
        } else if (left instanceof final Long l) {
            return right instanceof final Long r && l.longValue() == r.longValue();
        } else if (left instanceof final Double l) {
            return right instanceof final Double r && Double.doubleToRawLongBits(l) == Double.doubleToRawLongBits(r);
        } else if (left instanceof final Character l) {
            return right instanceof final Character r && l.charValue() == r.charValue();
        } else if (left instanceof final Boolean l) {
            return right instanceof final Boolean r && l.booleanValue() == r.booleanValue();
        } else if (left instanceof final CharacterObject l) {
            return right instanceof final CharacterObject r && l.getValue() == r.getValue();
        } else {
            return false;
        }
    }

    /** Whether one of the objects is identical to the element (see {@link #isIdentical}). */
    public static boolean containsIdentical(final Object[] objects, final Object element) {
        if (element instanceof Long || element instanceof Double || element instanceof Character || element instanceof Boolean || element instanceof CharacterObject) {
            for (final Object object : objects) {
                if (isIdentical(element, object)) {
                    return true;
                }
            }
            return false;
        } else {
            return ArrayUtils.contains(objects, element);
        }
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "left == right")
    protected static final boolean doJavaIdenticalObject(final Object left, final Object right) {
        return BooleanObject.TRUE;
    }

    @Specialization
    protected static final boolean doLong(final long left, final long right) {
        return BooleanObject.wrap(left == right);
    }

    @Specialization
    protected static final boolean doChar(final char left, final char right) {
        return BooleanObject.wrap(left == right);
    }

    @Specialization
    protected static final boolean doBoolean(final boolean left, final boolean right) {
        return BooleanObject.wrap(left == right);
    }

    @Specialization
    protected static final boolean doDouble(final double left, final double right) {
        return BooleanObject.wrap(Double.doubleToRawLongBits(left) == Double.doubleToRawLongBits(right));
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "isUsedJavaPrimitive(left)")
    protected static final boolean doPrimitiveAbstractSqueakObject(final Object left, final AbstractSqueakObject right) {
        return BooleanObject.FALSE;
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "isUsedJavaPrimitive(right)")
    protected static final boolean doAbstractSqueakObjectPrimitive(final AbstractSqueakObject left, final Object right) {
        return BooleanObject.FALSE;
    }

    @SuppressWarnings("unused")
    @Specialization(guards = {"isUsedJavaPrimitive(left)", "isUsedJavaPrimitive(right)", "left.getClass() != right.getClass()"})
    protected static final boolean doNonComparablePrimitives(final Object left, final Object right) {
        return BooleanObject.FALSE;
    }

    @Specialization(guards = "!isCharacterObject(left)", replaces = {"doJavaIdenticalObject", "doAbstractSqueakObjectPrimitive"})
    protected static final boolean doAbstractSqueakObjectGeneric(final AbstractSqueakObject left, final Object right) {
        assert !(left instanceof final AbstractSqueakObjectWithClassAndHash l) || l.assertNotForwarded();
        assert !(right instanceof final AbstractSqueakObjectWithClassAndHash r) || r.assertNotForwarded();
        return BooleanObject.wrap(left == right);
    }

    @Specialization
    protected static final boolean doCharacterObject(final CharacterObject left, final CharacterObject right) {
        return BooleanObject.wrap(left.getValue() == right.getValue());
    }

    @Specialization(replaces = "doCharacterObject")
    protected static final boolean doCharacterObjectGeneric(final CharacterObject left, final Object right) {
        if (right instanceof final CharacterObject o) {
            return doCharacterObject(left, o);
        } else {
            return BooleanObject.FALSE;
        }
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "isForeignObject(left)")
    protected static final boolean doForeignAbstractSqueakObject(final Object left, final AbstractSqueakObject right) {
        return BooleanObject.FALSE;
    }

    /** (inspired by SimpleLanguage's {@code SLEqualNode}). */
    @Specialization(guards = "isForeignObject(left) || isForeignObject(right)", limit = "4")
    protected static final boolean doForeignObject(final Object left, final Object right,
                    @CachedLibrary("left") final InteropLibrary leftInterop,
                    @CachedLibrary("right") final InteropLibrary rightInterop) {
        try {
            if (leftInterop.isBoolean(left) && rightInterop.isBoolean(right)) {
                return doBoolean(leftInterop.asBoolean(left), rightInterop.asBoolean(right));
            } else if (leftInterop.isNull(left) && rightInterop.isNull(right)) {
                return BooleanObject.TRUE;
            } else if (leftInterop.fitsInLong(left) && rightInterop.fitsInLong(right)) {
                return doLong(leftInterop.asLong(left), rightInterop.asLong(right));
            } else if (leftInterop.fitsInDouble(left) && rightInterop.fitsInDouble(right)) {
                return doDouble(leftInterop.asDouble(left), rightInterop.asDouble(right));
            } else if (leftInterop.hasIdentity(left) && rightInterop.hasIdentity(right)) {
                return BooleanObject.wrap(leftInterop.isIdentical(left, right, rightInterop));
            } else if (left instanceof final Character l && right instanceof final Character r) {
                return doChar(l, r);
            } else if (left instanceof final CharacterObject l && right instanceof final CharacterObject r) {
                return doCharacterObject(l, r);
            } else {
                return BooleanObject.wrap(left == right);
            }
        } catch (final UnsupportedMessageException e) {
            throw CompilerDirectives.shouldNotReachHere(e);
        }
    }
}
