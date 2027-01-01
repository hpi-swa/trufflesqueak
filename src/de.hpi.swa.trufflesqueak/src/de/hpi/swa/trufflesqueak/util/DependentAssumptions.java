/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.util.Arrays;

import com.oracle.truffle.api.Assumption;

/**
 * A growing list of assumptions that are invalidated together. Assumptions that were invalidated
 * elsewhere are dropped from time to time: a cleanup runs when the list has grown by half (and
 * at least by {@code minStep}) since the previous cleanup, so that its cost is amortized no
 * matter how many of the assumptions are still valid.
 */
public final class DependentAssumptions {
    private final int minStep;
    private Assumption[] assumptions;
    private int size;
    private int nextCleanupSize;

    public DependentAssumptions(final int minStep) {
        this.minStep = minStep;
        assumptions = new Assumption[Math.min(minStep, 4)];
        nextCleanupSize = minStep;
    }

    public void add(final Assumption assumption) {
        if (size >= nextCleanupSize) {
            removeInvalid();
        }
        if (size == assumptions.length) {
            assumptions = Arrays.copyOf(assumptions, size + Math.max(4, size >> 1));
        }
        assumptions[size++] = assumption;
    }

    private void removeInvalid() {
        int live = 0;
        for (int i = 0; i < size; i++) {
            final Assumption assumption = assumptions[i];
            if (assumption.isValid()) {
                assumptions[live++] = assumption;
            }
        }
        nextCleanupSize = live + Math.max(minStep, live >> 1);
        if (nextCleanupSize < assumptions.length >> 1) {
            assumptions = Arrays.copyOf(assumptions, nextCleanupSize);
        } else {
            Arrays.fill(assumptions, live, size, null);
        }
        size = live;
    }

    /** Invalidates all assumptions and empties the list. */
    public void invalidateAll(final String reason) {
        for (int i = 0; i < size; i++) {
            assumptions[i].invalidate(reason);
        }
        assumptions = new Assumption[Math.min(minStep, 4)];
        size = 0;
        nextCleanupSize = minStep;
    }

    public int size() {
        return size;
    }
}
