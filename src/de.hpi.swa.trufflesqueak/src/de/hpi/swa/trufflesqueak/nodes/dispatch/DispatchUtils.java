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
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.LogUtils;

public final class DispatchUtils {
    static Assumption[] createAssumptions(final ClassObject startClass, final Object lookupResult) {
        final ClassObject targetClass;
        final Assumption callTargetStable;
        if (lookupResult instanceof CompiledCodeObject method) {
            assert method.isCompiledMethod();
            targetClass = method.getMethodClassSlow();
            callTargetStable = method.getCallTargetStable();
        } else {
            /* DNU or OAM, return assumptions for all superclasses. */
            targetClass = null;
            callTargetStable = null;
        }
        return createAssumptions(startClass, targetClass, callTargetStable);
    }

    /**
     * Returns the assumptions that guard a direct dispatch from startClass to the given target. The
     * arrays are shared between all send sites with the same lookup class and target (they must not
     * be modified) because most send sites dispatch to a small set of class/method combinations.
     */
    static Assumption[] createAssumptions(final ClassObject startClass, final ClassObject targetClass, final Assumption callTargetStable) {
        /* DNU and OAM (no callTargetStable) share the assumptions for all superclasses. */
        final Assumption key = callTargetStable == null ? Assumption.ALWAYS_VALID : callTargetStable;
        final Assumption[] cachedAssumptions = startClass.getCachedDispatchAssumptions(key);
        if (cachedAssumptions != null && Assumption.isValidAssumption(cachedAssumptions)) {
            return cachedAssumptions;
        }
        final Assumption[] assumptions = createAssumptionsUncached(startClass, targetClass, callTargetStable);
        startClass.cacheDispatchAssumptions(key, assumptions);
        return assumptions;
    }

    private static Assumption[] createAssumptionsUncached(final ClassObject startClass, final ClassObject targetClass, final Assumption callTargetStable) {
        if (startClass == targetClass) {
            startClass.ensureBehaviorHash();
            if (callTargetStable == null) {
                return new Assumption[]{startClass.getClassHierarchyAndMethodDictStable()};
            } else {
                return new Assumption[]{startClass.getClassHierarchyAndMethodDictStable(), callTargetStable};
            }
        } else {
            final ArrayList<Assumption> list = new ArrayList<>();
            if (callTargetStable != null) {
                list.add(callTargetStable);
            }
            ClassObject currentClass = startClass;
            while (currentClass != null) {
                /* Selectors are flushed in the classes of the class table (primitive 119). */
                currentClass.ensureBehaviorHash();
                list.add(currentClass.getClassHierarchyAndMethodDictStable());
                if (currentClass == targetClass) {
                    break;
                } else {
                    currentClass = currentClass.getSuperclassOrNull();
                }
            }
            // TODO: the receiverClass can be an outdated version of methodClass. In this case, a
            // list of assumptions for the entire class hierarchy is returned. Maybe this can/should
            // be avoided.
            return list.toArray(new Assumption[0]);
        }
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
