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
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.VariablePointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS_DESCRIPTION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.METHOD_DICT;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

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
    public void testPerformInSuperclassRechecksInheritance() {
        final ClassObject classA = setupMeta(new ClassObject(image), null, 0L, "A");
        final ClassObject classB = setupMeta(new ClassObject(image), classA, 0L, "B");
        final NativeObject selector = asByteSymbol("answer");
        // A>>#answer ^1 (0 <76> pushConstant: 1, 1 <7C> returnTop)
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, true), new Object[0], 0x76, 0x7C);
        final ClassObject methodDictClass = new ClassObject(image, image.metaClass, 0);
        methodDictClass.setFormat(METHOD_DICT.NAMES);
        final VariablePointersObject methodDict = new VariablePointersObject(methodDictClass, methodDictClass.getLayout(), 1);
        methodDict.putIntoVariablePart(0, selector);
        methodDict.instVarAtPut0Slow(METHOD_DICT.VALUES, image.asArrayOfObjects(method));
        classA.setMethodDict(methodDict);

        final PointersObject receiver = new PointersObject(classB);
        final ArrayObject noArguments = image.asArrayOfObjects();
        final Primitive3 perform = (Primitive3) PrimitiveNodeFactory.getOrCreateIndexed(100, 4); // perform:withArguments:inSuperclass:
        assertEquals(1L, perform.execute(image.externalSenderFrame, receiver, selector, noArguments, classA));
        classB.setSuperclass(null); // The receiver no longer inherits from A.
        assertThrows(PrimitiveFailed.class, () -> perform.execute(image.externalSenderFrame, receiver, selector, noArguments, classA));
    }

    @Test
    public void testPrimCompareIntegersAndFloatsExactly() {
        /* Header flags of Squeak images (bit 0x100 is not set) enable mixed comparisons. */
        image.flags.initialize(1, 4, 0, 0);
        assertTrue(image.flags.numericPrimsMixComparison());
        /* 2^63 is larger than all SmallIntegers, although maxVal converted to a Float is 2^63. */
        final double twoRaisedTo63 = 0x1p63;
        final boolean[] maxValComparedTo = {true, false, true, false, false, true};
        final boolean[] comparedToMaxVal = {false, true, false, true, false, true};
        for (int i = 0; i < maxValComparedTo.length; i++) {
            assertEquals("primitive " + (3 + i), maxValComparedTo[i], runPrimitive(3 + i, Long.MAX_VALUE, twoRaisedTo63));
            assertEquals("primitive " + (43 + i), comparedToMaxVal[i], runPrimitive(43 + i, FloatObject.valueOf(twoRaisedTo63), Long.MAX_VALUE));
            assertEquals("primitive " + (543 + i), comparedToMaxVal[i], runPrimitive(543 + i, twoRaisedTo63, Long.MAX_VALUE));
        }
        /* -2^63 is minVal. */
        final boolean[] equal = {false, false, true, true, true, false};
        for (int i = 0; i < equal.length; i++) {
            assertEquals("primitive " + (3 + i), equal[i], runPrimitive(3 + i, Long.MIN_VALUE, -twoRaisedTo63));
            assertEquals("primitive " + (543 + i), equal[i], runPrimitive(543 + i, -twoRaisedTo63, Long.MIN_VALUE));
        }
        /* Integers that cannot be represented as a Float are not equal to the closest Float. */
        assertTrue((boolean) runPrimitive(4, (1L << 53) + 1, 0x1p53));
        assertFalse((boolean) runPrimitive(7, (1L << 53) + 1, 0x1p53));
        assertTrue((boolean) runPrimitive(543, 0x1p53, (1L << 53) + 1));
    }

    @Test
    public void testPrimArithmeticWithLargeIntegersThatAreNotNormalized() {
        final NativeObject five = NativeObject.newNativeBytes(image.largePositiveIntegerClass, new byte[]{5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        final NativeObject minusFive = NativeObject.newNativeBytes(image.largeNegativeIntegerClass, new byte[]{5, 0, 0, 0, 0, 0, 0, 0});
        final NativeObject zero = NativeObject.newNativeBytes(image.largePositiveIntegerClass, new byte[16]);
        final NativeObject large = LargeIntegers.toNativeObject(image, BigInteger.ONE.shiftLeft(80));
        /* SmallInteger receivers. */
        assertTrue((boolean) runPrimitive(7, 5L, five));
        assertTrue((boolean) runPrimitive(7, -5L, minusFive));
        assertFalse((boolean) runPrimitive(7, 5L, minusFive));
        assertTrue((boolean) runPrimitive(3, 4L, five));
        assertFalse((boolean) runPrimitive(3, 7L, five));
        assertTrue((boolean) runPrimitive(4, -4L, minusFive));
        assertEquals(2L, runPrimitive(11, 7L, five));
        assertEquals(-3L, runPrimitive(11, 7L, minusFive));
        assertEquals(1L, runPrimitive(12, 7L, five));
        assertEquals(-2L, runPrimitive(12, 7L, minusFive));
        assertEquals(-1L, runPrimitive(13, 7L, minusFive));
        assertEquals(5L, runPrimitive(14, 7L, five));
        assertEquals(3L, runPrimitive(14, 7L, minusFive));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(11, 7L, zero));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(12, 7L, zero));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(13, 7L, zero));
        /* LargeInteger receivers. */
        assertEquals(10L, runPrimitive(21, five, five));
        assertEquals(0L, runPrimitive(22, five, 5L));
        assertTrue((boolean) runPrimitive(23, five, 7L));
        assertFalse((boolean) runPrimitive(23, five, 4L));
        assertTrue((boolean) runPrimitive(23, minusFive, -4L));
        assertTrue((boolean) runPrimitive(27, five, 5L));
        assertFalse((boolean) runPrimitive(27, minusFive, 5L));
        assertFalse((boolean) runPrimitive(28, minusFive, -5L));
        assertTrue((boolean) runPrimitive(28, five, 6L));
        assertEquals(-25L, runPrimitive(29, five, minusFive));
        assertEquals(BigInteger.ONE.shiftLeft(80).divide(BigInteger.valueOf(5)), LargeIntegers.toBigInteger(image, (NativeObject) runPrimitive(32, large, five)));
        assertEquals(1L, runPrimitive(31, large, five));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(20, large, zero));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(31, large, zero));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(32, large, zero));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(33, large, zero));
    }

    @Test
    public void testPrimDivideMinValByLargeIntegers() {
        final NativeObject twoRaisedTo63 = LargeIntegers.toNativeObject(image, BigInteger.ONE.shiftLeft(63));
        final NativeObject twoRaisedTo64 = LargeIntegers.toNativeObject(image, BigInteger.ONE.shiftLeft(64));
        assertEquals(-1L, runPrimitive(13, Long.MIN_VALUE, twoRaisedTo63));
        assertEquals(-1L, runPrimitive(12, Long.MIN_VALUE, twoRaisedTo63));
        assertEquals(0L, runPrimitive(11, Long.MIN_VALUE, twoRaisedTo63));
        assertEquals(0L, runPrimitive(13, Long.MIN_VALUE, twoRaisedTo64));
        assertEquals(-1L, runPrimitive(12, Long.MIN_VALUE, twoRaisedTo64));
        assertEquals(0L, runPrimitive(13, Long.MIN_VALUE + 1, twoRaisedTo63));
        assertEquals(0L, runPrimitive(13, Long.MAX_VALUE, twoRaisedTo63));
    }

    @Test
    public void testPrimBitShiftFailsIfResultIsNotRepresentable() {
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(17, 1L, (long) Integer.MAX_VALUE));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(17, 1L, Long.MAX_VALUE));
        assertEquals(0L, runPrimitive(17, 0L, Long.MAX_VALUE));
        assertEquals(0L, runPrimitive(17, 1L, Long.MIN_VALUE));
        assertEquals(-1L, runPrimitive(17, -1L, Long.MIN_VALUE));
    }

    @Test
    public void testPrimFloatExponentOfZero() {
        assertEquals(-1L, ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(553, 1)).execute(null, 0.0));
        assertEquals(-1L, ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(553, 1)).execute(null, -0.0));
        assertEquals(0L, ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(553, 1)).execute(null, 1.5));
        assertEquals(-1L, ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(553, 1)).execute(null, 0.5));
    }

    @Test
    public void testPrimLogNBoxesResultsThatAreNotSmallFloats() {
        final Object result = ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(58, 1)).execute(null, FloatObject.valueOf(-Double.MIN_VALUE));
        assertTrue(result instanceof final FloatObject f && f.isNaN());
        assertEquals(Math.log(Double.MIN_VALUE), ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(58, 1)).execute(null, FloatObject.valueOf(Double.MIN_VALUE)));
    }

    @Test
    public void testObjectPointsToComparesImmediatesByValue() {
        final NativeObject symbol = asByteSymbol("symbol");
        final ClassObject testClass = new ClassObject(image);
        testClass.setFormat(65542L /* `Morph format` */ | 24 /* + 24 slot = 30 slots in total. */);
        testClass.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        final PointersObject object = new PointersObject(testClass);
        /* Store other values first to end up with immediates in object locations. */
        for (int i = 0; i < 6; i++) {
            AbstractPointersObjectWriteNode.executeUncached(object, i, symbol);
        }
        AbstractPointersObjectWriteNode.executeUncached(object, 0, boxed(1000L));
        AbstractPointersObjectWriteNode.executeUncached(object, 1, 2.5);
        AbstractPointersObjectWriteNode.executeUncached(object, 2, 'c');
        AbstractPointersObjectWriteNode.executeUncached(object, 3, BooleanObject.TRUE);
        AbstractPointersObjectWriteNode.executeUncached(object, 4, 2000L);
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, boxed(1000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, boxed(2000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, 2.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, 'c'));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, BooleanObject.TRUE));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, symbol));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, object, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, object, boxed(1001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, object, 0L));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, object, 3.5));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, object, 'd'));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, object, BooleanObject.FALSE));

        final ArrayObject array = image.asArrayOfObjects(boxed(1000L), symbol, 2.5, 'c');
        assertEquals(BooleanObject.TRUE, runPrimitive(132, array, boxed(1000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, array, 2.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, array, 'c'));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, array, symbol));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, array, boxed(1001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, array, NilObject.SINGLETON));

        final long header = makeHeaderWord(0, 0, 4, false, false);
        final CompiledCodeObject method = makeMethod(header, new Object[]{boxed(1000000L), 3.75}, 0x5C);
        assertEquals(BooleanObject.TRUE, runPrimitive(132, method, boxed(1000000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, method, 3.75));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, method, nilClassBinding));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, method, boxed(1000001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, method, symbol));
    }

    @Test
    public void testObjectPointsToDoesNotFindNilTagsOfArrays() {
        final ArrayObject longs = image.asArrayOfLongs(1L, ArrayObject.LONG_NIL_TAG, 3L);
        assertEquals(BooleanObject.TRUE, runPrimitive(132, longs, 3L));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, longs, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, longs, ArrayObject.LONG_NIL_TAG));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, longs, 2L));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, image.asArrayOfLongs(1L, 2L), NilObject.SINGLETON));

        final ArrayObject doubles = ArrayObject.createWithStorage(image.arrayClass, new double[]{1.5, ArrayObject.DOUBLE_NIL_TAG});
        assertEquals(BooleanObject.TRUE, runPrimitive(132, doubles, 1.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, doubles, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, doubles, ArrayObject.DOUBLE_NIL_TAG));

        final ArrayObject chars = ArrayObject.createWithStorage(image.arrayClass, new char[]{'a', ArrayObject.CHAR_NIL_TAG});
        assertEquals(BooleanObject.TRUE, runPrimitive(132, chars, 'a'));
        assertEquals(BooleanObject.TRUE, runPrimitive(132, chars, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(132, chars, ArrayObject.CHAR_NIL_TAG));
    }

    @Test
    public void testObjectPointsToOfObjectsWithoutPointers() {
        for (final Object receiver : new Object[]{3L, 'a', 1.5, BooleanObject.TRUE, NilObject.SINGLETON, image.asByteArray(new byte[]{1, 2, 3}), image.asByteString("abc")}) {
            assertEquals(BooleanObject.FALSE, runPrimitive(132, receiver, 3L));
            assertEquals(BooleanObject.FALSE, runPrimitive(132, receiver, 1L));
            assertEquals(BooleanObject.FALSE, runPrimitive(132, receiver, 97L));
            assertEquals(BooleanObject.FALSE, runPrimitive(132, receiver, 'a'));
            assertEquals(BooleanObject.FALSE, runPrimitive(132, receiver, NilObject.SINGLETON));
        }
    }

    private static Long boxed(final long value) {
        /* A new box each time: immediates must not be compared by the identity of their boxes. */
        return Long.valueOf(value);
    }
}
