/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model.layout;

import java.io.Serial;

import org.graalvm.collections.EconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.SlowPathException;
import com.oracle.truffle.api.profiles.BranchProfile;
import com.oracle.truffle.api.profiles.IntValueProfile;

import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public abstract class SlotLocation {
    public static final int NUM_PRIMITIVE_INLINE_LOCATIONS = 2;
    /** Limited by the number of bits in {@link AbstractPointersObject#primitiveUsedMap}. */
    public static final int NUM_PRIMITIVE_LOCATIONS = Integer.SIZE;
    public static final int NUM_OBJECT_INLINE_LOCATIONS = 3;

    @CompilationFinal(dimensions = 1) private static final long[] PRIMITIVE_ADDRESSES = new long[NUM_PRIMITIVE_INLINE_LOCATIONS];
    @CompilationFinal(dimensions = 1) private static final long[] OBJECT_ADDRESSES = new long[NUM_OBJECT_INLINE_LOCATIONS];

    public static final UninitializedSlotLocation UNINITIALIZED_LOCATION = new UninitializedSlotLocation();
    private static final PrimitiveLocation[][] PRIMITIVE_LOCATIONS = new PrimitiveLocation[PrimitiveKind.values().length][NUM_PRIMITIVE_LOCATIONS];
    public static final EconomicMap<Integer, SlotLocation> OBJECT_LOCATIONS = EconomicMap.create();

    /**
     * Initializes slot locations. Slot locations use Unsafe to read inline fields of
     * {@link AbstractPointersObject}. Delaying their initialization allows SubstrateVM to intercept
     * Unsafe access in order to recalculate field offsets/addresses.
     */
    public static void initialize() {
        if (PRIMITIVE_ADDRESSES[0] != 0) {
            return; /* Already initialized */
        }

        PRIMITIVE_ADDRESSES[0] = AbstractPointersObject.PRIMITIVE_0_ADDRESS;
        PRIMITIVE_ADDRESSES[1] = AbstractPointersObject.PRIMITIVE_1_ADDRESS;

        for (final PrimitiveKind kind : PrimitiveKind.values()) {
            for (int i = 0; i < NUM_PRIMITIVE_LOCATIONS; i++) {
                PRIMITIVE_LOCATIONS[kind.ordinal()][i] = new PrimitiveLocation(kind, i);
            }
        }

        OBJECT_ADDRESSES[0] = AbstractPointersObject.OBJECT_0_ADDRESS;
        OBJECT_ADDRESSES[1] = AbstractPointersObject.OBJECT_1_ADDRESS;
        OBJECT_ADDRESSES[2] = AbstractPointersObject.OBJECT_2_ADDRESS;
        for (int i = 0; i < NUM_OBJECT_INLINE_LOCATIONS; i++) {
            OBJECT_LOCATIONS.put(i, new ObjectInlineSlotLocation(i));
        }
    }

    public static PrimitiveLocation getPrimitiveLocation(final PrimitiveKind kind, final int fieldIndex) {
        return PRIMITIVE_LOCATIONS[kind.ordinal()][fieldIndex];
    }

    public static SlotLocation getObjectLocation(final int index) {
        SlotLocation location = OBJECT_LOCATIONS.get(index);
        if (location == null) {
            location = new ObjectExtensionSlotLocation(index);
            OBJECT_LOCATIONS.put(index, location);
        }
        return location;
    }

    public static final class IllegalWriteException extends SlowPathException {
        @Serial private static final long serialVersionUID = 1L;
        private static final IllegalWriteException SINGLETON = new IllegalWriteException();

        private IllegalWriteException() {
        }
    }

    private static void transferToInterpreterAndThrowIllegalWriteException() throws IllegalWriteException {
        CompilerDirectives.transferToInterpreter();
        throw IllegalWriteException.SINGLETON;
    }

    public abstract Object read(AbstractPointersObject obj);

    /**
     * Read for megamorphic accesses. Object slots are by far the most common case and are read
     * without a call. A boundary call would kill all memory locations in compiled code.
     */
    public final Object readMegamorphic(final AbstractPointersObject obj) {
        if (this instanceof final ObjectInlineSlotLocation location) {
            return location.read(obj);
        } else if (this instanceof final ObjectExtensionSlotLocation location) {
            return location.read(obj);
        } else {
            return readBoundary(obj);
        }
    }

    @TruffleBoundary
    private Object readBoundary(final AbstractPointersObject obj) {
        return read(obj);
    }

    /** Write for megamorphic accesses, see {@link #readMegamorphic(AbstractPointersObject)}. */
    public final void writeMegamorphic(final AbstractPointersObject obj, final Object value) throws IllegalWriteException {
        if (this instanceof final ObjectInlineSlotLocation location) {
            location.write(obj, value);
        } else if (this instanceof final ObjectExtensionSlotLocation location) {
            location.write(obj, value);
        } else {
            writeBoundary(obj, value);
        }
    }

    @TruffleBoundary
    private void writeBoundary(final AbstractPointersObject obj, final Object value) throws IllegalWriteException {
        write(obj, value);
    }

    public abstract void write(AbstractPointersObject obj, Object value) throws IllegalWriteException;

    public final void writeMustSucceed(final AbstractPointersObject obj, final Object value) {
        try {
            write(obj, value);
        } catch (final IllegalWriteException e) {
            CompilerDirectives.transferToInterpreter();
            LogUtils.MAIN.warning(e.toString());
        }
    }

    public abstract boolean canStore(Object value);

    public abstract boolean isSet(AbstractPointersObject object);

    public abstract void unset(AbstractPointersObject object);

    public boolean isUninitialized() {
        return false;
    }

    public boolean isPrimitive() {
        return false;
    }

    public boolean isGeneric() {
        return false;
    }

    public boolean isExtension() {
        return false;
    }

    protected int getFieldIndex() {
        return -1;
    }

    public abstract static class AbstractSlotLocationAccessorNode extends Node {
        public static final AbstractSlotLocationAccessorNode create(final SlotLocation location, final boolean isReading) {
            if (location.isPrimitive()) {
                return new PrimitiveSlotLocationAccessorNode((PrimitiveLocation) location, isReading);
            } else if (location.isUninitialized()) {
                return new UninitializedSlotLocationAccessorNode((UninitializedSlotLocation) location);
            } else {
                return new GenericSlotLocationAccessorNode((GenericLocation) location);
            }
        }

        public abstract Object executeRead(AbstractPointersObject object);

        public abstract void executeWrite(AbstractPointersObject object, Object value) throws IllegalWriteException;

        public abstract boolean canStore(Object value);
    }

    private static final class GenericSlotLocationAccessorNode extends AbstractSlotLocationAccessorNode {
        private final GenericLocation location;

        private GenericSlotLocationAccessorNode(final GenericLocation location) {
            this.location = location;
        }

        @Override
        public Object executeRead(final AbstractPointersObject object) {
            return location.read(object);
        }

        @Override
        public void executeWrite(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            location.write(object, value);
        }

        @Override
        public boolean canStore(final Object value) {
            return location.canStore(value);
        }
    }

    private static final class UninitializedSlotLocationAccessorNode extends AbstractSlotLocationAccessorNode {
        private final UninitializedSlotLocation location;

        private UninitializedSlotLocationAccessorNode(final UninitializedSlotLocation location) {
            this.location = location;
        }

        @Override
        public Object executeRead(final AbstractPointersObject object) {
            return location.read(object);
        }

        @Override
        public void executeWrite(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            location.write(object, value);
        }

        @Override
        public boolean canStore(final Object value) {
            return location.canStore(value);
        }
    }

    private static final class PrimitiveSlotLocationAccessorNode extends AbstractSlotLocationAccessorNode {
        private final PrimitiveLocation location;
        private final BranchProfile nilProfile;
        private final IntValueProfile primitiveUsedMapProfile = IntValueProfile.createIdentityProfile();

        private PrimitiveSlotLocationAccessorNode(final PrimitiveLocation location, final boolean isReading) {
            this.location = location;
            nilProfile = isReading ? BranchProfile.create() : null;
        }

        @Override
        public Object executeRead(final AbstractPointersObject object) {
            return location.readProfiled(object, primitiveUsedMapProfile, nilProfile);
        }

        @Override
        public void executeWrite(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            location.writeProfiled(object, value, primitiveUsedMapProfile);
        }

        @Override
        public boolean canStore(final Object value) {
            return location.canStore(value);
        }
    }

    private static final class UninitializedSlotLocation extends SlotLocation {
        @Override
        public Object read(final AbstractPointersObject obj) {
            return NilObject.SINGLETON;
        }

        @Override
        public void write(final AbstractPointersObject obj, final Object value) throws IllegalWriteException {
            if (value != NilObject.SINGLETON) {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public boolean isUninitialized() {
            return true;
        }

        @Override
        public boolean isSet(final AbstractPointersObject obj) {
            return false;
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            // Nothing to do.
        }

        @Override
        public boolean canStore(final Object value) {
            return value == NilObject.SINGLETON;
        }
    }

    public enum PrimitiveKind {
        BOOL,
        CHAR,
        LONG,
        DOUBLE;

        public static PrimitiveKind of(final Object value) {
            return switch (value) {
                case Boolean _ -> BOOL;
                case Character _ -> CHAR;
                case Long _ -> LONG;
                case Double _ -> DOUBLE;
                case null, default -> null;
            };
        }
    }

    /**
     * A primitive value stored in one of the {@code long} fields of an
     * {@link AbstractPointersObject} or in one element of its primitive extension. Whether the
     * location is set is tracked in {@link AbstractPointersObject#primitiveUsedMap}.
     */
    public static final class PrimitiveLocation extends SlotLocation {
        private final PrimitiveKind kind;
        private final int fieldIndex;
        private final int usedMask;
        /** Field offset for inline locations, array offset for extension locations. */
        private final long offset;

        private PrimitiveLocation(final PrimitiveKind kind, final int fieldIndex) {
            this.kind = kind;
            this.fieldIndex = fieldIndex;
            usedMask = getPrimitiveUsedMask(fieldIndex);
            offset = isExtension() ? UnsafeUtils.toLongsOffset(fieldIndex - NUM_PRIMITIVE_INLINE_LOCATIONS) : PRIMITIVE_ADDRESSES[fieldIndex];
        }

        public PrimitiveKind getKind() {
            return kind;
        }

        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if ((primitiveUsedMapProfile.profile(getPrimitiveUsedMap(object)) & usedMask) != 0) {
                return readValue(object);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            return isSet(object) ? readValue(object) : NilObject.SINGLETON;
        }

        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                final int usedMap = primitiveUsedMapProfile.profile(getPrimitiveUsedMap(object));
                /* Skip the store if the slot is already marked (constant-folds if the map is profiled). */
                if ((usedMap & usedMask) == 0) {
                    putPrimitiveUsedMap(object, usedMap | usedMask);
                }
                writeValue(object, value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                putPrimitiveUsedMap(object, getPrimitiveUsedMap(object) | usedMask);
                writeValue(object, value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        /*
         * Always access the whole word: the fields and the extension are declared as longs, and
         * Graal only turns Unsafe accesses into field and array accesses (which it can then
         * read-eliminate and virtualize) if the access kind matches the declared kind.
         */
        private Object readValue(final AbstractPointersObject object) {
            final long word = isExtension() ? UnsafeUtils.getLongOffset(object.primitiveExtension, offset) : UnsafeUtils.getLongAt(object, offset);
            return switch (kind) {
                case BOOL -> word != 0;
                case CHAR -> (char) word;
                case LONG -> word;
                case DOUBLE -> Double.longBitsToDouble(word);
            };
        }

        private void writeValue(final AbstractPointersObject object, final Object value) {
            final long word = switch (kind) {
                case BOOL -> (boolean) value ? 1L : 0L;
                case CHAR -> (char) value;
                case LONG -> (long) value;
                case DOUBLE -> Double.doubleToRawLongBits((double) value);
            };
            if (isExtension()) {
                UnsafeUtils.putLongOffset(object.primitiveExtension, offset, word);
            } else {
                UnsafeUtils.putLongAt(object, offset, word);
            }
        }

        @Override
        public boolean canStore(final Object value) {
            return switch (kind) {
                case BOOL -> value instanceof Boolean;
                case CHAR -> value instanceof Character;
                case LONG -> value instanceof Long;
                case DOUBLE -> value instanceof Double;
            };
        }

        @Override
        public boolean isSet(final AbstractPointersObject object) {
            return (getPrimitiveUsedMap(object) & usedMask) != 0;
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            putPrimitiveUsedMap(object, getPrimitiveUsedMap(object) & ~usedMask);
            if (!isExtension()) {
                UnsafeUtils.putLongAt(object, offset, 0L);
            } else if (object.primitiveExtension != null) {
                object.primitiveExtension[fieldIndex - NUM_PRIMITIVE_INLINE_LOCATIONS] = 0L;
            }
        }

        @Override
        public boolean isPrimitive() {
            return true;
        }

        @Override
        public boolean isExtension() {
            return fieldIndex >= NUM_PRIMITIVE_INLINE_LOCATIONS;
        }

        @Override
        public int getFieldIndex() {
            return fieldIndex;
        }
    }

    private abstract static class GenericLocation extends SlotLocation {
        @Override
        public final boolean isGeneric() {
            return true;
        }

        @Override
        public final boolean canStore(final Object value) {
            return true;
        }

        @Override
        public final void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            writeMustSucceed(object, NilObject.SINGLETON);
        }
    }

    private static int getPrimitiveUsedMask(final int index) {
        assert 0 <= index && index < Integer.SIZE;
        return 1 << index;
    }

    private static int getPrimitiveUsedMap(final AbstractPointersObject object) {
        return UnsafeUtils.getIntAt(object, AbstractPointersObject.PRIMITIVE_USED_MAP_ADDRESS);
    }

    private static void putPrimitiveUsedMap(final AbstractPointersObject object, final int value) {
        UnsafeUtils.putIntAt(object, AbstractPointersObject.PRIMITIVE_USED_MAP_ADDRESS, value);
    }

    private static final class ObjectInlineSlotLocation extends GenericLocation {
        private final long address;

        private ObjectInlineSlotLocation(final int index) {
            address = OBJECT_ADDRESSES[index];
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            return UnsafeUtils.getObjectAt(object, address);
        }

        @Override
        public boolean isSet(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            assert UnsafeUtils.getObjectAt(object, address) != null : "Unexpected null value (initialized with nil)";
            return true;
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) {
            UnsafeUtils.putObjectAt(object, address, value);
        }

        @Override
        public int getFieldIndex() {
            return ArrayUtils.indexOf(OBJECT_ADDRESSES, address);
        }
    }

    private static final class ObjectExtensionSlotLocation extends GenericLocation {
        private final long offset;

        private ObjectExtensionSlotLocation(final int index) {
            offset = UnsafeUtils.toObjectsOffset(index - NUM_OBJECT_INLINE_LOCATIONS);
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            return UnsafeUtils.getObjectOffset(object.objectExtension, offset);
        }

        @Override
        public boolean isSet(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            assert object.objectExtension == null || UnsafeUtils.getObjectOffset(object.objectExtension, offset) != null : "Unexpected null value (initialized with nil)";
            return object.objectExtension != null;
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) {
            UnsafeUtils.putObjectOffset(object.objectExtension, offset, value);
        }

        @Override
        public boolean isExtension() {
            return true;
        }

        @Override
        public int getFieldIndex() {
            return SlotLocation.NUM_OBJECT_INLINE_LOCATIONS + (int) UnsafeUtils.fromObjectsOffset(offset);
        }
    }
}
