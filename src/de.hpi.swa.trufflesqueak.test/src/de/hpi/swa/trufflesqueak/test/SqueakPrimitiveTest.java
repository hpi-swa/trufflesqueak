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
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.interop.WrapToSqueakNode;
import de.hpi.swa.trufflesqueak.io.SqueakIOConstants;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.nodes.plugins.MiscPrimitivePluginFactory;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4;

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
    public void testPrimFindSubstring() {
        final byte[] asciiOrder = new byte[256];
        final byte[] caseInsensitiveOrder = new byte[256];
        final byte[] caseSensitiveOrder = new byte[256];
        final byte[] collapsingOrder = new byte[256]; /* Relates 'a', 'b', and 'c': not searchable with OR masks. */
        for (int i = 0; i < 256; i++) {
            asciiOrder[i] = (byte) i;
            caseInsensitiveOrder[i] = (byte) ('a' <= i && i <= 'z' ? i - 32 : i);
            caseSensitiveOrder[i] = (byte) (255 - i);
            collapsingOrder[i] = (byte) ('a' <= i && i <= 'c' ? 'a' : i);
        }
        final byte[] body = "Hello World, hello again! ABC abc aBc \u00c9t\u00e9".getBytes(StandardCharsets.ISO_8859_1);
        final String[] keys = {"hello", "HELLO", "o W", "abc", "ABC", "bbb", "\u00e9", "\u00c9", "", "!", "Hello World, hello again! ABC abc aBc \u00c9t\u00e9!", "again"};
        for (final byte[] table : new byte[][]{asciiOrder, caseInsensitiveOrder, caseSensitiveOrder, collapsingOrder}) {
            final NativeObject matchTable = image.asByteArray(table);
            for (final String key : keys) {
                final byte[] keyBytes = key.getBytes(StandardCharsets.ISO_8859_1);
                for (long start = -1; start <= body.length + 1; start++) {
                    final Primitive4 node = (Primitive4) MiscPrimitivePluginFactory.PrimFindSubstringNodeFactory.getInstance().createNode();
                    assertEquals(key + " from " + start, findSubstring(keyBytes, body, start, table),
                                    node.execute(null, NilObject.SINGLETON, image.asByteArray(keyBytes), image.asByteArray(body), start, matchTable));
                }
            }
        }
        /* Changing the table in place must not leave a stale specialization behind. */
        final Primitive4 node = (Primitive4) MiscPrimitivePluginFactory.PrimFindSubstringNodeFactory.getInstance().createNode();
        final NativeObject matchTable = image.asByteArray(asciiOrder.clone());
        assertEquals(0L, node.execute(null, NilObject.SINGLETON, image.asByteArray(new byte[]{'H'}), image.asByteArray(new byte[]{'a', 'h'}), 1L, matchTable));
        matchTable.setByte('h', (byte) 'H');
        assertEquals(2L, node.execute(null, NilObject.SINGLETON, image.asByteArray(new byte[]{'H'}), image.asByteArray(new byte[]{'a', 'h'}), 1L, matchTable));
    }

    private static long findSubstring(final byte[] key, final byte[] body, final long start, final byte[] table) {
        if (key.length == 0) {
            return 0L;
        }
        for (long i = Math.max(start - 1, 0); i <= body.length - key.length; i++) {
            boolean matches = true;
            for (int k = 0; k < key.length && matches; k++) {
                matches = table[body[(int) i + k] & 0xFF] == table[key[k] & 0xFF];
            }
            if (matches) {
                return i + 1;
            }
        }
        return 0L;
    }

    @Test
    public void testPrimIndexOfAsciiInString() {
        final byte[] bytes = "abcabc\u00ff".getBytes(StandardCharsets.ISO_8859_1);
        final NativeObject string = image.asByteArray(bytes);
        final Primitive3 node = (Primitive3) MiscPrimitivePluginFactory.PrimIndexOfAsciiInStringNodeFactory.getInstance().createNode();
        assertEquals(2L, node.execute(null, NilObject.SINGLETON, (long) 'b', string, 1L));
        assertEquals(5L, node.execute(null, NilObject.SINGLETON, (long) 'b', string, 3L));
        assertEquals(0L, node.execute(null, NilObject.SINGLETON, (long) 'b', string, 6L));
        assertEquals(7L, node.execute(null, NilObject.SINGLETON, 255L, string, 1L));
        assertEquals(0L, node.execute(null, NilObject.SINGLETON, (long) 'a', string, 8L));
        assertEquals(0L, node.execute(null, NilObject.SINGLETON, (long) 'a', string, 1L << 40));
        assertEquals(0L, node.execute(null, NilObject.SINGLETON, (long) 'z', string, 1L));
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
}
