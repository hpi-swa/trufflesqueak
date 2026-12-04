/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.image.SqueakImageConstants;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.shared.SqueakLanguageConfig;
import de.hpi.swa.trufflesqueak.io.SqueakDisplay;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

public final class NullPlugin extends AbstractPrimitiveFactoryHolder {
    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveScreenScaleFactor")
    protected abstract static class PrimScreenScaleFactorNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final double doGet(@SuppressWarnings("unused") final Object receiver) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                return display.getDisplayScale();
            } else {
                return 1.0d;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveHighResClock")
    protected abstract static class PrimHighResClockNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final long doGet(@SuppressWarnings("unused") final Object receiver) {
            return System.nanoTime();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveMultipleBytecodeSetsActive")
    protected abstract static class PrimMultipleBytecodeSetsActive0Node extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final boolean doGet(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.wrap((getContext().imageFormat & SqueakImageConstants.MULTIPLE_BYTECODE_SETS_BITMASK) != 0);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveMultipleBytecodeSetsActive")
    protected abstract static class PrimMultipleBytecodeSetsActive1Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final boolean doSet(@SuppressWarnings("unused") final Object receiver, final boolean value) {
            final int imageFormat = getContext().imageFormat;
            getContext().imageFormat = value ? imageFormat | SqueakImageConstants.MULTIPLE_BYTECODE_SETS_BITMASK : imageFormat & ~SqueakImageConstants.MULTIPLE_BYTECODE_SETS_BITMASK;
            return value;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveUtcWithOffset")
    protected abstract static class PrimUtcWithOffset1Node extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final ArrayObject doUTC(@SuppressWarnings("unused") final Object receiver) {
            return getContext().asArrayOfLongs(getUTCMicroseconds(), getOffsetFromGTMInSeconds());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveUtcWithOffset")
    protected abstract static class PrimUtcWithOffset2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "objectWithTwoSlots.size() == 2")
        protected static final PointersObject doUTC(@SuppressWarnings("unused") final Object receiver, final PointersObject objectWithTwoSlots,
                        @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(objectWithTwoSlots, 0, getUTCMicroseconds());
            writeNode.execute(objectWithTwoSlots, 1, getOffsetFromGTMInSeconds());
            return objectWithTwoSlots;
        }

        @Specialization(guards = "sizeNode.execute(node, arrayWithTwoSlots) == 2", limit = "1")
        protected static final ArrayObject doUTC(@SuppressWarnings("unused") final Object receiver, final ArrayObject arrayWithTwoSlots,
                        @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final ArrayObjectSizeNode sizeNode,
                        @Cached(inline = true) final ArrayObjectWriteNode writeNode) {
            writeNode.execute(node, arrayWithTwoSlots, 0, getUTCMicroseconds());
            writeNode.execute(node, arrayWithTwoSlots, 1, getOffsetFromGTMInSeconds());
            return arrayWithTwoSlots;
        }
    }

    private static long getUTCMicroseconds() {
        return MiscUtils.currentTimeMicros();
    }

    @TruffleBoundary
    private static long getOffsetFromGTMInSeconds() {
        return ZonedDateTime.now().getOffset().getTotalSeconds();
    }

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return NullPluginFactory.getFactories();
    }

    /*
     * Primitives of the Pharo VM.
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetCurrentWorkingDirectory")
    protected abstract static class PrimGetCurrentWorkingDirectoryNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        @TruffleBoundary
        protected static final NativeObject doGet(@SuppressWarnings("unused") final Object receiver, @SuppressWarnings("unused") final Object buffer,
                        @Bind final SqueakImageContext image) {
            return image.asByteString(image.env.getCurrentWorkingDirectory().getPath().getBytes(StandardCharsets.UTF_8));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetenv")
    protected abstract static class PrimGetenvNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "name.isByteType()")
        @TruffleBoundary
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver, final NativeObject name,
                        @Bind final SqueakImageContext image) {
            final String variableName = new String(name.getByteStorage(), StandardCharsets.UTF_8);
            /* Ask the C library if possible, so that changes made through setenv() are visible. */
            String value = image.getThreadedFFI().getenvOrNull(variableName);
            if (value == null) {
                value = image.env.getEnvironment().get(variableName);
            }
            return value == null ? NilObject.SINGLETON : image.asByteString(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = {"primitiveInterpreterSourceVersion", "primitivePlatformSourceVersion"})
    protected abstract static class PrimSourceVersionNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        @TruffleBoundary
        protected static final NativeObject doGet(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.asByteString(SqueakLanguageConfig.IMPLEMENTATION_NAME + " " + SqueakLanguageConfig.VERSION);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveImageFormatVersion")
    protected abstract static class PrimImageFormatVersionNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doGet(@SuppressWarnings("unused") final Object receiver) {
            return getContext().imageFormat;
        }
    }
}
