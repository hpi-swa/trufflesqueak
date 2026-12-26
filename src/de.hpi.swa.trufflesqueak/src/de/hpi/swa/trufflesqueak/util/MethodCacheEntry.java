/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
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

    private ClassObject classObject;
    private NativeObject selector;
    private Object result;
    private DispatchFailureResult dispatchFailure;

    public ClassObject getClassObject() {
        return classObject;
    }

    public Object getSelector() {
        return selector;
    }

    public boolean hasResult() {
        return result != null;
    }

    /** Returns the cached result, {@link SqueakImageContext#NOT_FOUND} if absent, or {@code null} if empty. */
    public Object getRawResult() {
        return result;
    }

    public Object getResult() {
        return result == SqueakImageContext.NOT_FOUND ? null : result;
    }

    public boolean usesMethod(final CompiledCodeObject method) {
        return result == method || (dispatchFailure != null && dispatchFailure.fallbackMethod() == method);
    }

    /**
     * @param arity the number of arguments of the send, or
     *            {@link DispatchFailureResult#NO_SHORTCUTS}
     */
    public DispatchFailureResult getOrCreateDispatchFailureResult(final int arity) {
        if (dispatchFailure == null || dispatchFailure.arity() != arity) {
            dispatchFailure = createDispatchFailureResult(arity);
        }
        return dispatchFailure;
    }

    @TruffleBoundary
    private DispatchFailureResult createDispatchFailureResult(final int arity) {
        return classObject.resolveDispatchFailure(selector, arity);
    }

    public void setResult(final Object object) {
        final Object newResult = object == null ? SqueakImageContext.NOT_FOUND : object;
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
