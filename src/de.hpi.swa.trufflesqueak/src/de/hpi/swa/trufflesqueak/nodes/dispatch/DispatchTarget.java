/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import java.util.Arrays;

import com.oracle.truffle.api.Assumption;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.LookupMethodNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;

/**
 * What a method lookup resolves to, independent of the receiver class it started from. Two
 * receiver classes with the same {@link DispatchTarget} can share one direct dispatch node.
 *
 * @param kind how the target is called
 * @param method the method to call ({@code null} for {@link Kind#BAD_ARGUMENTS})
 * @param targetObject the object used as method for {@link Kind#OBJECT_AS_METHOD}, otherwise
 *            {@code null}
 * @param lookupClasses the lookup classes of the messages to create for
 *            {@link Kind#MESSAGE_FALLBACK} (see {@link DispatchFailureResult}), otherwise
 *            {@code null}
 */
record DispatchTarget(Kind kind, CompiledCodeObject method, Object targetObject, ClassObject[] lookupClasses) {
    enum Kind {
        /** The lookup found a method with the expected number of arguments. */
        METHOD,
        /** The lookup found a method with an unexpected number of arguments (perform only). */
        BAD_ARGUMENTS,
        /** The lookup failed, {@code method} is {@code doesNotUnderstand:} or {@code cannotInterpret:}. */
        MESSAGE_FALLBACK,
        /** The lookup found a non-method object, {@code method} is its {@code run:with:in:}. */
        OBJECT_AS_METHOD
    }

    private static final DispatchTarget BAD_ARGUMENTS = new DispatchTarget(Kind.BAD_ARGUMENTS, null, null, null);
    private static final Assumption[] NO_ASSUMPTIONS = new Assumption[0];

    static final int ANY_NUM_ARGS = -1;

    /**
     * Resolves the result of looking up {@code selector} in {@code lookupClass}.
     *
     * @param expectedNumArgs the number of arguments of the send, or {@link #ANY_NUM_ARGS} if the
     *            caller checks the number of arguments itself
     */
    static DispatchTarget resolve(final NativeObject selector, final ClassObject lookupClass, final Object lookupResult, final int expectedNumArgs, final boolean canPrimFail) {
        if (lookupResult instanceof final CompiledCodeObject lookupMethod) {
            if (expectedNumArgs == ANY_NUM_ARGS || lookupMethod.getNumArgs() == expectedNumArgs) {
                return new DispatchTarget(Kind.METHOD, lookupMethod, null, null);
            } else if (canPrimFail) {
                return BAD_ARGUMENTS;
            } else {
                assert false : "Expected method with " + expectedNumArgs + " arguments, got " + lookupMethod.getNumArgs();
                return new DispatchTarget(Kind.METHOD, lookupMethod, null, null);
            }
        } else if (lookupResult == null) {
            final DispatchFailureResult failure = lookupClass.resolveDispatchFailure(selector);
            return new DispatchTarget(Kind.MESSAGE_FALLBACK, failure.fallbackMethod(), null, failure.lookupClasses());
        } else {
            final ClassObject lookupResultClass = SqueakObjectClassNode.executeUncached(lookupResult);
            final Object runWithInLookupResult = LookupMethodNode.executeUncached(lookupResultClass, SqueakImageContext.getSlow().runWithInSelector);
            if (runWithInLookupResult instanceof final CompiledCodeObject runWithInMethod) {
                return new DispatchTarget(Kind.OBJECT_AS_METHOD, runWithInMethod, lookupResult, null);
            } else {
                assert runWithInLookupResult == null : "runWithInLookupResult should not be another Object";
                final DispatchFailureResult failure = lookupResultClass.resolveDispatchFailure(selector);
                return new DispatchTarget(Kind.MESSAGE_FALLBACK, failure.fallbackMethod(), null, failure.lookupClasses());
            }
        }
    }

    boolean isMethod() {
        return kind == Kind.METHOD;
    }

    boolean isSameAs(final DispatchTarget other) {
        return kind == other.kind && method == other.method && targetObject == other.targetObject && Arrays.equals(lookupClasses, other.lookupClasses);
    }

    static DispatchTarget forMethod(final CompiledCodeObject method) {
        return new DispatchTarget(Kind.METHOD, method, null, null);
    }

    /**
     * Assumptions for calling this target, independent of how it was looked up. Fallback methods
     * ({@code doesNotUnderstand:}, {@code cannotInterpret:}, {@code run:with:in:}) are called
     * directly as well, so their call targets must be stable, too.
     */
    Assumption[] createTargetAssumptions() {
        return method != null ? new Assumption[]{method.getCallTargetStable()} : NO_ASSUMPTIONS;
    }
}
