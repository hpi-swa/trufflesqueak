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
     * Creates the assumptions for the result of looking up {@code selector} in {@code startClass}:
     * the selector was not flushed (which the image does after changing a method dictionary), and
     * the classes that the lookup went through still have the same superclass and method
     * dictionary.
     *
     * The call target of the method that the lookup resolved to must be stable as well. For
     * lookup failures and objects as methods, this is the fallback method that is called instead.
     *
     * @param selector the selector, or {@code null} if unknown
     */
    static Assumption[] createAssumptions(final ClassObject startClass, final Object lookupResult, final NativeObject selector, final DispatchTarget target) {
        final SqueakImageContext image = startClass.getImage();
        final ArrayList<Assumption> list = new ArrayList<>();
        if (selector != null) {
            list.add(image.getSelectorLookupStable(selector));
        } else {
            list.add(image.getAnySelectorLookupStable());
        }
        final ClassObject targetClass;
        if (lookupResult instanceof final CompiledCodeObject method) {
            assert method.isCompiledMethod();
            targetClass = method.getMethodClassSlow();
        } else {
            /* DNU or OAM: depends on all superclasses and on the lookups of the fallbacks. */
            targetClass = null;
            list.add(image.getSelectorLookupStable(image.doesNotUnderstand));
            list.add(image.getSelectorLookupStable(image.cannotInterpretSelector));
            if (lookupResult != null) {
                list.add(image.getSelectorLookupStable(image.runWithInSelector));
            }
        }
        if (target.method() != null) {
            list.add(target.method().getCallTargetStable());
        }
        // TODO: the receiverClass can be an outdated version of methodClass. In this case, the
        // assumptions of the entire class hierarchy are returned. Maybe this can/should be avoided.
        ClassObject currentClass = startClass;
        while (currentClass != null) {
            list.add(currentClass.getClassHierarchyAndMethodDictStable());
            if (currentClass == targetClass) {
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
