/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import java.util.ArrayList;
import java.util.logging.Level;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeInterface;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.LogUtils;

public final class DispatchUtils {
    /**
     * Returns the assumption for the result of looking up {@code selector} in {@code startClass}
     * and calling {@code target} for it (see {@link SqueakImageContext#getLookupAssumption}).
     */
    static Assumption createLookupAssumption(final ClassObject startClass, final Object lookupResult, final NativeObject selector, final DispatchTarget target) {
        return startClass.getImage().getLookupAssumption(startClass, selector, lookupResult, lookupResult instanceof CompiledCodeObject ? null : target.method());
    }

    /**
     * Creates the assumptions for the result of a lookup in {@code startClass} that resolved to
     * {@code target}.
     *
     * @param selector the selector, or {@code null} if unknown
     */
    static Assumption[] createAssumptions(final ClassObject startClass, final Object lookupResult, final NativeObject selector, final DispatchTarget target) {
        if (selector != null) {
            return new Assumption[]{createLookupAssumption(startClass, lookupResult, selector, target)};
        }
        /*
         * Without a selector, the lookup cannot be checked again when a selector is flushed:
         * depend on any flush, on the classes that the lookup went through, and on the method.
         */
        final ArrayList<Assumption> list = new ArrayList<>();
        list.add(startClass.getImage().getAnySelectorLookupStable());
        if (target.method() != null) {
            list.add(target.method().getCallTargetStable());
        }
        final ClassObject definingClass = lookupResult instanceof final CompiledCodeObject method ? method.getMethodClassSlow() : null;
        ClassObject currentClass = startClass;
        while (currentClass != null) {
            list.add(currentClass.getClassHierarchyAndMethodDictStable());
            if (currentClass == definingClass) {
                break;
            } else {
                currentClass = currentClass.getSuperclassOrNull();
            }
        }
        return list.toArray(new Assumption[0]);
    }

    static void logMissingPrimitive(final AbstractPrimitiveNode primitiveNode, final CompiledCodeObject code) {
        assert primitiveNode == null && code.hasPrimitive();
        final int primitiveIndex = code.primitiveIndex();
        if (LogUtils.PRIMITIVES.isLoggable(Level.FINE)) {
            if (primitiveIndex == PrimitiveNodeFactory.PRIMITIVE_EXTERNAL_CALL_INDEX) {
                LogUtils.PRIMITIVES.fine("Named primitive not found for " + code);
            } else if (primitiveIndex != PrimitiveNodeFactory.PRIMITIVE_SIMULATION_GUARD_INDEX &&
                            primitiveIndex != PrimitiveNodeFactory.PRIMITIVE_ENSURE_MARKER_INDEX &&
                            primitiveIndex != PrimitiveNodeFactory.PRIMITIVE_ON_DO_MARKER_INDEX &&
                            primitiveIndex != 65 && primitiveIndex != 66 && primitiveIndex != 67) {
                LogUtils.PRIMITIVES.fine("Primitive #" + code.primitiveIndex() + " not found for " + code);
            }
        }
    }

    public static void logPrimitiveFailed(final NodeInterface primitiveNode) {
        if (LogUtils.PRIMITIVES.isLoggable(Level.FINER)) {
            logPrimitiveFailedBoundary(primitiveNode);
        }
    }

    @TruffleBoundary
    private static void logPrimitiveFailedBoundary(final NodeInterface primitiveNode) {
        LogUtils.PRIMITIVES.finer(primitiveNode.getClass().getSimpleName() + " failed");
    }

    @TruffleBoundary
    public static void handlePrimitiveFailedIndirect(final Node node, final CompiledCodeObject method, final PrimitiveFailed primitiveFailed) {
        if (method.hasStoreIntoTemp1AfterCallPrimitive()) {
            SqueakImageContext.get(node).setPrimFailCode(primitiveFailed);
        }
    }
}
