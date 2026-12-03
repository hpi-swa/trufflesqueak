/*
 * Copyright (c) 2023-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2023-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */

package de.hpi.swa.trufflesqueak.nodes;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.instrumentation.InstrumentableNode.WrapperNode;
import com.oracle.truffle.api.nodes.NodeVisitor;
import com.oracle.truffle.api.nodes.RootNode;

import de.hpi.swa.trufflesqueak.SqueakLanguage;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterInstrumentableNode;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterNode;
import de.hpi.swa.trufflesqueak.nodes.interpreter.InterpreterSistaV1Node;
import de.hpi.swa.trufflesqueak.nodes.interpreter.InterpreterV3PlusClosuresNode;

public abstract class AbstractRootNode extends RootNode {
    @Child protected AbstractInterpreterInstrumentableNode interpreterNode;
    /** See {@link AbstractInterpreterNode#createsClosures()}. */
    protected final boolean createsClosures;

    protected AbstractRootNode(final SqueakImageContext image, final CompiledCodeObject code) {
        super(image.getLanguage(), code.getFrameDescriptor());
        interpreterNode = code.getHasV3PlusClosuresBytecodes() ? new InterpreterV3PlusClosuresNode(image, code) : new InterpreterSistaV1Node(image, code);
        createsClosures = ((AbstractInterpreterNode) interpreterNode).createsClosures();
    }

    protected AbstractRootNode(final AbstractRootNode original) {
        super(original.getLanguage(SqueakLanguage.class), original.getFrameDescriptor());
        interpreterNode = switch (unwrap(original.interpreterNode)) {
            case InterpreterSistaV1Node n -> new InterpreterSistaV1Node(n);
            case InterpreterV3PlusClosuresNode n -> new InterpreterV3PlusClosuresNode(n);
            default -> throw CompilerDirectives.shouldNotReachHere("Unknown node " + original);
        };
        createsClosures = original.createsClosures;
    }

    public final CompiledCodeObject getCode() {
        return interpreterNode.getCodeObject();
    }

    @Override
    public final String getName() {
        return toString();
    }

    @Override
    public final boolean isCloningAllowed() {
        return true;
    }

    @Override
    protected final boolean isCloneUninitializedSupported() {
        return true;
    }

    @Override
    protected final void visitCloneableNodes(final NodeVisitor visitor) {
        super.visitCloneableNodes(visitor);
        if (unwrap(interpreterNode) instanceof final AbstractInterpreterNode n) {
            n.visitDataNodes(visitor);
        }
    }

    /* Instrumentation (e.g., RootTag listeners) can wrap the interpreter node. */
    private static AbstractInterpreterInstrumentableNode unwrap(final AbstractInterpreterInstrumentableNode node) {
        return node instanceof final WrapperNode wrapper ? (AbstractInterpreterInstrumentableNode) wrapper.getDelegateNode() : node;
    }
}
