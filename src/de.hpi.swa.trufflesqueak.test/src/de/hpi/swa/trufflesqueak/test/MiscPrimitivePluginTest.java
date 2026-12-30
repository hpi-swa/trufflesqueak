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
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.MiscPrimitivePlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

@SuppressWarnings("static-method")
public final class MiscPrimitivePluginTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int[] WORDS = {0, 0, 0x07070707, 0x01020304, 0x01020304, 0x05060708, 0x090A0B0C, 0xFFFFFFFF};

    @Test
    public void testCompressAndDecompressBitmap() {
        final NativeObject bitmap = bitmap(WORDS);
        final NativeObject bytes = image.asByteArray(new byte[WORDS.length * 4 + 7]);
        final long lastIndex = (long) compress().execute(null, NilObject.SINGLETON, bitmap, bytes);
        final byte[] expected = {8, 2 << 2 | 1, 0, 1 << 2 | 1, 7, 2 << 2 | 2, 1, 2, 3, 4, 3 << 2 | 3, 5, 6, 7, 8, 9, 10, 11, 12, -1, -1, -1, -1};
        assertEquals(expected.length, lastIndex);
        assertArrayEquals(expected, Arrays.copyOf(bytes.getByteStorage(), expected.length));
        final NativeObject result = bitmap(new int[WORDS.length]);
        /* The run-coded pairs follow the size, which is one byte long here. */
        assertSame(NilObject.SINGLETON, decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(expected), 2L));
        assertArrayEquals(WORDS, result.getIntStorage());
    }

    @Test
    public void testCompressFailsIfByteArrayMayBeTooSmall() {
        final NativeObject bytes = image.asByteArray(new byte[WORDS.length * 4 + 6]);
        assertThrows(PrimitiveFailed.class, () -> compress().execute(null, NilObject.SINGLETON, bitmap(WORDS), bytes));
        assertArrayEquals(new byte[WORDS.length * 4 + 6], bytes.getByteStorage());
    }

    @Test
    public void testDecompressFailsForInvalidRuns() {
        final NativeObject result = bitmap(new int[4]);
        /* A run that is longer than the bitmap, also if its length does not fit into 31 bits. */
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{5 << 2 | 1, 7}), 1L));
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{(byte) 255, (byte) 128, 0, 0, 2, 1, 2, 3, 4}), 1L));
        /* Runs that are cut off by the end of the byte array. */
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{2 << 2 | 1}), 1L));
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{2 << 2 | 2, 1, 2}), 1L));
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{2 << 2 | 3, 1, 2, 3, 4, 5}), 1L));
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{(byte) 255, 0, 0}), 1L));
        /* Indices before the first byte. */
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{1 << 2 | 1, 7}), 0L));
        assertThrows(PrimitiveFailed.class, () -> decompress().execute(null, NilObject.SINGLETON, result, image.asByteArray(new byte[]{1 << 2 | 1, 7}), -1L));
        /* Nothing to do for indices behind the last byte. */
        final NativeObject untouched = bitmap(new int[4]);
        assertSame(NilObject.SINGLETON, decompress().execute(null, NilObject.SINGLETON, untouched, image.asByteArray(new byte[]{1 << 2 | 1, 7}), (1L << 32) + 1));
        assertArrayEquals(new int[4], untouched.getIntStorage());
    }

    private static NativeObject bitmap(final int[] words) {
        return NativeObject.newNativeInts(image.bitmapClass, words.clone());
    }

    private static Primitive2 compress() {
        return (Primitive2) newPrimitive("primitiveCompressToByteArray");
    }

    private static Primitive3 decompress() {
        return (Primitive3) newPrimitive("primitiveDecompressFromByteArray");
    }

    private static AbstractPrimitiveNode newPrimitive(final String name) {
        return new MiscPrimitivePlugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(SqueakPrimitive.class).names()).contains(
                        name)).findFirst().orElseThrow().createNode();
    }
}
