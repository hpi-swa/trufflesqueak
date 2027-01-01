/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;

import org.junit.Test;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.Truffle;

import de.hpi.swa.trufflesqueak.util.DependentAssumptions;

@SuppressWarnings("static-method")
public final class DependentAssumptionsTest {
    private static Assumption newAssumption() {
        return Truffle.getRuntime().createAssumption("test");
    }

    @Test
    public void testInvalidateAll() {
        final DependentAssumptions dependents = new DependentAssumptions(4);
        final ArrayList<Assumption> assumptions = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            final Assumption assumption = newAssumption();
            assumptions.add(assumption);
            dependents.add(assumption);
        }
        assertEquals(100, dependents.size());
        dependents.invalidateAll("test");
        assertEquals(0, dependents.size());
        for (final Assumption assumption : assumptions) {
            assertFalse(assumption.isValid());
        }
    }

    /** Assumptions that were invalidated elsewhere are dropped, valid ones are kept. */
    @Test
    public void testInvalidAssumptionsAreDropped() {
        final DependentAssumptions dependents = new DependentAssumptions(4);
        final ArrayList<Assumption> valid = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            final Assumption assumption = newAssumption();
            dependents.add(assumption);
            if (i % 10 == 0) {
                valid.add(assumption);
            } else {
                assumption.invalidate();
            }
        }
        assertTrue("List must not keep all invalid assumptions: " + dependents.size(), dependents.size() < 2 * valid.size() + 8);
        dependents.invalidateAll("test");
        for (final Assumption assumption : valid) {
            assertFalse(assumption.isValid());
        }
    }

    /**
     * A list that stays at the same number of valid assumptions must not be cleaned up on every
     * addition: with n additions the list is traversed O(n) times in total.
     */
    @Test
    public void testCleanupIsAmortized() {
        final DependentAssumptions dependents = new DependentAssumptions(64);
        for (int i = 0; i < 511; i++) {
            dependents.add(newAssumption());
        }
        int cleanups = 0;
        for (int i = 0; i < 1000; i++) {
            final Assumption assumption = newAssumption();
            assumption.invalidate();
            final int sizeBefore = dependents.size();
            dependents.add(assumption);
            if (dependents.size() <= sizeBefore) {
                cleanups++;
            }
        }
        assertTrue("Too many cleanups: " + cleanups, cleanups <= 8);
    }
}
