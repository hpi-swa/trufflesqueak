/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;

@SuppressWarnings("static-method")
public final class StackLookupWindowTest {
    private static final long MILLISECOND = 1_000_000L;
    private static final long SECOND = 1000 * MILLISECOND;
    private static final int LIMIT = 128;

    private static int record(final int state, final int lookups, final long nanoTime) {
        int result = state;
        for (int i = 0; i < lookups; i++) {
            result = CompiledCodeObject.recordStackLookup(result, nanoTime);
        }
        return result;
    }

    @Test
    public void testLimitIsReachedWithinOneWindow() {
        final long start = 5 * SECOND;
        final int state = record(0, LIMIT - 1, start);
        assertFalse(CompiledCodeObject.isStackLookupLimitReached(state));
        assertTrue(CompiledCodeObject.isStackLookupLimitReached(record(state, 1, start + 500 * MILLISECOND)));
    }

    @Test
    public void testLookupsOfExpiredWindowsDoNotCount() {
        int state = 0;
        for (int window = 0; window < 100; window++) {
            state = record(state, LIMIT - 1, window * 2 * SECOND);
            assertFalse(CompiledCodeObject.isStackLookupLimitReached(state));
        }
    }

    @Test
    public void testCountRestartsAfterLimit() {
        final int reached = record(0, LIMIT, SECOND);
        assertTrue(CompiledCodeObject.isStackLookupLimitReached(reached));
        final int restarted = record(reached, LIMIT - 1, SECOND);
        assertFalse(CompiledCodeObject.isStackLookupLimitReached(restarted));
        assertTrue(CompiledCodeObject.isStackLookupLimitReached(record(restarted, 1, SECOND)));
    }

    @Test
    public void testWindowsAcrossTickWrapAround() {
        /* Ticks are 2^27 ns and kept in 24 bits, so they wrap around at 2^51 ns. */
        final long wrapAround = 1L << 51;
        final int state = record(0, LIMIT - 1, wrapAround - 100 * MILLISECOND);
        assertTrue(CompiledCodeObject.isStackLookupLimitReached(record(state, 1, wrapAround + 100 * MILLISECOND)));
        assertFalse(CompiledCodeObject.isStackLookupLimitReached(record(state, 1, wrapAround + 2 * SECOND)));
        /* The first lookup of a method may also happen at tick 0 or at a negative time. */
        assertFalse(CompiledCodeObject.isStackLookupLimitReached(record(0, LIMIT - 1, 0)));
        assertTrue(CompiledCodeObject.isStackLookupLimitReached(record(0, LIMIT, -3 * SECOND)));
    }
}
