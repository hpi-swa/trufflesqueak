/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins;

import java.util.ArrayList;
import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.ffi.ThreadedFFI;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

/**
 * Manual surfaces: forms whose pixels live in native memory at an address that is controlled by
 * the image (see sqManualSurface.c). A form refers to a surface through an identifier in its bits
 * slot, and BitBlt reads from and writes to the memory of the surface. Pharo uses this to draw
 * into SDL textures.
 */
public final class SurfacePlugin extends AbstractPrimitiveFactoryHolder {

    /** A surface that is managed by the image. */
    public static final class ManualSurface {
        private final int width;
        private final int height;
        private final int rowPitch;
        private final int depth;
        private final boolean isMSB;
        private long pointer;

        private ManualSurface(final int width, final int height, final int rowPitch, final int depth, final boolean isMSB) {
            this.width = width;
            this.height = height;
            this.rowPitch = rowPitch;
            this.depth = depth;
            this.isMSB = isMSB;
        }

        public int getWidth() {
            return width;
        }

        public int getHeight() {
            return height;
        }

        public int getRowPitch() {
            return rowPitch;
        }

        public int getDepth() {
            return depth;
        }

        public boolean isMSB() {
            return isMSB;
        }

        /** The address of the pixels, zero if there are none. */
        public long getPointer() {
            return pointer;
        }
    }

    /** The surfaces of an image, indexed by their identifiers. */
    public static final class Surfaces {
        private final ArrayList<ManualSurface> surfaces = new ArrayList<>();

        @TruffleBoundary
        private long register(final ManualSurface surface) {
            for (int i = 0; i < surfaces.size(); i++) {
                if (surfaces.get(i) == null) {
                    surfaces.set(i, surface);
                    return i;
                }
            }
            surfaces.add(surface);
            return surfaces.size() - 1;
        }

        @TruffleBoundary
        public ManualSurface getOrNull(final long surfaceID) {
            return 0 <= surfaceID && surfaceID < surfaces.size() ? surfaces.get((int) surfaceID) : null;
        }

        @TruffleBoundary
        private boolean unregister(final long surfaceID) {
            if (getOrNull(surfaceID) == null) {
                return false;
            }
            surfaces.set((int) surfaceID, null);
            return true;
        }
    }

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return SurfacePluginFactory.getFactories();
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveCreateManualSurface")
    protected abstract static class PrimCreateManualSurfaceNode extends AbstractPrimitiveNode implements Primitive5WithFallback {
        @Specialization(guards = "isValid(width, height, rowPitch, depth)")
        protected static final long doCreate(@SuppressWarnings("unused") final Object receiver, final long width, final long height, final long rowPitch, final long depth, final boolean isMSB,
                        @Bind final SqueakImageContext image) {
            return image.getSurfaces().register(new ManualSurface((int) width, (int) height, (int) rowPitch, (int) depth, isMSB));
        }

        protected static final boolean isValid(final long width, final long height, final long rowPitch, final long depth) {
            return 0 <= width && width <= Integer.MAX_VALUE && 0 <= height && height <= Integer.MAX_VALUE && 1 <= depth && depth <= 32 && width * depth / 8 <= rowPitch &&
                            rowPitch <= Integer.MAX_VALUE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDestroyManualSurface")
    protected abstract static class PrimDestroyManualSurfaceNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected static final Object doDestroy(final Object receiver, final long surfaceID,
                        @Bind final SqueakImageContext image) {
            if (!image.getSurfaces().unregister(surfaceID)) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSetManualSurfacePointer")
    protected abstract static class PrimSetManualSurfacePointerNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization
        protected static final Object doSet(final Object receiver, final long surfaceID, final long pointer,
                        @Bind final SqueakImageContext image) {
            return setPointer(image, receiver, surfaceID, pointer);
        }

        /* Addresses above the range of SmallIntegers. */
        @Specialization(guards = {"image.isLargeInteger(pointer)", "pointer.getByteLength() <= 8"})
        @TruffleBoundary
        protected static final Object doSetLarge(final Object receiver, final long surfaceID, final NativeObject pointer,
                        @Bind final SqueakImageContext image) {
            final byte[] bytes = new byte[Long.BYTES];
            System.arraycopy(pointer.getByteStorage(), 0, bytes, 0, pointer.getByteLength());
            return setPointer(image, receiver, surfaceID, ThreadedFFI.readAddress(bytes));
        }

        private static Object setPointer(final SqueakImageContext image, final Object receiver, final long surfaceID, final long pointer) {
            final ManualSurface surface = image.getSurfaces().getOrNull(surfaceID);
            if (surface == null) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            surface.pointer = pointer;
            return receiver;
        }
    }
}
