/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectToObjectArrayCopyNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@SuppressWarnings("static-method")
public final class GetNextEventPrimitiveTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int PRIMITIVE_GET_NEXT_EVENT = 94;

    @Test
    public void testEventBufferMustHaveEightSlots() {
        final ClassObject sensorClass = new ClassObject(image);
        sensorClass.setFormat(65536L /* fixed pointers */);
        sensorClass.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        final PointersObject sensor = new PointersObject(sensorClass);

        final ArrayObject eventBuffer = image.asArrayOfObjects(ArrayUtils.withAll(8, NilObject.SINGLETON));
        assertSame(sensor, runPrimitive(PRIMITIVE_GET_NEXT_EVENT, sensor, eventBuffer));
        assertArrayEquals(new Object[]{0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L}, ArrayObjectToObjectArrayCopyNode.executeUncached(eventBuffer));

        for (final int size : new int[]{0, 3, 7, 9}) {
            final ArrayObject wrongBuffer = image.asArrayOfObjects(ArrayUtils.withAll(size, NilObject.SINGLETON));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(PRIMITIVE_GET_NEXT_EVENT, sensor, wrongBuffer));
            assertEquals(size, ArrayObjectSizeNode.executeUncached(wrongBuffer));
        }
    }
}
