/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.NullPlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@SuppressWarnings("static-method")
public final class NullPluginTest extends AbstractSqueakTestCaseWithDummyImage {
    @Test
    public void testUtcWithOffsetAcceptsObjectsWithAtLeastTwoSlots() {
        final Primitive1 primitive = (Primitive1) new NullPlugin().getFactories().stream().filter(factory -> {
            final SqueakPrimitive annotation = factory.getNodeClass().getAnnotation(SqueakPrimitive.class);
            return Arrays.asList(annotation.names()).contains("primitiveUtcWithOffset") && Primitive1.class.isAssignableFrom(factory.getNodeClass());
        }).findFirst().orElseThrow().createNode();
        final Object receiver = NilObject.SINGLETON;
        for (final int size : new int[]{2, 3, 8}) {
            final ArrayObject array = image.asArrayOfObjects(ArrayUtils.withAll(size, NilObject.SINGLETON));
            assertSame(array, primitive.execute(null, receiver, array));
            assertTrue(ArrayObjectReadNode.executeUncached(array, 0) instanceof Long);
            assertTrue(ArrayObjectReadNode.executeUncached(array, 1) instanceof Long);
            for (int i = 2; i < size; i++) {
                assertSame(NilObject.SINGLETON, ArrayObjectReadNode.executeUncached(array, i));
            }

            final PointersObject object = pointersObject(size);
            assertSame(object, primitive.execute(null, receiver, object));
            assertTrue(object.instVarAt0Slow(0) instanceof Long);
            assertTrue(object.instVarAt0Slow(1) instanceof Long);
            for (int i = 2; i < size; i++) {
                assertSame(NilObject.SINGLETON, object.instVarAt0Slow(i));
            }
        }
        for (final int size : new int[]{0, 1}) {
            assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, image.asArrayOfObjects(ArrayUtils.withAll(size, NilObject.SINGLETON))));
            assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, pointersObject(size)));
        }
    }

    private static PointersObject pointersObject(final int instSize) {
        return new PointersObject(pointersClass(instSize));
    }

    private static ClassObject pointersClass(final int instSize) {
        final ClassObject classObject = new ClassObject(image);
        classObject.setFormat(65536L /* fixed pointers */ | instSize);
        classObject.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        return classObject;
    }
}
