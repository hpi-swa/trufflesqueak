/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigInteger;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.interop.WrapToSqueakNode;
import de.hpi.swa.trufflesqueak.io.SqueakIOConstants;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CharacterObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS_DESCRIPTION;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;

@SuppressWarnings("static-method")
public final class SqueakPrimitiveTest extends AbstractSqueakTestCaseWithDummyImage {
    @Test
    public void testPrimEquivalent() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        assertTrue((boolean) runPrimitive(110, rcvr, rcvr));
        assertFalse((boolean) runPrimitive(110, rcvr, NilObject.SINGLETON));
    }

    @Test
    public void testPrimBasicAtFailsForImmediates() {
        for (final Object immediate : new Object[]{'+', 42L, 1.5, BooleanObject.TRUE, BooleanObject.FALSE}) {
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(60, immediate, 1L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(60, NilObject.SINGLETON, immediate, 1L));
        }
        final ArrayObject array = image.asArrayOfObjects(image.characterClass);
        assertSame(image.characterClass, runPrimitive(60, array, 1L));
        assertSame(image.characterClass, runPrimitive(60, NilObject.SINGLETON, array, 1L));
    }

    @Test
    public void testPrimObjectInstVarAtOnlyAccessesFixedFields() {
        assertSame(image.nilClass, runPrimitive(73, NilObject.SINGLETON, nilClassBinding, 2L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(73, NilObject.SINGLETON, nilClassBinding, 3L));
        final ArrayObject array = image.asArrayOfObjects(image.characterClass);
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(73, NilObject.SINGLETON, array, 1L));
        /* All fields of a class are fixed fields. */
        assertTrue(runPrimitive(73, NilObject.SINGLETON, image.nilClass, CLASS_DESCRIPTION.INLINE_POINTERS + CLASS.NAME + 1L) instanceof NativeObject);
    }

    @Test
    public void testPrimSizeInBytesOfInstance() {
        /* Instances of CompiledMethod have a header word and data words of 8 bytes each. */
        assertEquals(16L, runPrimitive(181, image.compiledMethodClass, 0L));
        assertEquals(16L, runPrimitive(181, image.compiledMethodClass, 8L));
        assertEquals(24L, runPrimitive(181, image.compiledMethodClass, 9L));
        /* Objects with 255 or more words have a second header word. */
        assertEquals(8L * (254 + 1), runPrimitive(181, image.compiledMethodClass, 8L * 254));
        assertEquals(8L * (255 + 2), runPrimitive(181, image.compiledMethodClass, 8L * 255));
        /* Classes without indexable fields do not accept a size. */
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(181, image.nilClass, 1L));
    }

    @Test
    public void testPrimPointsToInDoubleArray() {
        final ArrayObject array = ArrayObject.createWithStorage(image.arrayClass, new double[]{1.5, -0.0, ArrayObject.DOUBLE_NIL_TAG});
        assertTrue((boolean) runPrimitive(132, array, NilObject.SINGLETON));
        assertTrue((boolean) runPrimitive(132, array, 1.5));
        assertTrue((boolean) runPrimitive(132, array, -0.0));
        assertFalse((boolean) runPrimitive(132, array, 0.0));
        assertFalse((boolean) runPrimitive(132, ArrayObject.createWithStorage(image.arrayClass, new double[]{1.5}), NilObject.SINGLETON));
    }

    @Test
    public void testPrimGetNextEventDoesNotShareEmptyBuffers() {
        final ArrayObject first = ArrayObject.createEmptyStrategy(image.arrayClass, SqueakIOConstants.EVENT_SIZE);
        final ArrayObject second = ArrayObject.createEmptyStrategy(image.arrayClass, SqueakIOConstants.EVENT_SIZE);
        assertSame(nilClassBinding, runPrimitive(94, nilClassBinding, first));
        first.getLongStorage()[0] = 12345L;

        assertSame(nilClassBinding, runPrimitive(94, nilClassBinding, second));
        assertArrayEquals(new long[SqueakIOConstants.EVENT_SIZE], second.getLongStorage());
        second.getLongStorage()[1] = 67890L;
        assertEquals(0L, first.getLongStorage()[1]);
        assertEquals(12345L, first.getLongStorage()[0]);

        runPrimitive(94, nilClassBinding, first);
        assertArrayEquals(new long[SqueakIOConstants.EVENT_SIZE], first.getLongStorage());
        assertEquals(67890L, second.getLongStorage()[1]);
    }

    @Test
    public void testPrimReplaceFromTo() {
        final ArrayObject rcvr = image.asArrayOfObjects(NilObject.SINGLETON, BooleanObject.FALSE, BooleanObject.TRUE, image.characterClass, image.metaClass,
                        image.schedulerAssociation, image.smallIntegerClass, image.smalltalk,
                        image.specialObjectsArray);
        assertSame(NilObject.SINGLETON, rcvr.getObject(0));
        for (int i = 1; i < 8; i++) {
            assertNotSame(NilObject.SINGLETON, rcvr.getObject(i));
        }
        final Object result = runPrimitive(105, rcvr, 1L, 6L, ArrayObject.createEmptyStrategy(image.arrayClass, 10), 1L);
        assertSame(result, rcvr);
        for (int i = 0; i < 6; i++) {
            assertSame(NilObject.SINGLETON, rcvr.getObject(i));
        }
        for (int i = 7; i < 8; i++) {
            assertNotSame(NilObject.SINGLETON, rcvr.getObject(i));
        }
    }

    @Test
    public void testPrimCharacterValueIsLimitedTo30Bits() {
        assertEquals('a', runPrimitive(170, NilObject.SINGLETON, 97L));
        assertEquals(0x3FFFFFFFL, ((CharacterObject) runPrimitive(170, NilObject.SINGLETON, 0x3FFFFFFFL)).getValue());
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(170, NilObject.SINGLETON, 0x40000000L));
    }

    @Test
    public void testPrimConstantFillChecksRange() {
        final NativeObject bytes = image.asByteArray(new byte[4]);
        assertSame(bytes, runPrimitive(145, bytes, 255L));
        assertArrayEquals(new byte[]{-1, -1, -1, -1}, bytes.getByteStorage());
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(145, bytes, 256L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(145, bytes, -1L));
        assertArrayEquals(new byte[]{-1, -1, -1, -1}, bytes.getByteStorage());
    }

    @Test
    public void testPrimCompareString() {
        final byte[] asciiOrder = new byte[256];
        for (int i = 0; i < asciiOrder.length; i++) {
            asciiOrder[i] = (byte) i;
        }
        final NativeObject order = image.asByteArray(asciiOrder);
        /* {receiver, argument, expected sign}; bytes above 127 must compare unsigned. */
        final Object[][] cases = {
                        {new byte[]{'a', 'b', 'c'}, new byte[]{'a', 'b', 'c'}, 0L},
                        {new byte[]{'a', 'b', 'c'}, new byte[]{'a', 'b', 'd'}, -1L},
                        {new byte[]{'a', 'b', 'd'}, new byte[]{'a', 'b', 'c'}, 1L},
                        {new byte[]{'a', 'b'}, new byte[]{'a', 'b', 'c'}, -1L},
                        {new byte[]{'a', 'b', 'c'}, new byte[]{'a', 'b'}, 1L},
                        {new byte[0], new byte[0], 0L},
                        {new byte[0], new byte[]{0}, -1L},
                        {new byte[]{'a', (byte) 0xE9}, new byte[]{'a', 'z'}, 1L},
                        {new byte[]{(byte) 0x7F}, new byte[]{(byte) 0x80}, -1L},
        };
        for (final Object[] c : cases) {
            final NativeObject receiver = image.asByteArray((byte[]) c[0]);
            final NativeObject argument = image.asByteArray((byte[]) c[1]);
            assertEquals(c[2], runPrimitive(158, receiver, argument));
            assertEquals(c[2], runPrimitive(158, receiver, argument, order));
        }
    }

    @Test
    public void testAdd() {
        final Object[][] testValues = new Object[][]{
                        {(long) Integer.MAX_VALUE, (long) Integer.MAX_VALUE, 2 * (long) Integer.MAX_VALUE},
                        {Long.MAX_VALUE, Long.MAX_VALUE, LargeIntegers.toNativeObject(image, BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.valueOf(2)))},
                        {Long.MAX_VALUE, Long.MIN_VALUE, BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.valueOf(Long.MIN_VALUE)).longValue()}};
        for (final Object[] values : testValues) {
            final Object wrappedValue0 = WrapToSqueakNode.executeUncached(values[0]);
            final Object wrappedValue1 = WrapToSqueakNode.executeUncached(values[1]);
            final Object wrappedValue2 = WrapToSqueakNode.executeUncached(values[2]);
            assertEquals(String.valueOf(wrappedValue2), String.valueOf(runPrimitive(1, wrappedValue0, wrappedValue1)));
        }
    }

    @Test
    public void testSub() {
        final Object[][] testValues = new Object[][]{
                        {(long) Integer.MAX_VALUE, (long) Integer.MAX_VALUE, 0L},
                        {Long.MAX_VALUE, Long.MAX_VALUE, 0L},
                        {Long.MAX_VALUE, Long.MAX_VALUE - 1, 1L},
                        {Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE, (long) Integer.MAX_VALUE},
                        {Long.MIN_VALUE, 1L, LargeIntegers.toNativeObject(image, BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE))},
                        {Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE, (long) Integer.MAX_VALUE}};
        for (final Object[] values : testValues) {
            final Object wrappedValue0 = WrapToSqueakNode.executeUncached(values[0]);
            final Object wrappedValue1 = WrapToSqueakNode.executeUncached(values[1]);
            final Object wrappedValue2 = WrapToSqueakNode.executeUncached(values[2]);
            assertEquals(String.valueOf(wrappedValue2), String.valueOf(runPrimitive(2, wrappedValue0, wrappedValue1)));
        }
        assertEquals(String.valueOf(WrapToSqueakNode.executeUncached(Long.MAX_VALUE)),
                        String.valueOf(runPrimitive(22, WrapToSqueakNode.executeUncached(LargeIntegers.toNativeObject(image, BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE))),
                                        WrapToSqueakNode.executeUncached(1L))));
    }

    @Test
    public void testBitShiftExcessiveCounts() {
        final long[] shifts = {(long) Integer.MAX_VALUE + 1, 1L << 32, (1L << 32) + 1, (1L << 32) + 63, Long.MAX_VALUE};
        for (final long receiver : new long[]{Long.MIN_VALUE, -1, 1, Long.MAX_VALUE}) {
            for (final long shift : shifts) {
                assertSame(PrimitiveFailed.BAD_ARGUMENT, assertThrows(PrimitiveFailed.class, () -> runPrimitive(17, receiver, shift)));
            }
        }
        assertEquals(2L, runPrimitive(17, 1L, 1L));
    }

    @Test
    public void testBitShiftZero() {
        final long[] shifts = {Long.MIN_VALUE, -65, -64, -1, 0, 1, 63, 64, Integer.MAX_VALUE, (long) Integer.MAX_VALUE + 1, 1L << 32, (1L << 32) + 1, Long.MAX_VALUE};
        for (final long shift : shifts) {
            assertEquals(0L, runPrimitive(17, 0L, shift));
        }
    }

    @Test
    public void testBitShiftLongOverflow() {
        final long[] receivers = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -(1L << 62), -42L, -3L, -2L, -1L, 1L, 2L, 42L, Long.MAX_VALUE};
        for (final long receiver : receivers) {
            for (int shift = 0; shift <= Long.SIZE + 1; shift++) {
                final BigInteger expected = BigInteger.valueOf(receiver).shiftLeft(shift);
                final boolean overflow = expected.bitLength() >= Long.SIZE;
                final String message = receiver + " bitShift: " + shift;
                assertEquals(message, overflow, SqueakGuards.isLShiftLongOverflow(receiver, shift));
                final Object actual = runPrimitive(17, receiver, (long) shift);
                if (overflow) {
                    assertTrue(message, actual instanceof NativeObject);
                    assertEquals(message, expected, LargeIntegers.toBigInteger(image, (NativeObject) actual));
                } else {
                    assertEquals(message, expected.longValueExact(), actual);
                }
            }
        }
    }

    @Test
    public void testPrimStringReplaceCopiesInAscendingOrder() {
        /* An overlapping copy to higher indices repeats elements, as an element-wise loop does. */
        final NativeObject bytes = image.asByteArray(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        assertSame(bytes, runPrimitive(105, bytes, 3L, 8L, bytes, 1L));
        assertArrayEquals(new byte[]{1, 2, 1, 2, 1, 2, 1, 2}, bytes.getByteStorage());
        final NativeObject words = NativeObject.newNativeInts(image.bitmapClass, new int[]{1, 2, 3, 4, 5, 6, 7});
        runPrimitive(105, words, 4L, 7L, words, 1L);
        assertArrayEquals(new int[]{1, 2, 3, 1, 2, 3, 1}, words.getIntStorage());
        final ArrayObject longs = image.asArrayOfLongs(1L, 2L, 3L, 4L, 5L);
        runPrimitive(105, longs, 2L, 5L, longs, 1L);
        assertArrayEquals(new long[]{1L, 1L, 1L, 1L, 1L}, longs.getLongStorage());
        final ArrayObject objects = image.asArrayOfObjects(image.nilClass, image.arrayClass, NilObject.SINGLETON, NilObject.SINGLETON, NilObject.SINGLETON);
        runPrimitive(105, objects, 3L, 5L, objects, 1L);
        assertArrayEquals(new Object[]{image.nilClass, image.arrayClass, image.nilClass, image.arrayClass, image.nilClass}, objects.getObjectStorage());
        /* Copies to lower indices and copies that do not overlap are not affected. */
        final NativeObject lower = image.asByteArray(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        runPrimitive(105, lower, 1L, 6L, lower, 3L);
        assertArrayEquals(new byte[]{3, 4, 5, 6, 7, 8, 7, 8}, lower.getByteStorage());
        final NativeObject disjoint = image.asByteArray(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        runPrimitive(105, disjoint, 5L, 8L, disjoint, 1L);
        assertArrayEquals(new byte[]{1, 2, 3, 4, 1, 2, 3, 4}, disjoint.getByteStorage());
    }

    @Test
    public void testPrimStringReplaceChecksBoundsOfObjectArrays() {
        final ArrayObject objects = image.asArrayOfObjects(image.nilClass, image.arrayClass, image.nilClass);
        final ArrayObject replacement = image.asArrayOfObjects(image.arrayClass, image.arrayClass, image.arrayClass);
        /* An index that only fits after truncation to 32 bits is out of bounds. */
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(105, objects, 1L, 3L, replacement, (1L << 32) + 1));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(105, objects, (1L << 32) + 1, (1L << 32) + 3, replacement, 1L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(105, objects, 3L, 1L, replacement, 1L));
        assertSame(objects, runPrimitive(105, objects, 1L, 0L, replacement, 1L));
        assertSame(image.nilClass, objects.getObjectStorage()[0]);
    }
}
