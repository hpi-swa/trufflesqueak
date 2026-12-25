/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

/**
 * Calls the fallback method ({@code doesNotUnderstand:}, {@code cannotInterpret:}, or the arity-3
 * DNU shortcut) on an object used as a method that does not understand {@code run:with:in:}.
 */
@GenerateInline(false)
public abstract class DispatchObjectAsMethodFallbackNode extends AbstractCreateFrameArgumentsForIndirectCallNode {
    public abstract Object execute(VirtualFrame frame, NativeObject selector, Object receiver, Object[] arguments, Object targetObject);

    @Specialization
    protected static final Object doFallback(final VirtualFrame frame, final NativeObject selector, final Object receiver, final Object[] arguments, final Object targetObject,
                    @Bind final Node node,
                    @Bind final SqueakImageContext image,
                    @Cached(inline = true) final SqueakObjectClassNode classNode,
                    @Cached final InlinedConditionProfile isShortcutProfile,
                    @Cached final InlinedConditionProfile isNestedProfile,
                    @Cached final AbstractPointersObjectWriteNode writeNode,
                    @Cached final IndirectCallNode callNode) {
        final ClassObject targetObjectClass = classNode.executeLookup(node, targetObject);
        final DispatchFailureResult result = image.findMethodCacheEntry(targetObjectClass, image.runWithInSelector).getOrCreateDispatchFailureResult(3);
        final Object argumentsArray = image.asArrayOfObjects(arguments);
        final Object[] frameArguments;
        if (isShortcutProfile.profile(node, result.isShortcut())) {
            frameArguments = FrameAccess.newWith(frame, null, targetObject, selector, argumentsArray, receiver, image.runWithInSelector);
        } else {
            final Object[] runWithInArgs = new Object[]{selector, argumentsArray, receiver};
            frameArguments = newMessage(node, frame, targetObject, runWithInArgs, image.runWithInSelector, result, image, isNestedProfile, writeNode);
        }
        return callNode.call(result.fallbackMethod().getCallTarget(), frameArguments);
    }
}
