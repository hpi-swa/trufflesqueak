/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.MiscPrimitivePlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

@SuppressWarnings("static-method")
public final class ObjectAccessPrimitivesTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int OBJECT_AT = 68;
    private static final int OBJECT_AT_PUT = 69;
    private static final int AT_PUT = 61;
    private static final int INST_VAR_AT = 73;
    private static final int INST_VAR_AT_PUT = 74;
    private static final int OBJECT_POINTS_TO = 132;
    private static final int SHALLOW_COPY = 148;
    private static final int COPY_OBJECT = 168;
    private static final int SLOT_AT = 173;
    private static final int SLOT_AT_PUT = 174;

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
    public void testAtPutChecksValuesStoredIntoMethodBytes() {
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 0x5C);
        final long firstByteIndex = (1 + 2) * Long.BYTES + 1;
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(AT_PUT, method, firstByteIndex, 256L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(AT_PUT, method, firstByteIndex, -1L));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(AT_PUT, method, firstByteIndex, 'a'));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(AT_PUT, method, firstByteIndex, 1.5));
        assertThrows(PrimitiveFailed.class, () -> runPrimitive(AT_PUT, method, firstByteIndex, NilObject.SINGLETON));
        assertEquals(0x5C, method.getBytes()[0]);
        assertEquals(255L, runPrimitive(AT_PUT, method, firstByteIndex, 255L));
        assertEquals((byte) 255, method.getBytes()[0]);
    }

    @Test
    public void testSlotAccessFailsForImmediates() {
        for (final Object immediate : new Object[]{3L, 'a', 1.5, BooleanObject.TRUE}) {
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(INST_VAR_AT, immediate, 1L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(INST_VAR_AT, NilObject.SINGLETON, immediate, 1L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(INST_VAR_AT_PUT, immediate, 1L, 2L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive3(INST_VAR_AT_PUT, NilObject.SINGLETON, immediate, 1L, 2L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(SLOT_AT, immediate, 1L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(SLOT_AT, NilObject.SINGLETON, immediate, 1L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive(SLOT_AT_PUT, immediate, 1L, 2L));
            assertThrows(PrimitiveFailed.class, () -> runPrimitive3(SLOT_AT_PUT, NilObject.SINGLETON, immediate, 1L, 2L));
        }
        final PointersObject object = new PointersObject(createFreshTestClass());
        assertEquals(42L, runPrimitive(INST_VAR_AT_PUT, object, 1L, 42L));
        assertEquals(42L, runPrimitive(INST_VAR_AT, object, 1L));
        assertEquals(43L, runPrimitive3(SLOT_AT_PUT, NilObject.SINGLETON, object, 2L, 43L));
        assertEquals(43L, runPrimitive(SLOT_AT, NilObject.SINGLETON, object, 2L));
    }

    @Test
    public void testShallowCopyOfImmediates() {
        final Primitive0 shallowCopy = (Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(SHALLOW_COPY, 1);
        /* Immediates are answered as is, the singletons nil, true, and false cannot be copied. */
        assertEquals(3L, shallowCopy.execute(null, 3L));
        assertEquals('a', shallowCopy.execute(null, 'a'));
        assertEquals(1.5, shallowCopy.execute(null, 1.5));
        assertThrows(PrimitiveFailed.class, () -> shallowCopy.execute(null, NilObject.SINGLETON));
        assertThrows(PrimitiveFailed.class, () -> shallowCopy.execute(null, BooleanObject.TRUE));
        assertThrows(PrimitiveFailed.class, () -> shallowCopy.execute(null, BooleanObject.FALSE));

        final PointersObject object = new PointersObject(createFreshTestClass());
        AbstractPointersObjectWriteNode.executeUncached(object, 0, 42L);
        final PointersObject copy = (PointersObject) shallowCopy.execute(null, object);
        assertNotSame(object, copy);
        assertEquals(42L, AbstractPointersObjectReadNode.executeUncached(copy, 0));
    }

    @Test
    public void testCopyObjectBetweenObjectsWithDifferentLayouts() {
        final ClassObject testClass = createFreshTestClass();
        final NativeObject symbol = newSymbol();

        /* The layout of source keeps a primitive location for the first slot. */
        final PointersObject source = new PointersObject(testClass);
        AbstractPointersObjectWriteNode.executeUncached(source, 0, 42L);
        AbstractPointersObjectWriteNode.executeUncached(source, 1, symbol);
        final PointersObject target = new PointersObject(testClass);
        AbstractPointersObjectWriteNode.executeUncached(target, 0, symbol);
        AbstractPointersObjectWriteNode.executeUncached(target, 2, 1.5);
        assertNotSame(source.getLayout(), target.getLayout());

        assertSame(target, runPrimitive(COPY_OBJECT, target, source));
        assertEquals(42L, AbstractPointersObjectReadNode.executeUncached(target, 0));
        assertSame(symbol, AbstractPointersObjectReadNode.executeUncached(target, 1));
        assertSame(NilObject.SINGLETON, AbstractPointersObjectReadNode.executeUncached(target, 2));
        assertEquals(42L, AbstractPointersObjectReadNode.executeUncached(source, 0));

        /* Copy from an object with the newer layout into an object with the older layout. */
        final PointersObject newer = new PointersObject(testClass);
        AbstractPointersObjectWriteNode.executeUncached(newer, 0, symbol);
        AbstractPointersObjectWriteNode.executeUncached(newer, 1, 7L);
        AbstractPointersObjectWriteNode.executeUncached(newer, 2, 'x');
        assertNotSame(source.getLayout(), newer.getLayout());
        assertSame(source, runPrimitive(COPY_OBJECT, source, newer));
        assertSame(symbol, AbstractPointersObjectReadNode.executeUncached(source, 0));
        assertEquals(7L, AbstractPointersObjectReadNode.executeUncached(source, 1));
        assertEquals('x', AbstractPointersObjectReadNode.executeUncached(source, 2));
        for (int i = 3; i < source.getNumSlots(); i++) {
            assertSame(NilObject.SINGLETON, AbstractPointersObjectReadNode.executeUncached(source, i));
        }
    }

    @Test
    public void testObjectPointsToComparesImmediatesByValue() {
        final NativeObject symbol = newSymbol();
        final PointersObject object = new PointersObject(createFreshTestClass());
        /* Store other values first to end up with immediates in object locations. */
        for (int i = 0; i < 6; i++) {
            AbstractPointersObjectWriteNode.executeUncached(object, i, symbol);
        }
        AbstractPointersObjectWriteNode.executeUncached(object, 0, boxed(1000L));
        AbstractPointersObjectWriteNode.executeUncached(object, 1, 2.5);
        AbstractPointersObjectWriteNode.executeUncached(object, 2, 'c');
        AbstractPointersObjectWriteNode.executeUncached(object, 3, BooleanObject.TRUE);
        AbstractPointersObjectWriteNode.executeUncached(object, 4, 2000L);
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, boxed(1000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, boxed(2000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, 2.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, 'c'));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, BooleanObject.TRUE));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, symbol));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, object, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, object, boxed(1001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, object, 0L));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, object, 3.5));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, object, 'd'));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, object, BooleanObject.FALSE));

        final ArrayObject array = image.asArrayOfObjects(boxed(1000L), symbol, 2.5, 'c');
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, array, boxed(1000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, array, 2.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, array, 'c'));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, array, symbol));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, array, boxed(1001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, array, NilObject.SINGLETON));

        final long header = makeHeaderWord(0, 0, 4, false, false);
        final CompiledCodeObject method = makeMethod(header, new Object[]{boxed(1000000L), 3.75}, 0x5C);
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, method, boxed(1000000L)));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, method, 3.75));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, method, nilClassBinding));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, method, boxed(1000001L)));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, method, symbol));
    }

    @Test
    public void testObjectPointsToDoesNotFindNilTagsOfArrays() {
        final ArrayObject longs = image.asArrayOfLongs(1L, ArrayObject.LONG_NIL_TAG, 3L);
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, longs, 3L));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, longs, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, longs, ArrayObject.LONG_NIL_TAG));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, longs, 2L));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, image.asArrayOfLongs(1L, 2L), NilObject.SINGLETON));

        final ArrayObject doubles = ArrayObject.createWithStorage(image.arrayClass, new double[]{1.5, ArrayObject.DOUBLE_NIL_TAG});
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, doubles, 1.5));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, doubles, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, doubles, ArrayObject.DOUBLE_NIL_TAG));

        final ArrayObject chars = ArrayObject.createWithStorage(image.arrayClass, new char[]{'a', ArrayObject.CHAR_NIL_TAG});
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, chars, 'a'));
        assertEquals(BooleanObject.TRUE, runPrimitive(OBJECT_POINTS_TO, chars, NilObject.SINGLETON));
        assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, chars, ArrayObject.CHAR_NIL_TAG));
    }

    @Test
    public void testObjectPointsToOfObjectsWithoutPointers() {
        for (final Object receiver : new Object[]{3L, 'a', 1.5, BooleanObject.TRUE, NilObject.SINGLETON, image.asByteArray(new byte[]{1, 2, 3}), image.asByteString("abc")}) {
            assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, receiver, 3L));
            assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, receiver, 1L));
            assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, receiver, 97L));
            assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, receiver, 'a'));
            assertEquals(BooleanObject.FALSE, runPrimitive(OBJECT_POINTS_TO, receiver, NilObject.SINGLETON));
        }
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

    private static Long boxed(final long value) {
        /* A new box each time: immediates must not be compared by the identity of their boxes. */
        return Long.valueOf(value);
    }

    private static NativeObject newSymbol() {
        return NativeObject.newNativeBytes(image.getByteSymbolClass(), MiscUtils.stringToBytes("symbol"));
    }

    private static Object runPrimitive3(final int primCode, final Object rcvr, final Object arg1, final Object arg2, final Object arg3) {
        return ((Primitive3) PrimitiveNodeFactory.getOrCreateIndexed(primCode, 4)).execute(null, rcvr, arg1, arg2, arg3);
    }

    private static ClassObject createFreshTestClass() {
        final ClassObject dummyClass = new ClassObject(image);
        dummyClass.setFormat(65542L /* `Morph format` */ | 24 /* + 24 slot = 30 slots in total. */);
        dummyClass.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        return dummyClass;
    }
}
