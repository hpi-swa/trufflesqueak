/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.RootNode;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.interop.JavaObjectWrapper;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.LogUtils;

public final class TruffleSqueakPlugin extends AbstractPrimitiveFactoryHolder {

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return TruffleSqueakPluginFactory.getFactories();
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "debugPrint")
    protected abstract static class PrimPrintArgsNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        protected static final Object printArgs(final Object receiver, final Object value) {
            if (LogUtils.DEBUG.isLoggable(Level.INFO)) {
                debugPrint(value);
            }
            return receiver;
        }

        @TruffleBoundary
        private static void debugPrint(final Object value) {
            if (value instanceof final NativeObject o && o.isByteType()) {
                LogUtils.DEBUG.info(o.asStringFromUtf8Unsafe());
            } else {
                LogUtils.DEBUG.info(String.valueOf(value));
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetTruffleRuntime")
    protected abstract static class PrimGetTruffleRuntimeNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver) {
            return JavaObjectWrapper.wrap(Truffle.getRuntime());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetVMObject")
    protected abstract static class PrimGetVMObjectNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver, final Object target) {
            return JavaObjectWrapper.wrap(target);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveVMObjectToHostObject")
    protected abstract static class PrimVMObjectToHostObjectNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final Object doGet(@SuppressWarnings("unused") final Object receiver, final JavaObjectWrapper target) {
            return getContext().env.asGuestValue(target.unwrap());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetDirectCallNodes")
    protected abstract static class PrimGetDirectCallNodesNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @CompilerDirectives.TruffleBoundary
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver, final JavaObjectWrapper target) {
            final Object wrappedObject = target.unwrap();
            if (wrappedObject instanceof final RootNode rootNode) {
                final List<DirectCallNode> callNodes = new ArrayList<>();
                rootNode.accept(node -> {
                    if (node instanceof final DirectCallNode dcn) {
                        callNodes.add(dcn);
                    } else if (node instanceof AbstractInterpreterNode ain) {
                        ain.visitDataNodes(dataNode -> {
                            if (dataNode instanceof DirectCallNode dcn) {
                                callNodes.add(dcn);
                            }
                            return true;
                        });
                    }
                    return true;
                });
                return JavaObjectWrapper.wrap(callNodes.toArray(new DirectCallNode[0]));
            } else {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }
}
