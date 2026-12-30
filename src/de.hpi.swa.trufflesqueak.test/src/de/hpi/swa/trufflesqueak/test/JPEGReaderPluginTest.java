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

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.JPEGReaderPlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@SuppressWarnings("static-method")
public final class JPEGReaderPluginTest extends AbstractSqueakTestCaseWithDummyImage {
    /* Slots of JPEGColorComponent that are read by the plugin. */
    private static final int H_SAMPLE_FACTOR = 2;
    private static final int V_SAMPLE_FACTOR = 3;
    private static final int MCU_BLOCKS = 4;
    private static final int WIDTH_IN_BLOCKS = 5;
    private static final int MCU_WIDTH = 8;
    private static final int PRIOR_DC_VALUE = 10;
    private static final int COLOR_COMPONENT_SIZE = 15;

    private static final int DCT_SIZE2 = 64;

    /* The image passes a JPEGColorComponent, which is not an Array. */
    @Test
    public void testColorConvertGrayscaleMCUWithColorComponent() {
        final Primitive4 primitive = (Primitive4) newPrimitive("primitiveColorConvertGrayscaleMCU");
        final int[] samples = new int[DCT_SIZE2];
        for (int i = 0; i < DCT_SIZE2; i++) {
            samples[i] = i * 4;
        }
        final NativeObject bits = words(new int[DCT_SIZE2]);
        final NativeObject residuals = words(new int[3]);
        final Object receiver = NilObject.SINGLETON;
        assertSame(receiver, primitive.execute(null, receiver, colorComponent(1, samples), bits, residuals, 0L));
        final int[] expected = new int[DCT_SIZE2];
        for (int i = 0; i < DCT_SIZE2; i++) {
            final int y = Math.max(samples[i], 1);
            expected[i] = 0xFF000000 | y << 16 | y << 8 | y;
        }
        assertArrayEquals(expected, bits.getIntStorage());
        assertArrayEquals(new int[3], residuals.getIntStorage());
        /* An Array of components is not a component. */
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, image.asArrayOfObjects(colorComponent(1, samples)), bits, residuals, 0L));
    }

    /* The image passes an Array with three JPEGColorComponents, whose blocks are Arrays, too. */
    @Test
    public void testColorConvertMCUWithArrayOfColorComponents() {
        final Primitive4 primitive = (Primitive4) newPrimitive("primitiveColorConvertMCU");
        final int[] ySamples = new int[DCT_SIZE2];
        final int[] cbSamples = new int[DCT_SIZE2];
        final int[] crSamples = new int[DCT_SIZE2];
        Arrays.fill(ySamples, 100);
        Arrays.fill(cbSamples, 127 + 10);
        Arrays.fill(crSamples, 127 - 20);
        final ArrayObject components = image.asArrayOfObjects(colorComponent(1, ySamples), colorComponent(1, cbSamples), colorComponent(1, crSamples));
        final NativeObject bits = words(new int[DCT_SIZE2]);
        final NativeObject residuals = words(new int[3]);
        final Object receiver = NilObject.SINGLETON;
        assertSame(receiver, primitive.execute(null, receiver, components, bits, residuals, 0L));
        /* The plugin truncates the quotients: 91881 * -20 / 65536 is -28, not -29. */
        final int red = 100 - 28;
        final int green = 100 - 3 + 14;
        final int blue = 100 + 17;
        final int[] expected = new int[DCT_SIZE2];
        Arrays.fill(expected, 0xFF000000 | red << 16 | green << 8 | blue);
        assertArrayEquals(expected, bits.getIntStorage());

        /* Chroma components that are subsampled by two in both directions. */
        final int[] wideBits = new int[4 * DCT_SIZE2];
        final PointersObject yComponent = colorComponent(1, ySamples, ySamples, ySamples, ySamples);
        yComponent.instVarAtPut0Slow(WIDTH_IN_BLOCKS, 2L);
        final PointersObject cbComponent = colorComponent(2, cbSamples);
        final PointersObject crComponent = colorComponent(2, crSamples);
        for (final PointersObject component : new PointersObject[]{yComponent, cbComponent, crComponent}) {
            component.instVarAtPut0Slow(MCU_WIDTH, 2L);
        }
        primitive.execute(null, receiver, image.asArrayOfObjects(yComponent, cbComponent, crComponent), words(wideBits), residuals, 0L);
        final int[] wideExpected = new int[4 * DCT_SIZE2];
        Arrays.fill(wideExpected, expected[0]);
        assertArrayEquals(wideExpected, wideBits);

        /* A single component is not an Array of three components. */
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, colorComponent(1, ySamples), bits, residuals, 0L));
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, image.asArrayOfObjects(colorComponent(1, ySamples), colorComponent(1, cbSamples)), bits, residuals, 0L));
    }

    @Test
    public void testColorConvertFailsInsteadOfReadingMissingBlocks() {
        final Primitive4 primitive = (Primitive4) newPrimitive("primitiveColorConvertGrayscaleMCU");
        final NativeObject residuals = words(new int[3]);
        /* Converts two blocks first, so that the reader has seen more blocks than the next call provides. */
        primitive.execute(null, NilObject.SINGLETON, colorComponent(1, new int[DCT_SIZE2], new int[DCT_SIZE2]), words(new int[2 * DCT_SIZE2]), residuals, 0L);
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, NilObject.SINGLETON, colorComponent(1, new int[DCT_SIZE2]), words(new int[2 * DCT_SIZE2]), residuals, 0L));
        /* Sample factors of which only one is zero. */
        final PointersObject component = colorComponent(1, new int[DCT_SIZE2]);
        component.instVarAtPut0Slow(V_SAMPLE_FACTOR, 0L);
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, NilObject.SINGLETON, component, words(new int[DCT_SIZE2]), residuals, 0L));
        /* Slots that are not SmallIntegers. */
        component.instVarAtPut0Slow(V_SAMPLE_FACTOR, NilObject.SINGLETON);
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, NilObject.SINGLETON, component, words(new int[DCT_SIZE2]), residuals, 0L));
    }

    @Test
    public void testDecodeMCU() {
        final Primitive5 primitive = (Primitive5) newPrimitive("primitiveDecodeMCU");
        /* Huffman tables with a single one-bit code: the DC code is followed by a 3-bit value, the AC code ends the block. */
        final NativeObject dcTable = words(1 << 24, 3, 3);
        final NativeObject acTable = words(1 << 24, 0, 0);
        final PointersObject component = colorComponent(1, new int[DCT_SIZE2]);
        component.instVarAtPut0Slow(PRIOR_DC_VALUE, 5L);
        final NativeObject sampleBuffer = words(new int[DCT_SIZE2]);
        Arrays.fill(sampleBuffer.getIntStorage(), 42);
        final Object receiver = NilObject.SINGLETON;

        /* A failing call must not make later calls fail. */
        final PointersObject brokenStream = jpegStream(new byte[]{0b0101_0000, 0}, 0L, 2L, NilObject.SINGLETON, 0L);
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, sampleBuffer, component, dcTable, acTable, brokenStream));
        assertEquals(5L, component.instVarAt0Slow(PRIOR_DC_VALUE));

        final PointersObject stream = jpegStream(new byte[]{0b0101_0000, 0}, 0L, 2L, 0L, 0L);
        assertSame(receiver, primitive.execute(null, receiver, sampleBuffer, component, dcTable, acTable, stream));
        final int[] expected = new int[DCT_SIZE2];
        expected[0] = 5 + 0b101;
        assertArrayEquals(expected, sampleBuffer.getIntStorage());
        assertEquals(10L, component.instVarAt0Slow(PRIOR_DC_VALUE));
        assertEquals(2L, stream.instVarAt0Slow(1));
        assertEquals(0L, stream.instVarAt0Slow(3));
        assertEquals(11L, stream.instVarAt0Slow(4));

        /* Empty tables, a position at the read limit, and a read limit beyond the collection. */
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, sampleBuffer, component, words(), acTable, jpegStream(new byte[2], 0L, 2L, 0L, 0L)));
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, sampleBuffer, component, dcTable, words(), jpegStream(new byte[2], 0L, 2L, 0L, 0L)));
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, sampleBuffer, component, dcTable, acTable, jpegStream(new byte[2], 2L, 2L, 0L, 0L)));
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, sampleBuffer, component, dcTable, acTable, jpegStream(new byte[2], 0L, (1L << 32) + 2, 0L, 0L)));
        assertEquals(10L, component.instVarAt0Slow(PRIOR_DC_VALUE));
    }

    private static PointersObject colorComponent(final long sampleFactor, final int[]... blocks) {
        final PointersObject component = new PointersObject(pointersClass(COLOR_COMPONENT_SIZE));
        final Object[] blockObjects = new Object[blocks.length];
        for (int i = 0; i < blocks.length; i++) {
            blockObjects[i] = words(blocks[i]);
        }
        for (int i = 0; i < COLOR_COMPONENT_SIZE; i++) {
            component.instVarAtPut0Slow(i, 0L);
        }
        component.instVarAtPut0Slow(H_SAMPLE_FACTOR, sampleFactor);
        component.instVarAtPut0Slow(V_SAMPLE_FACTOR, sampleFactor);
        component.instVarAtPut0Slow(MCU_BLOCKS, image.asArrayOfObjects(blockObjects));
        component.instVarAtPut0Slow(WIDTH_IN_BLOCKS, 1L);
        component.instVarAtPut0Slow(MCU_WIDTH, 1L);
        return component;
    }

    /* The slots that the plugin expects: collection, position, readLimit, bitBuffer, bitsInBuffer. */
    private static PointersObject jpegStream(final byte[] bytes, final Object position, final Object readLimit, final Object bitBuffer, final Object bitsInBuffer) {
        final PointersObject stream = new PointersObject(pointersClass(5));
        stream.instVarAtPut0Slow(0, image.asByteArray(bytes));
        stream.instVarAtPut0Slow(1, position);
        stream.instVarAtPut0Slow(2, readLimit);
        stream.instVarAtPut0Slow(3, bitBuffer);
        stream.instVarAtPut0Slow(4, bitsInBuffer);
        return stream;
    }

    private static ClassObject pointersClass(final int instSize) {
        final ClassObject classObject = new ClassObject(image);
        classObject.setFormat(65536L /* fixed pointers */ | instSize);
        classObject.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        return classObject;
    }

    private static NativeObject words(final int... values) {
        return NativeObject.newNativeInts(image.bitmapClass, values);
    }

    private static AbstractPrimitiveNode newPrimitive(final String name) {
        return new JPEGReaderPlugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains(
                        name)).findFirst().orElseThrow().createNode();
    }
}
