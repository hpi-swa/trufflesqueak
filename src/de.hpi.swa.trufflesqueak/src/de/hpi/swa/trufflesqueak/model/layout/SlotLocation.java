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
import com.oracle.truffle.api.dsl.Idempotent;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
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
    public static final int NUM_PRIMITIVE_EXTENSION_LOCATIONS = Integer.SIZE - NUM_PRIMITIVE_INLINE_LOCATIONS;
    public static final int NUM_OBJECT_INLINE_LOCATIONS = 3;

    @CompilationFinal(dimensions = 1) private static final long[] PRIMITIVE_ADDRESSES = new long[NUM_PRIMITIVE_INLINE_LOCATIONS];
    @CompilationFinal(dimensions = 1) private static final long[] OBJECT_ADDRESSES = new long[NUM_OBJECT_INLINE_LOCATIONS];

    public static final UninitializedSlotLocation UNINITIALIZED_LOCATION = new UninitializedSlotLocation();
    public static final SlotLocation[] BOOL_LOCATIONS = new SlotLocation[NUM_PRIMITIVE_INLINE_LOCATIONS + NUM_PRIMITIVE_EXTENSION_LOCATIONS];
    public static final SlotLocation[] CHAR_LOCATIONS = new SlotLocation[NUM_PRIMITIVE_INLINE_LOCATIONS + NUM_PRIMITIVE_EXTENSION_LOCATIONS];
    public static final SlotLocation[] LONG_LOCATIONS = new SlotLocation[NUM_PRIMITIVE_INLINE_LOCATIONS + NUM_PRIMITIVE_EXTENSION_LOCATIONS];
    public static final SlotLocation[] DOUBLE_LOCATIONS = new SlotLocation[NUM_PRIMITIVE_INLINE_LOCATIONS + NUM_PRIMITIVE_EXTENSION_LOCATIONS];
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

        for (int i = 0; i < NUM_PRIMITIVE_INLINE_LOCATIONS; i++) {
            BOOL_LOCATIONS[i] = new BoolInlineSlotLocation(i);
            CHAR_LOCATIONS[i] = new CharInlineSlotLocation(i);
            LONG_LOCATIONS[i] = new LongInlineSlotLocation(i);
            DOUBLE_LOCATIONS[i] = new DoubleInlineSlotLocation(i);
        }

        for (int i = NUM_PRIMITIVE_INLINE_LOCATIONS; i < NUM_PRIMITIVE_INLINE_LOCATIONS + NUM_PRIMITIVE_EXTENSION_LOCATIONS; i++) {
            BOOL_LOCATIONS[i] = new BoolExtensionSlotLocation(i);
            CHAR_LOCATIONS[i] = new CharExtensionSlotLocation(i);
            LONG_LOCATIONS[i] = new LongExtensionSlotLocation(i);
            DOUBLE_LOCATIONS[i] = new DoubleExtensionSlotLocation(i);
        }

        OBJECT_ADDRESSES[0] = AbstractPointersObject.OBJECT_0_ADDRESS;
        OBJECT_ADDRESSES[1] = AbstractPointersObject.OBJECT_1_ADDRESS;
        OBJECT_ADDRESSES[2] = AbstractPointersObject.OBJECT_2_ADDRESS;
        for (int i = 0; i < NUM_OBJECT_INLINE_LOCATIONS; i++) {
            OBJECT_LOCATIONS.put(i, new ObjectInlineSlotLocation(i));
        }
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

    @Idempotent
    public boolean isUninitialized() {
        return false;
    }

    @Idempotent
    public boolean isPrimitive() {
        return false;
    }

    @Idempotent
    public boolean isGeneric() {
        return false;
    }

    @Idempotent
    public boolean isBool() {
        return false;
    }

    @Idempotent
    public boolean isChar() {
        return false;
    }

    @Idempotent
    public boolean isLong() {
        return false;
    }

    @Idempotent
    public boolean isDouble() {
        return false;
    }

    @Idempotent
    public boolean isExtension() {
        return false;
    }

    protected int getFieldIndex() {
        return -1;
    }

    /*
     * Typed accesses for callers that have checked the kind of a location (and, for primitive
     * locations, whether it is set), such as the operations of the Bytecode DSL interpreter. They
     * do not need a virtual call.
     */

    /** The address of the field of an inline location or the offset of an extension location. */
    @Idempotent
    public long getAddressOrOffset() {
        throw CompilerDirectives.shouldNotReachHere("Location without address or offset");
    }

    /** The bit of a primitive location in the primitive used map, otherwise zero. */
    @Idempotent
    public int getUsedMask() {
        return 0;
    }

    public static boolean isSet(final AbstractPointersObject object, final int usedMask) {
        return (getPrimitiveUsedMap(object) & usedMask) != 0;
    }

    private static void setMask(final AbstractPointersObject object, final int usedMask) {
        final int usedMap = getPrimitiveUsedMap(object);
        if ((usedMap & usedMask) == 0) {
            putPrimitiveUsedMap(object, usedMap | usedMask);
        }
    }

    public static Object readObject(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset) {
        return isExtension ? UnsafeUtils.getObjectOffset(object.objectExtension, addressOrOffset) : UnsafeUtils.getObjectAt(object, addressOrOffset);
    }

    public static void writeObject(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset, final Object value) {
        if (isExtension) {
            UnsafeUtils.putObjectOffset(object.objectExtension, addressOrOffset, value);
        } else {
            UnsafeUtils.putObjectAt(object, addressOrOffset, value);
        }
    }

    public static long readLong(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset) {
        return isExtension ? UnsafeUtils.getLongOffset(object.primitiveExtension, addressOrOffset) : UnsafeUtils.getLongAt(object, addressOrOffset);
    }

    public static void writeLong(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset, final int usedMask, final long value) {
        setMask(object, usedMask);
        if (isExtension) {
            UnsafeUtils.putLongOffset(object.primitiveExtension, addressOrOffset, value);
        } else {
            UnsafeUtils.putLongAt(object, addressOrOffset, value);
        }
    }

    public static double readDouble(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset) {
        return isExtension ? UnsafeUtils.getDoubleFromLongsOffset(object.primitiveExtension, addressOrOffset) : UnsafeUtils.getDoubleAt(object, addressOrOffset);
    }

    public static void writeDouble(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset, final int usedMask, final double value) {
        setMask(object, usedMask);
        if (isExtension) {
            UnsafeUtils.putDoubleIntoLongsOffset(object.primitiveExtension, addressOrOffset, value);
        } else {
            UnsafeUtils.putDoubleAt(object, addressOrOffset, value);
        }
    }

    public static boolean readBoolean(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset) {
        return isExtension ? UnsafeUtils.getBoolFromLongsOffset(object.primitiveExtension, addressOrOffset) : UnsafeUtils.getBoolAt(object, addressOrOffset);
    }

    public static void writeBoolean(final AbstractPointersObject object, final boolean isExtension, final long addressOrOffset, final int usedMask, final boolean value) {
        setMask(object, usedMask);
        if (isExtension) {
            UnsafeUtils.putBoolIntoLongsOffset(object.primitiveExtension, addressOrOffset, value);
        } else {
            UnsafeUtils.putBoolAt(object, addressOrOffset, value);
        }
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

    protected abstract static class PrimitiveLocation extends SlotLocation {
        private final int usedMask;

        public PrimitiveLocation(final int index) {
            usedMask = getPrimitiveUsedMask(index);
        }

        @Override
        public final int getUsedMask() {
            return usedMask;
        }

        public abstract Object readProfiled(AbstractPointersObject object, IntValueProfile primitiveUsedMapProfile, BranchProfile nilProfile);

        public abstract void writeProfiled(AbstractPointersObject object, Object value, IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException;

        @Override
        public final boolean isPrimitive() {
            return true;
        }

        @Override
        public final boolean isSet(final AbstractPointersObject object) {
            return (getPrimitiveUsedMap(object) & usedMask) != 0;
        }

        public final boolean isSet(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile) {
            return (primitiveUsedMapProfile.profile(getPrimitiveUsedMap(object)) & usedMask) != 0;
        }

        public final void unsetMask(final AbstractPointersObject object) {
            putPrimitiveUsedMap(object, getPrimitiveUsedMap(object) & ~usedMask);
        }

        public final void setMask(final AbstractPointersObject object) {
            putPrimitiveUsedMap(object, getPrimitiveUsedMap(object) | usedMask);
        }

        public final void setMask(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile) {
            final int usedMap = primitiveUsedMapProfile.profile(getPrimitiveUsedMap(object));
            /* Skip the store if the slot is already marked (constant-folds if the map is profiled). */
            if ((usedMap & usedMask) == 0) {
                putPrimitiveUsedMap(object, usedMap | usedMask);
            }
        }
    }

    private abstract static class BoolLocation extends PrimitiveLocation {
        private BoolLocation(final int index) {
            super(index);
        }

        @Override
        public final boolean isBool() {
            return true;
        }

        @Override
        public final boolean canStore(final Object value) {
            return value instanceof Boolean;
        }
    }

    private abstract static class CharLocation extends PrimitiveLocation {
        private CharLocation(final int index) {
            super(index);
        }

        @Override
        public final boolean isChar() {
            return true;
        }

        @Override
        public final boolean canStore(final Object value) {
            return value instanceof Character;
        }
    }

    private abstract static class LongLocation extends PrimitiveLocation {
        private LongLocation(final int index) {
            super(index);
        }

        @Override
        public final boolean isLong() {
            return true;
        }

        @Override
        public final boolean canStore(final Object value) {
            return value instanceof Long;
        }
    }

    private abstract static class DoubleLocation extends PrimitiveLocation {
        private DoubleLocation(final int index) {
            super(index);
        }

        @Override
        public final boolean isDouble() {
            return true;
        }

        @Override
        public final boolean canStore(final Object value) {
            return value instanceof Double;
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

    private static final class BoolInlineSlotLocation extends BoolLocation {
        private final long address;

        private BoolInlineSlotLocation(final int index) {
            super(index);
            address = PRIMITIVE_ADDRESSES[index];
        }

        @Override
        public long getAddressOrOffset() {
            return address;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getBoolAt(object, address);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getBoolAt(object, address);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (value instanceof final Boolean v) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putBoolAt(object, address, v);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (value instanceof final Boolean v) {
                setMask(object);
                UnsafeUtils.putBoolAt(object, address, v);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            UnsafeUtils.putLongAt(object, address, 0L);
        }

        @Override
        public int getFieldIndex() {
            return ArrayUtils.indexOf(PRIMITIVE_ADDRESSES, address);
        }
    }

    private static final class BoolExtensionSlotLocation extends BoolLocation {
        private final long offset;

        private BoolExtensionSlotLocation(final int index) {
            super(index);
            offset = UnsafeUtils.toLongsOffset(index - NUM_PRIMITIVE_INLINE_LOCATIONS);
        }

        @Override
        public long getAddressOrOffset() {
            return offset;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getBoolFromLongsOffset(object.primitiveExtension, offset);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getBoolFromLongsOffset(object.primitiveExtension, offset);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putBoolIntoLongsOffset(object.primitiveExtension, offset, (boolean) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putBoolIntoLongsOffset(object.primitiveExtension, offset, (boolean) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            if (object.primitiveExtension != null) {
                object.primitiveExtension[(int) UnsafeUtils.fromLongsOffset(offset)] = 0L;
            }
        }

        @Override
        public boolean isExtension() {
            return true;
        }

        @Override
        public int getFieldIndex() {
            return SlotLocation.NUM_PRIMITIVE_INLINE_LOCATIONS + (int) UnsafeUtils.fromLongsOffset(offset);
        }
    }

    private static final class CharInlineSlotLocation extends CharLocation {
        private final long address;

        private CharInlineSlotLocation(final int index) {
            super(index);
            address = PRIMITIVE_ADDRESSES[index];
        }

        @Override
        public long getAddressOrOffset() {
            return address;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getCharAt(object, address);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getCharAt(object, address);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putCharAt(object, address, (char) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putCharAt(object, address, (char) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            UnsafeUtils.putLongAt(object, address, 0L);
        }

        @Override
        public int getFieldIndex() {
            return ArrayUtils.indexOf(PRIMITIVE_ADDRESSES, address);
        }
    }

    private static final class CharExtensionSlotLocation extends CharLocation {
        private final long offset;

        private CharExtensionSlotLocation(final int index) {
            super(index);
            offset = UnsafeUtils.toLongsOffset(index - NUM_PRIMITIVE_INLINE_LOCATIONS);
        }

        @Override
        public long getAddressOrOffset() {
            return offset;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getCharFromLongsOffset(object.primitiveExtension, offset);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getCharFromLongsOffset(object.primitiveExtension, offset);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putCharIntoLongsOffset(object.primitiveExtension, offset, (char) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putCharIntoLongsOffset(object.primitiveExtension, offset, (char) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            if (object.primitiveExtension != null) {
                object.primitiveExtension[(int) UnsafeUtils.fromLongsOffset(offset)] = 0L;
            }
        }

        @Override
        public boolean isExtension() {
            return true;
        }

        @Override
        public int getFieldIndex() {
            return SlotLocation.NUM_PRIMITIVE_INLINE_LOCATIONS + (int) UnsafeUtils.fromLongsOffset(offset);
        }
    }

    private static final class LongInlineSlotLocation extends LongLocation {
        private final long address;

        private LongInlineSlotLocation(final int index) {
            super(index);
            address = PRIMITIVE_ADDRESSES[index];
        }

        @Override
        public long getAddressOrOffset() {
            return address;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getLongAt(object, address);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getLongAt(object, address);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putLongAt(object, address, (long) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putLongAt(object, address, (long) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            UnsafeUtils.putLongAt(object, address, 0L);
        }

        @Override
        public int getFieldIndex() {
            return ArrayUtils.indexOf(PRIMITIVE_ADDRESSES, address);
        }
    }

    private static final class LongExtensionSlotLocation extends LongLocation {
        private final long offset;

        private LongExtensionSlotLocation(final int index) {
            super(index);
            offset = UnsafeUtils.toLongsOffset(index - NUM_PRIMITIVE_INLINE_LOCATIONS);
        }

        @Override
        public long getAddressOrOffset() {
            return offset;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getLongOffset(object.primitiveExtension, offset);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getLongOffset(object.primitiveExtension, offset);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putLongOffset(object.primitiveExtension, offset, (long) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putLongOffset(object.primitiveExtension, offset, (long) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            if (object.primitiveExtension != null) {
                object.primitiveExtension[(int) UnsafeUtils.fromLongsOffset(offset)] = 0L;
            }
        }

        @Override
        public boolean isExtension() {
            return true;
        }

        @Override
        public int getFieldIndex() {
            return SlotLocation.NUM_PRIMITIVE_INLINE_LOCATIONS + (int) UnsafeUtils.fromLongsOffset(offset);
        }
    }

    private static final class DoubleInlineSlotLocation extends DoubleLocation {
        private final long address;

        private DoubleInlineSlotLocation(final int index) {
            super(index);
            address = PRIMITIVE_ADDRESSES[index];
        }

        @Override
        public long getAddressOrOffset() {
            return address;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject object, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(object, primitiveUsedMapProfile)) {
                return UnsafeUtils.getDoubleAt(object, address);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(object)) {
                return UnsafeUtils.getDoubleAt(object, address);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putDoubleAt(object, address, (double) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putDoubleAt(object, address, (double) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            UnsafeUtils.putLongAt(object, address, 0L);
        }

        @Override
        public int getFieldIndex() {
            return ArrayUtils.indexOf(PRIMITIVE_ADDRESSES, address);
        }
    }

    private static final class DoubleExtensionSlotLocation extends DoubleLocation {
        private final long offset;

        private DoubleExtensionSlotLocation(final int index) {
            super(index);
            offset = UnsafeUtils.toLongsOffset(index - NUM_PRIMITIVE_INLINE_LOCATIONS);
        }

        @Override
        public long getAddressOrOffset() {
            return offset;
        }

        @Override
        public Object readProfiled(final AbstractPointersObject obj, final IntValueProfile primitiveUsedMapProfile, final BranchProfile nilProfile) {
            if (isSet(obj, primitiveUsedMapProfile)) {
                return UnsafeUtils.getDoubleFromLongsOffset(obj.primitiveExtension, offset);
            } else {
                nilProfile.enter();
                return NilObject.SINGLETON;
            }
        }

        @Override
        public Object read(final AbstractPointersObject obj) {
            CompilerAsserts.neverPartOfCompilation();
            if (isSet(obj)) {
                return UnsafeUtils.getDoubleFromLongsOffset(obj.primitiveExtension, offset);
            } else {
                return NilObject.SINGLETON;
            }
        }

        @Override
        public void writeProfiled(final AbstractPointersObject object, final Object value, final IntValueProfile primitiveUsedMapProfile) throws IllegalWriteException {
            if (canStore(value)) {
                setMask(object, primitiveUsedMapProfile);
                UnsafeUtils.putDoubleIntoLongsOffset(object.primitiveExtension, offset, (double) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void write(final AbstractPointersObject object, final Object value) throws IllegalWriteException {
            CompilerAsserts.neverPartOfCompilation();
            if (canStore(value)) {
                setMask(object);
                UnsafeUtils.putDoubleIntoLongsOffset(object.primitiveExtension, offset, (double) value);
            } else {
                transferToInterpreterAndThrowIllegalWriteException();
            }
        }

        @Override
        public void unset(final AbstractPointersObject object) {
            CompilerAsserts.neverPartOfCompilation();
            unsetMask(object);
            if (object.primitiveExtension != null) {
                object.primitiveExtension[(int) UnsafeUtils.fromLongsOffset(offset)] = 0L;
            }
        }

        @Override
        public boolean isExtension() {
            return true;
        }

        @Override
        public int getFieldIndex() {
            return SlotLocation.NUM_PRIMITIVE_INLINE_LOCATIONS + (int) UnsafeUtils.fromLongsOffset(offset);
        }
    }

    private static final class ObjectInlineSlotLocation extends GenericLocation {
        private final long address;

        private ObjectInlineSlotLocation(final int index) {
            address = OBJECT_ADDRESSES[index];
        }

        @Override
        public long getAddressOrOffset() {
            return address;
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
        public long getAddressOrOffset() {
            return offset;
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
