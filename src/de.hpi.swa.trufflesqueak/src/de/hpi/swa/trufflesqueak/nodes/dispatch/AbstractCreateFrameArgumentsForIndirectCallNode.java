/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

public abstract class AbstractCreateFrameArgumentsForIndirectCallNode extends AbstractNode {
    /** Creates the frame arguments for calling the fallback method of a failed lookup. */
    protected static final Object[] newMessage(final Node node,
                    final VirtualFrame senderFrame, final Object receiver, final Object[] arguments,
                    final NativeObject selector, final DispatchFailureResult result,
                    final SqueakImageContext image,
                    final InlinedConditionProfile isNestedProfile,
                    final AbstractPointersObjectWriteNode writeNode) {
        final ClassObject[] lookupClasses = result.lookupClasses();
        PointersObject message = image.newMessage(writeNode, selector, lookupClasses[0], arguments);
        if (isNestedProfile.profile(node, lookupClasses.length > 1)) {
            message = wrapNestedMessages(image, writeNode, message, lookupClasses);
        }
        return FrameAccess.newMessageFallbackWith(senderFrame, receiver, message);
    }

    @TruffleBoundary
    private static PointersObject wrapNestedMessages(final SqueakImageContext image,
                    final AbstractPointersObjectWriteNode writeNode, final PointersObject message, final ClassObject[] lookupClasses) {
        final NativeObject ciSelector = image.cannotInterpretSelector;
        PointersObject wrapped = message;
        for (int i = 1; i < lookupClasses.length; i++) {
            // Each nested Message needs its own arguments array.
            wrapped = image.newMessage(writeNode, ciSelector, lookupClasses[i], new Object[]{wrapped}); // NOPMD
        }
        return wrapped;
    }
}
