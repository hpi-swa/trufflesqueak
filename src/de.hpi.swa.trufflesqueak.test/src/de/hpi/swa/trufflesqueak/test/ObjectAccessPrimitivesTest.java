/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;

@SuppressWarnings("static-method")
public final class ObjectAccessPrimitivesTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int OBJECT_AT = 68;
    private static final int OBJECT_AT_PUT = 69;

    @Test
    public void testObjectAtPutOfHeaderRequiresSameNumberOfLiterals() {
        final long header = makeHeaderWord(1, 2, 3, false, false);
        final CompiledCodeObject method = makeMethod(header, new Object[]{42L}, 0x5C);
        assertEquals(header, runPrimitive(OBJECT_AT, method, 1L));
        /* The literals of a method are not resized, so a header with another count must be rejected. */
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(OBJECT_AT_PUT, method, 1L, makeHeaderWord(1, 2, 4, false, false)));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(OBJECT_AT_PUT, method, 1L, makeHeaderWord(1, 2, 2, false, false)));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(OBJECT_AT_PUT, method, 1L, makeHeaderWord(1, 2, 0x7FFF, false, false)));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(OBJECT_AT_PUT, method, 1L, 0L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(OBJECT_AT_PUT, method, 1L, NilObject.SINGLETON));
        assertEquals(header, runPrimitive(OBJECT_AT, method, 1L));
        assertEquals(3, method.getNumLiterals());
        assertEquals(42L, runPrimitive(OBJECT_AT, method, 2L));

        final long newHeader = makeHeaderWord(1, 5, 3, false, true);
        assertEquals(newHeader, runPrimitive(OBJECT_AT_PUT, method, 1L, newHeader));
        assertEquals(newHeader, runPrimitive(OBJECT_AT, method, 1L));
        assertEquals(5, method.getNumTemps());
        assertEquals(3, method.getNumLiterals());
        assertEquals(42L, runPrimitive(OBJECT_AT, method, 2L));
    }
}
