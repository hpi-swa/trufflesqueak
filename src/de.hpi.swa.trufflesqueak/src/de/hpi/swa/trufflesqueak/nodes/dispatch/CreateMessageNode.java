/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;

@GenerateInline(false)
abstract class CreateMessageNode extends AbstractNode {
    /**
     * Creates the {@code Message} for a failed lookup. For nested {@code cannotInterpret:}
     * failures, each further lookup class wraps the previous message in a {@code cannotInterpret:}
     * message (see {@link ClassObject#resolveDispatchFailure}).
     */
    @ExplodeLoop
    public final PointersObject executeExploded(final NativeObject selector, final ClassObject[] lookupClasses, final Object[] arguments) {
        CompilerAsserts.partialEvaluationConstant(lookupClasses.length);
        PointersObject message = execute(selector, lookupClasses[0], arguments);
        if (lookupClasses.length > 1) {
            final NativeObject ciSelector = getContext().cannotInterpretSelector;
            for (int i = 1; i < lookupClasses.length; i++) {
                // Each nested Message needs its own arguments array.
                message = execute(ciSelector, lookupClasses[i], new Object[]{message}); // NOPMD
            }
        }
        return message;
    }

    protected abstract PointersObject execute(NativeObject selector, ClassObject lookupClass, Object[] arguments);

    @Specialization
    protected static final PointersObject doCreate(final NativeObject selector, final ClassObject lookupClass, final Object[] arguments,
                    @Bind final Node node,
                    @Cached final AbstractPointersObjectWriteNode writeNode) {
        return getContext(node).newMessage(writeNode, selector, lookupClass, arguments);
    }
}
