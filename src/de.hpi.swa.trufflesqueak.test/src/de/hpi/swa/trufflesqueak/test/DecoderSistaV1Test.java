/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject.CompiledCodeHeaderUtils;
import de.hpi.swa.trufflesqueak.model.NilObject;

@SuppressWarnings("static-method")
public final class DecoderSistaV1Test extends AbstractSqueakTestCaseWithDummyImage {
    private static final int CALL_PRIMITIVE = 0xF8;
    private static final int PUSH_RECEIVER = 0x4C;
    private static final int RETURN_TOP = 0x5C;

    /* The index of a method primitive is not limited to the indices of the numbered primitives. */
    @Test
    public void testMethodPrimitiveIndexHasNoStackEffect() {
        final int expectedNumStackSlots = makeMethod(CompiledCodeHeaderUtils.makeHeaderWord(false, 0, 0, 2, false, false), new Object[0], PUSH_RECEIVER, RETURN_TOP).getMaxNumStackSlots();
        for (final int primitiveIndex : new int[]{1, 999, 1000, 1500, 8192, 20000, 32767, 40000, 65535}) {
            final CompiledCodeObject method = makeMethod(CompiledCodeHeaderUtils.makeHeaderWord(false, 0, 0, 2, true, false), new Object[0],
                            CALL_PRIMITIVE, primitiveIndex & 0xFF, primitiveIndex >> 8, PUSH_RECEIVER, RETURN_TOP);
            assertEquals(primitiveIndex, method.primitiveIndex());
            assertEquals(expectedNumStackSlots, method.getMaxNumStackSlots());
            final String decoded = method.getSource().getCharacters().toString();
            assertTrue(decoded, decoded.contains("callPrimitive: " + primitiveIndex + "\n"));
        }
        final CompiledCodeObject method = makeMethod(CompiledCodeHeaderUtils.makeHeaderWord(false, 0, 0, 2, true, false), new Object[0],
                        CALL_PRIMITIVE, 1000 & 0xFF, 1000 >> 8, PUSH_RECEIVER, RETURN_TOP);
        assertSame(NilObject.SINGLETON, runMethod(method, NilObject.SINGLETON));
    }
}
