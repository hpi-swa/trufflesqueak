/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model.layout;

import java.util.Arrays;
import java.util.BitSet;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.dsl.Idempotent;
import com.oracle.truffle.api.dsl.NonIdempotent;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.CacheLimits;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public final class ObjectLayout {
    @CompilationFinal(dimensions = 1) private SlotLocation[] locations;
    private final int numPrimitiveExtension;
    private final int numObjectExtension;

    @CompilationFinal private Assumption isValidAssumption = createValidAssumption();

    /*
     * Number of times compiled code was left to migrate an object with this layout after it became
     * obsolete (see AbstractPointersObjectNodes). Not compilation final: only read on slow paths.
     */
    private int obsoleteDeopts;

    /*
     * Mirrors the validity assumption. Reading the assumption is a volatile read, which kills all
     * memory in compiled code; this field is for checks on paths that merge back into a fast path.
     */
    private boolean obsolete;

    public ObjectLayout(final int instSize) {
        locations = new SlotLocation[instSize];
        Arrays.fill(locations, SlotLocation.UNINITIALIZED_LOCATION);
        numPrimitiveExtension = 0;
        numObjectExtension = 0;
    }

    private ObjectLayout(final SlotLocation[] locations) {
        this.locations = locations;
        numPrimitiveExtension = countPrimitiveExtension(locations);
        numObjectExtension = countObjectExtension(locations);
    }

    public ObjectLayout evolveLocation(final ClassObject squeakClass, final long longIndex, final Object value) {
        CompilerAsserts.neverPartOfCompilation("Should only happen on slow path");
        final int index = Math.toIntExact(longIndex);
        if (!isValid()) {
            throw SqueakException.create("Only the latest layout should be evolved");
        }
        final SlotLocation oldLocation = locations[index];
        assert !oldLocation.isGeneric();
        invalidate();
        final SlotLocation[] newLocations = locations.clone();
        newLocations[index] = SlotLocation.UNINITIALIZED_LOCATION;
        if (oldLocation.isUninitialized()) {
            switch (value) {
                case Boolean _ -> assignPrimitiveLocation(newLocations, index, SlotLocation.BOOL_LOCATIONS);
                case Character _ -> assignPrimitiveLocation(newLocations, index, SlotLocation.CHAR_LOCATIONS);
                case Long _ -> assignPrimitiveLocation(newLocations, index, SlotLocation.LONG_LOCATIONS);
                case Double _ -> assignPrimitiveLocation(newLocations, index, SlotLocation.DOUBLE_LOCATIONS);
                case null, default -> assignGenericLocation(newLocations, index);
            }
        } else {
            assignGenericLocation(newLocations, index);
        }

        if (oldLocation.isPrimitive()) {
            assert newLocations[index].isGeneric();
            compressPrimitivesIfPossible(newLocations, oldLocation);
        }

        assert !newLocations[index].isUninitialized();
        assert slotLocationsAreConsecutive(newLocations) : "Locations are not consecutive";
        if (oldLocation.isUninitialized() && countPrimitiveExtension(newLocations) == numPrimitiveExtension && countObjectExtension(newLocations) == numObjectExtension) {
            /*
             * The slot gets a location that is unset in all objects with this layout (unused
             * storage is always nil or not marked as used), so they remain valid instances.
             * Evolve in place instead of making them obsolete, which would require migrating each
             * of them (e.g., ~12,000 variables in DeltaBlue are created before `determinedBy`,
             * initialized with nil, is assigned for the first time). All code that depends on the
             * old locations was invalidated with the old assumption.
             */
            locations = newLocations;
            isValidAssumption = createValidAssumption();
            return this;
        }
        final ObjectLayout newLayout = new ObjectLayout(newLocations);
        squeakClass.updateLayout(newLayout);
        return newLayout;
    }

    private static Assumption createValidAssumption() {
        return Truffle.getRuntime().createAssumption("Latest layout assumption");
    }

    private static void assignGenericLocation(final SlotLocation[] newLocations, final int index) {
        for (final SlotLocation possibleLocation : SlotLocation.OBJECT_LOCATIONS.getValues()) {
            if (!inUse(newLocations, possibleLocation)) {
                newLocations[index] = possibleLocation;
                return;
            }
        }
        newLocations[index] = SlotLocation.getObjectLocation(SlotLocation.OBJECT_LOCATIONS.size());
    }

    private static void assignPrimitiveLocation(final SlotLocation[] newLocations, final int index, final SlotLocation[] possibleLocations) {
        for (final SlotLocation possibleLocation : possibleLocations) {
            if (!inUse(newLocations, possibleLocation)) {
                newLocations[index] = possibleLocation;
                return;
            }
        }
        // Primitive locations exhausted, fall back to a generic location.
        assignGenericLocation(newLocations, index);
    }

    private static void compressPrimitivesIfPossible(final SlotLocation[] locations, final SlotLocation freePrimitiveLocation) {
        final int highestPrimitiveField = getHighestPrimitiveField(locations);
        if (highestPrimitiveField < freePrimitiveLocation.getFieldIndex()) {
            return;
        }
        for (int i = 0; i < locations.length; i++) {
            final SlotLocation location = locations[i];
            if (location.isPrimitive() && location.getFieldIndex() == highestPrimitiveField) {
                if (location.isBool()) {
                    locations[i] = SlotLocation.BOOL_LOCATIONS[freePrimitiveLocation.getFieldIndex()];
                } else if (location.isChar()) {
                    locations[i] = SlotLocation.CHAR_LOCATIONS[freePrimitiveLocation.getFieldIndex()];
                } else if (location.isLong()) {
                    locations[i] = SlotLocation.LONG_LOCATIONS[freePrimitiveLocation.getFieldIndex()];
                } else if (location.isDouble()) {
                    locations[i] = SlotLocation.DOUBLE_LOCATIONS[freePrimitiveLocation.getFieldIndex()];
                } else {
                    throw SqueakException.create("Unexpected location type");
                }
            }
        }
    }

    private static int getHighestPrimitiveField(final SlotLocation[] locations) {
        int maxPrimitiveField = -1;
        for (final SlotLocation location : locations) {
            if (location.isPrimitive()) {
                maxPrimitiveField = Math.max(location.getFieldIndex(), maxPrimitiveField);
            }
        }
        return maxPrimitiveField;
    }

    private static boolean slotLocationsAreConsecutive(final SlotLocation[] locations) {
        CompilerAsserts.neverPartOfCompilation();
        final BitSet primitiveFields = new BitSet();
        final BitSet objectFields = new BitSet();
        for (final SlotLocation location : locations) {
            final BitSet fields;
            if (location.isPrimitive()) {
                fields = primitiveFields;
            } else if (location.isGeneric()) {
                fields = objectFields;
            } else {
                continue;
            }
            final int fieldIndex = location.getFieldIndex();
            if (fields.get(fieldIndex)) {
                return false;
            }
            fields.set(fieldIndex);
        }
        // A gap puts the first clear bit below the highest set bit.
        return primitiveFields.nextClearBit(0) == primitiveFields.length() && objectFields.nextClearBit(0) == objectFields.length();
    }

    private static boolean inUse(final SlotLocation[] locations, final SlotLocation targetlocation) {
        for (final SlotLocation location : locations) {
            if (location.isGeneric() == targetlocation.isGeneric() && location.getFieldIndex() == targetlocation.getFieldIndex()) {
                return true;
            }
        }
        return false;
    }

    public Assumption getValidAssumption() {
        return isValidAssumption;
    }

    public void invalidate() {
        obsolete = true;
        isValidAssumption.invalidate("Layout no longer valid");
    }

    public boolean isValid() {
        return isValidAssumption.isValid();
    }

    @NonIdempotent
    public boolean hasObsoleteDeoptBudget() {
        return obsoleteDeopts < CacheLimits.POINTERS_OBSOLETE_LAYOUT_DEOPT_BUDGET;
    }

    public void consumeObsoleteDeoptBudget() {
        CompilerAsserts.neverPartOfCompilation();
        obsoleteDeopts++;
    }

    @NonIdempotent
    public boolean isObsolete() {
        return obsolete;
    }

    /** Layouts never become valid again and the budget is never refilled: true can be cached. */
    @Idempotent
    public boolean isObsoleteWithoutDeoptBudget() {
        return !isValid() && !hasObsoleteDeoptBudget();
    }

    public SlotLocation getLocation(final long index) {
        return (SlotLocation) UnsafeUtils.getObject(locations, index);
    }

    public SlotLocation[] getLocations() {
        return locations;
    }

    @Idempotent
    public int getInstSize() {
        return locations.length;
    }

    public int getNumPrimitiveExtension() {
        return numPrimitiveExtension;
    }

    public int getNumObjectExtension() {
        return numObjectExtension;
    }

    public long[] getFreshPrimitiveExtension() {
        final int primitiveExtUsed = getNumPrimitiveExtension();
        return primitiveExtUsed > 0 ? new long[primitiveExtUsed] : null;
    }

    public Object[] getFreshObjectExtension() {
        final int objectExtUsed = getNumObjectExtension();
        return objectExtUsed > 0 ? ArrayUtils.withAll(objectExtUsed, NilObject.SINGLETON) : null;
    }

    private static int countPrimitiveExtension(final SlotLocation[] locations) {
        int count = 0;
        for (final SlotLocation location : locations) {
            if (location.isPrimitive() && location.isExtension()) {
                count++;
            }
        }
        return count;
    }

    private static int countObjectExtension(final SlotLocation[] locations) {
        int count = 0;
        for (final SlotLocation location : locations) {
            if (location.isGeneric() && location.isExtension()) {
                count++;
            }
        }
        return count;
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return (isValid() ? "valid" : "invalid") + " ObjectLayout @" + Integer.toHexString(hashCode());
    }
}
