/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.MiscPrimitivePlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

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

    @Test
    public void testIndexOfAsciiInStringDoesNotTruncateValue() {
        final Primitive3 indexOfAscii = (Primitive3) new MiscPrimitivePlugin().getFactories().stream().filter(factory -> Arrays.asList(
                        factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains("primitiveIndexOfAsciiInString")).findFirst().orElseThrow().createNode();
        final NativeObject string = image.asByteString(new byte[]{'a', 'b', 'c', (byte) 0xE9});
        assertEquals(1L, indexOfAscii.execute(null, NilObject.SINGLETON, 97L, string, 1L));
        assertEquals(3L, indexOfAscii.execute(null, NilObject.SINGLETON, 99L, string, 2L));
        assertEquals(4L, indexOfAscii.execute(null, NilObject.SINGLETON, 0xE9L, string, 1L));
        assertEquals(0L, indexOfAscii.execute(null, NilObject.SINGLETON, 97L, string, 2L));
        /* Values that only match after truncating them to a byte. */
        assertEquals(0L, indexOfAscii.execute(null, NilObject.SINGLETON, 97L + 256, string, 1L));
        assertEquals(0L, indexOfAscii.execute(null, NilObject.SINGLETON, 97L - 256, string, 1L));
        assertEquals(0L, indexOfAscii.execute(null, NilObject.SINGLETON, 0xE9L - 256, string, 1L));
        assertEquals(0L, indexOfAscii.execute(null, NilObject.SINGLETON, 97L + (1L << 32), string, 1L));
    }
}
