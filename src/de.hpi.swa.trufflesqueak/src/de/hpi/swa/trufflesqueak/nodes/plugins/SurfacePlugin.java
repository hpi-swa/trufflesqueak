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
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.ffi.ThreadedFFI;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.VarHandleUtils;

/**
 * Manual surfaces: forms whose pixels live in native memory at an address that is controlled by
 * the image (see sqSurface.c). A form refers to a surface through an identifier in its bits
 * slot, and BitBlt reads from and writes to the memory of the surface. Pharo uses this to draw
 * into SDL textures.
 */
public final class SurfacePlugin extends AbstractPrimitiveFactoryHolder {

    /**
     * A surface is either a manual surface, whose format and memory are set by the image, or a
     * surface that was registered with functions that answer its format and lock its memory (see
     * sqSurfaceDispatch in SurfacePlugin.h). Pharo registers Cairo surfaces this way, with callbacks
     * as functions.
     */
    public static final class Surface {
        private static final int WIDTH = 0;
        private static final int HEIGHT = 1;
        private static final int DEPTH = 2;
        private static final int IS_MSB = 3;
        private static final int PITCH = 4;

        private int width;
        private int height;
        private int rowPitch;
        private int depth;
        private boolean isMSB;
        private long pointer;

        private final boolean hasFunctions;
        private final long handle;
        private final long getSurfaceFormatFunction;
        private final long lockSurfaceFunction;
        private final long unlockSurfaceFunction;

        private Surface(final int width, final int height, final int rowPitch, final int depth, final boolean isMSB) {
            this.width = width;
            this.height = height;
            this.rowPitch = rowPitch;
            this.depth = depth;
            this.isMSB = isMSB;
            hasFunctions = false;
            handle = getSurfaceFormatFunction = lockSurfaceFunction = unlockSurfaceFunction = 0;
        }

        private Surface(final long handle, final long getSurfaceFormatFunction, final long lockSurfaceFunction, final long unlockSurfaceFunction) {
            hasFunctions = true;
            this.handle = handle;
            this.getSurfaceFormatFunction = getSurfaceFormatFunction;
            this.lockSurfaceFunction = lockSurfaceFunction;
            this.unlockSurfaceFunction = unlockSurfaceFunction;
        }

        /** Makes the pixels accessible. Answers false if there are none. */
        @TruffleBoundary
        public boolean lock(final SqueakImageContext image) {
            if (hasFunctions) {
                final int[] format = new int[5];
                pointer = image.getThreadedFFI().lockSurface(getSurfaceFormatFunction, lockSurfaceFunction, handle, format);
                width = format[WIDTH];
                height = format[HEIGHT];
                depth = format[DEPTH];
                isMSB = format[IS_MSB] != 0;
                rowPitch = format[PITCH];
                return pointer != 0 && width >= 0 && height >= 0 && 1 <= depth && depth <= 32 && rowPitch > 0;
            }
            return pointer != 0;
        }

        @TruffleBoundary
        public void unlock(final SqueakImageContext image) {
            if (hasFunctions && unlockSurfaceFunction != 0) {
                image.getThreadedFFI().unlockSurface(unlockSurfaceFunction, handle, 0, 0, 0, 0);
            }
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
        private final ArrayList<Surface> surfaces = new ArrayList<>();

        @TruffleBoundary
        private long register(final Surface surface) {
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
        public Surface getOrNull(final long surfaceID) {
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
            return image.getSurfaces().register(new Surface((int) width, (int) height, (int) rowPitch, (int) depth, isMSB));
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
            final Surface surface = image.getSurfaces().getOrNull(surfaceID);
            if (surface == null) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            surface.pointer = pointer;
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveRegisterSurface")
    protected abstract static class PrimRegisterSurfaceNode extends AbstractPrimitiveNode implements Primitive3WithFallback {
        /* The offsets of the functions in sqSurfaceDispatch, after the major and minor version. */
        private static final int GET_SURFACE_FORMAT_OFFSET = 8;
        private static final int LOCK_SURFACE_OFFSET = 16;
        private static final int UNLOCK_SURFACE_OFFSET = 24;

        @Specialization(guards = {"surfaceIDHolder.isByteType()", "surfaceIDHolder.getByteLength() >= 4"})
        @TruffleBoundary
        protected static final boolean doRegister(@SuppressWarnings("unused") final Object receiver, final NativeObject surfaceHandle, final NativeObject dispatch, final NativeObject surfaceIDHolder,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            final long dispatchAddress = ffi.readAddressOrFail(dispatch);
            if (dispatchAddress == 0) {
                return BooleanObject.FALSE;
            }
            final Surface surface = new Surface(ffi.readAddressOrFail(surfaceHandle), ThreadedFFI.readNativeLong(dispatchAddress + GET_SURFACE_FORMAT_OFFSET),
                            ThreadedFFI.readNativeLong(dispatchAddress + LOCK_SURFACE_OFFSET), ThreadedFFI.readNativeLong(dispatchAddress + UNLOCK_SURFACE_OFFSET));
            VarHandleUtils.putIntIntoBytes(surfaceIDHolder.getByteStorage(), 0, (int) image.getSurfaces().register(surface));
            return BooleanObject.TRUE;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveUnregisterSurface")
    protected abstract static class PrimUnregisterSurfaceNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected static final boolean doUnregister(@SuppressWarnings("unused") final Object receiver, final long surfaceID,
                        @Bind final SqueakImageContext image) {
            return BooleanObject.wrap(image.getSurfaces().unregister(surfaceID));
        }
    }
}
