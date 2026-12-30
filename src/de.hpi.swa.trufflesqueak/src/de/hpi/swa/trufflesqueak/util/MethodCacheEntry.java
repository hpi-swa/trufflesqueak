/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;

public final class MethodCacheEntry {
    private static final int NO_SHORTCUTS_INDEX = SqueakImageContext.MAX_DNU_SHORTCUT_ARITY + 1;
    private static final int FAILURE_ARRAY_SIZE = NO_SHORTCUTS_INDEX + 1;

    private ClassObject classObject;
    private NativeObject selector;
    private Object result;
    /**
     * {@code null}, a {@link DispatchFailureResult} (for {@code NO_SHORTCUTS}), or an array
     * indexed by arity with {@code NO_SHORTCUTS} in the last slot.
     */
    private Object dispatchFailure;

    public ClassObject getClassObject() {
        return classObject;
    }

    public Object getSelector() {
        return selector;
    }

    public boolean hasResult() {
        return result != null;
    }

    /** Returns the cached result, {@code this} if the lookup failed, or {@code null} if empty. */
    public Object getRawResult() {
        return result;
    }

    public Object getResult() {
        return result == this ? null : result;
    }

    public boolean usesMethod(final CompiledCodeObject method) {
        if (result == method) {
            return true;
        }
        final Object failure = dispatchFailure;
        if (failure instanceof final DispatchFailureResult single) {
            return single.fallbackMethod() == method;
        } else if (failure instanceof final DispatchFailureResult[] array) {
            for (final DispatchFailureResult entry : array) {
                if (entry != null && entry.fallbackMethod() == method) {
                    return true;
                }
            }
        }
        return false;
    }

    public DispatchFailureResult getOrCreateDispatchFailure(final ClassObject lookupClass, final NativeObject lookupSelector) {
        final Object cached = dispatchFailure;
        if (cached != null && classObject == lookupClass && selector == lookupSelector) {
            if (cached instanceof final DispatchFailureResult single) {
                return single;
            } else if (cached instanceof final DispatchFailureResult[] array && array[NO_SHORTCUTS_INDEX] != null) {
                return array[NO_SHORTCUTS_INDEX];
            }
        }
        return createDispatchFailure(lookupClass, lookupSelector);
    }

    public DispatchFailureResult getOrCreateDispatchFailure(final ClassObject lookupClass, final NativeObject lookupSelector, final int arity) {
        if (arity < 0 || arity > SqueakImageContext.MAX_DNU_SHORTCUT_ARITY) {
            return getOrCreateDispatchFailure(lookupClass, lookupSelector);
        }
        final Object cached = dispatchFailure;
        if (cached != null && classObject == lookupClass && selector == lookupSelector) {
            if (cached instanceof final DispatchFailureResult[] array) {
                final DispatchFailureResult entry = array[arity];
                if (entry != null) {
                    return entry;
                }
            } else if (cached instanceof final DispatchFailureResult single) {
                return single;
            }
        }
        return createShortcutFailure(lookupClass, lookupSelector, arity);
    }

    @TruffleBoundary
    private DispatchFailureResult createDispatchFailure(final ClassObject lookupClass, final NativeObject lookupSelector) {
        final DispatchFailureResult created = lookupClass.resolveDispatchFailure(lookupSelector);
        if (classObject == lookupClass && selector == lookupSelector && result == this) {
            if (dispatchFailure instanceof final DispatchFailureResult[] array) {
                array[NO_SHORTCUTS_INDEX] = created;
            } else if (lookupClass.getImage().hasDNUShortcuts()) {
                final DispatchFailureResult[] array = new DispatchFailureResult[FAILURE_ARRAY_SIZE];
                array[NO_SHORTCUTS_INDEX] = created;
                dispatchFailure = array;
            } else {
                dispatchFailure = created;
            }
        }
        return created;
    }

    @TruffleBoundary
    private DispatchFailureResult createShortcutFailure(final ClassObject lookupClass, final NativeObject lookupSelector, final int arity) {
        if (!lookupClass.getImage().hasDNUShortcuts()) {
            return createDispatchFailure(lookupClass, lookupSelector);
        }
        final DispatchFailureResult created = lookupClass.resolveDispatchFailure(lookupSelector, arity);
        if (classObject == lookupClass && selector == lookupSelector && result == this) {
            if (dispatchFailure instanceof final DispatchFailureResult[] existing) {
                existing[arity] = created;
            } else {
                final DispatchFailureResult[] array = new DispatchFailureResult[FAILURE_ARRAY_SIZE];
                if (dispatchFailure instanceof final DispatchFailureResult single) {
                    array[NO_SHORTCUTS_INDEX] = single;
                }
                array[arity] = created;
                dispatchFailure = array;
            }
        }
        return created;
    }

    public void setResult(final Object object) {
        final Object newResult = object == null ? this : object;
        if (result != newResult) {
            result = newResult;
            dispatchFailure = null;
        }
    }

    public void freeAndRelease() {
        classObject = null; /* Release the class, which may have been removed from the image. */
        selector = null; /* Mark it free. */
        result = null; /* Release the method. */
        dispatchFailure = null;
    }

    public MethodCacheEntry reuseFor(final ClassObject lookupClass, final NativeObject lookupSelector) {
        classObject = lookupClass;
        selector = lookupSelector;
        result = null;
        dispatchFailure = null;
        return this;
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return "MethodCache[" + classObject + "/" + selector + "/" + result + "]" + " @" + Integer.toHexString(hashCode());
    }
}
