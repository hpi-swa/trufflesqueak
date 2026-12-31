/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;

@GenerateInline
@GenerateCached(false)
public abstract class ResolveMethodNode extends AbstractNode {

    public abstract Object execute(Node node, int expectedNumArgs, boolean canPrimFail, boolean allowShortcuts, NativeObject selector, ClassObject receiverClass, Object lookupResult);

    @Specialization
    @SuppressWarnings("unused")
    protected static final CompiledCodeObject doMethod(final int expectedNumArgs, final boolean canPrimFail, final boolean allowShortcuts, final NativeObject selector,
                    final ClassObject receiverClass,
                    final CompiledCodeObject method) {
        CompilerAsserts.partialEvaluationConstant(canPrimFail);
        if (method.getNumArgs() != expectedNumArgs) {
            CompilerDirectives.transferToInterpreter();
            if (canPrimFail) {
                throw PrimitiveFailed.BAD_NUMBER_OF_ARGUMENTS;
            } else {
                assert false : "Expected method with " + expectedNumArgs + " arguments, got " + method.getNumArgs();
            }
        }
        return method;
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "!allowShortcuts")
    protected static final DispatchFailureResult doDispatchFailureNoShortcuts(final int expectedNumArgs, final boolean canPrimFail, final boolean allowShortcuts,
                    final NativeObject selector, final ClassObject receiverClass, final MethodCacheEntry failureEntry) {
        return failureEntry.getOrCreateDispatchFailure(receiverClass, selector);
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "allowShortcuts", assumptions = "image.getDNUShortcutsAbsent()")
    protected static final DispatchFailureResult doDispatchFailureWithoutShortcuts(final Node node, final int expectedNumArgs, final boolean canPrimFail,
                    final boolean allowShortcuts, final NativeObject selector, final ClassObject receiverClass, final MethodCacheEntry failureEntry,
                    @Bind final SqueakImageContext image) {
        return failureEntry.getOrCreateDispatchFailure(receiverClass, selector);
    }

    @SuppressWarnings("unused")
    @Specialization(guards = "allowShortcuts", replaces = "doDispatchFailureWithoutShortcuts")
    protected static final DispatchFailureResult doDispatchFailure(final int expectedNumArgs, final boolean canPrimFail, final boolean allowShortcuts,
                    final NativeObject selector, final ClassObject receiverClass, final MethodCacheEntry failureEntry) {
        return failureEntry.getOrCreateDispatchFailure(receiverClass, selector, expectedNumArgs);
    }
}
