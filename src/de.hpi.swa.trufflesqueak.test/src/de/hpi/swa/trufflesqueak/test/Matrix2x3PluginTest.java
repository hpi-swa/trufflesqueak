/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.Matrix2x3Plugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@SuppressWarnings("static-method")
public final class Matrix2x3PluginTest extends AbstractSqueakTestCaseWithDummyImage {
    @Test
    public void testRectPrimitivesFailForRectanglesWithoutPoints() {
        final ClassObject rectangleClass = new ClassObject(image);
        rectangleClass.setFormat(65536L /* fixed pointers */ | 2);
        rectangleClass.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        final NativeObject identity = NativeObject.newNativeInts(image.bitmapClass, new int[]{Float.floatToIntBits(1.0f), 0, 0, 0, Float.floatToIntBits(1.0f), 0});
        final Object[] notPoints = {NilObject.SINGLETON, 3L, 4.5, image.asByteString("abc"), image.asArrayOfObjects(1L, 2L), new PointersObject(rectangleClass)};
        for (final String name : new String[]{"primitiveTransformRectInto", "primitiveInvertRectInto"}) {
            final Primitive2 primitive = (Primitive2) newPrimitive(name);
            for (final Object notPoint : notPoints) {
                for (int slot = 0; slot < 2; slot++) {
                    assertFailsForRectangleWith(primitive, identity, rectangleClass, slot, notPoint);
                }
            }
        }
    }

    private static void assertFailsForRectangleWith(final Primitive2 primitive, final NativeObject matrix, final ClassObject rectangleClass, final int slot, final Object value) {
        final PointersObject srcRect = new PointersObject(rectangleClass);
        srcRect.instVarAtPut0Slow(slot, value);
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, matrix, srcRect, new PointersObject(rectangleClass)));
    }

    private static AbstractPrimitiveNode newPrimitive(final String name) {
        return new Matrix2x3Plugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains(
                        name)).findFirst().orElseThrow().createNode();
    }
}
