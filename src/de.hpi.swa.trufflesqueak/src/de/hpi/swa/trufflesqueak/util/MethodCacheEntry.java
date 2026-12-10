/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import com.oracle.truffle.api.CompilerAsserts;

import com.oracle.truffle.api.CompilerDirectives;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;

public final class MethodCacheEntry {
    private ClassObject classObject;
    private AbstractSqueakObjectWithClassAndHash selector;
    private Object result;
    private CompiledCodeObject fallbackMethod;

    public ClassObject getClassObject() {
        return classObject;
    }

    public Object getSelector() {
        return selector;
    }

    public Object getResult() {
        return result;
    }

    public CompiledCodeObject getOrCreateFallbackMethod() {
        if (fallbackMethod == null) {
            fallbackMethod = createFallbackMethod();
        }
        return fallbackMethod;
    }

    @CompilerDirectives.TruffleBoundary
    private CompiledCodeObject createFallbackMethod() {
        return classObject.resolveDispatchFailure(selector);
    }

    public void setResult(final Object object) {
        result = object;
        fallbackMethod = null;
    }

    public void freeAndRelease() {
        classObject = null; /* Release the class, which may have been removed from the image. */
        selector = null; /* Mark it free. */
        result = null; /* Release the method. */
        fallbackMethod = null;
    }

    public MethodCacheEntry reuseFor(final ClassObject lookupClass, final AbstractSqueakObjectWithClassAndHash lookupSelector) {
        classObject = lookupClass;
        selector = lookupSelector;
        result = null;
        fallbackMethod = null;
        return this;
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return "MethodCache[" + classObject + "/" + selector + "/" + result + "]" + " @" + Integer.toHexString(hashCode());
    }
}
