/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;

@GenerateInline(false)
abstract class CreateMessageNode extends AbstractNode {
    /**
     * @param lookupClassOrNull the class in which the lookup started if it is not the class of the
     *            receiver (super sends), otherwise {@code null}
     */
    public abstract PointersObject execute(NativeObject selector, ClassObject lookupClassOrNull, Object receiver, Object[] arguments);

    @Specialization(guards = "lookupClassOrNull == null")
    protected static final PointersObject doCreate(final NativeObject selector, @SuppressWarnings("unused") final ClassObject lookupClassOrNull, final Object receiver, final Object[] arguments,
                    @Bind final Node node,
                    @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode,
                    @Cached(inline = true) final SqueakObjectClassNode classNode) {
        final ClassObject receiverClass = classNode.executeLookup(node, receiver);
        return getContext(node).newMessage(writeNode, selector, receiverClass, arguments);
    }

    @Specialization(guards = "lookupClassOrNull != null")
    protected static final PointersObject doCreateWithLookupClass(final NativeObject selector, final ClassObject lookupClassOrNull, @SuppressWarnings("unused") final Object receiver,
                    final Object[] arguments,
                    @Bind final Node node,
                    @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode) {
        return getContext(node).newMessage(writeNode, selector, lookupClassOrNull, arguments);
    }
}
