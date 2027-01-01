/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.lang.reflect.Method;
import java.util.logging.Level;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleOptions;

public final class GCUtils {
    /*
     * The JDK has no API for a young collection, System.gc() is a full collection. Native Image
     * performs one for its internal GC cause "RuntimeStateTrimYoungGC". Its heap classes are not
     * exported, so they are accessed reflectively. This class is initialized at image build time:
     * the collector, the cause, and the method are resolved there and end up in the image heap.
     */
    private static final String NATIVE_IMAGE_HEAP_PACKAGE = "com.oracle.svm.guest.staging.core.heap.";
    private static final Object NATIVE_IMAGE_GC;
    private static final Object NATIVE_IMAGE_YOUNG_GC_CAUSE;
    private static final Method NATIVE_IMAGE_GC_COLLECT;

    static {
        Object gc = null;
        Object youngGCCause = null;
        Method collect = null;
        if (TruffleOptions.AOT) {
            try {
                final Class<?> heapClass = ReflectionUtils.lookupClass(NATIVE_IMAGE_HEAP_PACKAGE + "Heap");
                final Class<?> gcCauseClass = ReflectionUtils.lookupClass(NATIVE_IMAGE_HEAP_PACKAGE + "GCCause");
                gc = ReflectionUtils.lookupMethod(heapClass, "getGC").invoke(ImageSingletons.lookup(heapClass));
                youngGCCause = ReflectionUtils.lookupField(gcCauseClass, "RuntimeStateTrimYoungGC").get(null);
                collect = ReflectionUtils.lookupMethod(ReflectionUtils.lookupClass(NATIVE_IMAGE_HEAP_PACKAGE + "GC"), "collect", gcCauseClass);
            } catch (final ReflectiveOperationException | RuntimeException e) {
                /* Not available in this version of Native Image: fall back to full collections. */
                LogUtils.GC.log(Level.WARNING, "Young collections are not available", e);
                gc = null;
                youngGCCause = null;
                collect = null;
            }
        }
        NATIVE_IMAGE_GC = gc;
        NATIVE_IMAGE_YOUNG_GC_CAUSE = youngGCCause;
        NATIVE_IMAGE_GC_COLLECT = collect;
    }

    private GCUtils() {
    }

    public static boolean supportsYoungCollections() {
        return NATIVE_IMAGE_GC_COLLECT != null;
    }

    /** Performs a young collection, or a full collection if that fails. */
    @TruffleBoundary
    public static void collectYoung() {
        assert supportsYoungCollections();
        try {
            NATIVE_IMAGE_GC_COLLECT.invoke(NATIVE_IMAGE_GC, NATIVE_IMAGE_YOUNG_GC_CAUSE);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            LogUtils.GC.log(Level.WARNING, "Young collection failed", e);
            MiscUtils.systemGC();
        }
    }
}
