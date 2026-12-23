/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.TimeZone;

import org.junit.Test;

import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.InvalidArrayIndexException;

import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants.ObjectHeader;
import de.hpi.swa.trufflesqueak.image.SqueakImageReader;
import de.hpi.swa.trufflesqueak.interop.JavaObjectWrapper;
import de.hpi.swa.trufflesqueak.interop.SqueakLanguageView;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractDecoder.ShadowBlockParams;
import de.hpi.swa.trufflesqueak.nodes.interpreter.DecoderSistaV1;
import de.hpi.swa.trufflesqueak.nodes.interpreter.DecoderV3PlusClosures;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

@SuppressWarnings("static-method")
public final class SqueakMiscellaneousTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final String ALL_BYTECODES_EXPECTED_RESULT = String.join("\n", "1 <8B 1F 00> callPrimitive: 31",
                    "2 <1F> pushTemp: 15",
                    "3 <20> pushConstant: 'someSelector'",
                    "4 <43> pushLitVar: #UndefinedObject => UndefinedObject",
                    "5 <60> popIntoRcvr: 0",
                    "6 <61> popIntoRcvr: 1",
                    "7 <62> popIntoRcvr: 2",
                    "8 <63> popIntoRcvr: 3",
                    "9 <67> popIntoRcvr: 7",
                    "10 <6F> popIntoTemp: 7",
                    "11 <70> self",
                    "12 <71> pushConstant: true",
                    "13 <72> pushConstant: false",
                    "14 <73> pushConstant: nil",
                    "15 <74> pushConstant: -1",
                    "16 <75> pushConstant: 0",
                    "17 <76> pushConstant: 1",
                    "18 <77> pushConstant: 2",
                    "19 <7E> unknown: 126",
                    "20 <7F> unknown: 127",
                    "21 <80 1F> pushRcvr: 31",
                    "22 <81 1F> storeIntoRcvr: 31",
                    "23 <82 1F> popIntoRcvr: 31",
                    "24 <83 20> send: 'someSelector'",
                    "25 <84 1F 01> send: 'someOtherSelector'",
                    "26 <85 20> sendSuper: 'someSelector'",
                    "27 <86 01> send: 'someOtherSelector'",
                    "28 <87> pop",
                    "29 <88> dup",
                    "30 <89> pushThisContext:",
                    "31 <8A 1F> push: (Array new: 31)",
                    "32 <0F> pushRcvr: 15",
                    "33 <8C 1F 37> pushTemp: 31 inVectorAt: 55",
                    "34 <8D 1F 37> storeIntoTemp: 31 inVectorAt: 55",
                    "35 <8E 1F 37> popIntoTemp: 31 inVectorAt: 55",
                    "36 <8F 1F 3F 7F> closureNumCopied: 1 numArgs: 15 bytes 56 to 16311",
                    "37  <97> jumpTo: 8",
                    "38  <9F> jumpFalse: 8",
                    "39  <A7 1F> jumpTo: 799",
                    "40  <AB 1F> jumpTrue: 799",
                    "41  <AF 1F> jumpFalse: 799",
                    "42  <7D> blockReturn",
                    "43 <B0> send: +",
                    "44 <B1> send: -",
                    "45 <B2> send: <",
                    "46 <B3> send: >",
                    "47 <B4> send: <=",
                    "48 <B5> send: >=",
                    "49 <B6> send: =",
                    "50 <B7> send: ~=",
                    "51 <B8> send: *",
                    "52 <B9> send: /",
                    "53 <BA> send: \\",
                    "54 <BB> send: @",
                    "55 <BC> send: bitShift:",
                    "56 <BD> send: //",
                    "57 <BE> send: bitAnd:",
                    "58 <BF> send: bitOr:",
                    "59 <C0> send: at:",
                    "60 <C1> send: at:put:",
                    "61 <C2> send: size",
                    "62 <C3> send: next",
                    "63 <C4> send: nextPut:",
                    "64 <C5> send: atEnd",
                    "65 <C6> send: ==",
                    "66 <C7> send: class",
                    "67 <C8> send: ~~",
                    "68 <C9> send: value",
                    "69 <CA> send: value:",
                    "70 <CB> send: do:",
                    "71 <CC> send: new",
                    "72 <CD> send: new:",
                    "73 <CE> send: x",
                    "74 <CF> send: y",
                    "75 <D0> send: 'someSelector'",
                    "76 <E1> send: 'someOtherSelector'",
                    "77 <F0> send: 'someSelector'",
                    "78 <78> returnSelf",
                    "79 <79> return: true",
                    "80 <7A> return: false",
                    "81 <7B> return: nil",
                    "82 <7C> returnTop");

    @Test
    public void testSource() {
        final int header = 14548994; // header with numTemp=55
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final CompiledCodeObject code = makeMethod(header, literals, 0x70, 0x68, 0x10, 0x8F, 0x10, 0x00, 0x02, 0x10, 0x7D, 0xC9, 0x7C);
        final CharSequence source = DecoderV3PlusClosures.SINGLETON.decodeToString(code);
        assertEquals(String.join("\n",
                        "1 <70> self",
                        "2 <68> popIntoTemp: 0",
                        "3 <10> pushTemp: 0",
                        "4 <8F 10 00 02> closureNumCopied: 1 numArgs: 0 bytes 7 to 9",
                        "5  <10> pushTemp: 0",
                        "6  <7D> blockReturn",
                        "7 <C9> send: value",
                        "8 <7C> returnTop"), source);
    }

    @Test
    public void testSourceAllBytecodes() {
        final Object[] literals = {image.asByteString("someSelector"), image.asByteString("someOtherSelector"), 63, nilClassBinding};
        final long header = makeHeaderWord(0, 0, literals.length, false, true);
        final CompiledCodeObject code = makeMethod(header, literals,
                        139, 31, 0,
                        31, 32, 67, 96, 97, 98, 99, 103, 111, 112, 113, 114, 115, 116,
                        117, 118, 119, 126, 127,
                        128, 31,
                        129, 31,
                        130, 31,
                        131, 32,
                        132, 31, 1,
                        133, 32,
                        134, 1,
                        135,
                        136,
                        137,
                        138, 31,
                        15,
                        140, 31, CONTEXT.LARGE_FRAMESIZE - 1,
                        141, 31, CONTEXT.LARGE_FRAMESIZE - 1,
                        142, 31, CONTEXT.LARGE_FRAMESIZE - 1,
                        143, 31, 63, 127,
                        151,
                        159,
                        167, 31,
                        171, 31,
                        175, 31,
                        125,
                        176, 177, 178, 179, 180, 181, 182, 183, 184, 185, 186, 187, 188,
                        189, 190, 191, 192, 193, 194, 195, 196, 197, 198, 199, 200, 201,
                        202, 203, 204, 205, 206, 207, 208, 225, 240,
                        /* The first return that no branch or block jumps over ends a method. */
                        120, 121, 122, 123, 124);
        final CharSequence source = DecoderV3PlusClosures.SINGLETON.decodeToString(code);
        assertEquals(ALL_BYTECODES_EXPECTED_RESULT, source);
    }

    @Test
    public void testFloatDecoding() {
        SqueakImageChunk chunk = newFloatChunk(UnsafeUtils.toBytes(new int[]{0, 1072693248}));
        assertEquals(1.0, (double) chunk.asObject(), 0);

        chunk = newFloatChunk(UnsafeUtils.toBytes(new int[]{(int) 2482401462L, 1065322751}));
        assertEquals(0.007699011184197404, (double) chunk.asObject(), 0);

        chunk = newFloatChunk(UnsafeUtils.toBytes(new int[]{876402988, 1075010976}));
        assertEquals(4.841431442464721, (double) chunk.asObject(), 0);

        chunk = newFloatChunk(UnsafeUtils.toBytes(new int[]{0, (int) 4294443008L}));
        final Object nan = chunk.asObject();
        assertTrue(nan instanceof final FloatObject o && o.isNaN());
    }

    @Test
    public void testFloatChunkCaching() {
        for (final double value : new double[]{0.0, -0.0, 1.25, Double.MIN_NORMAL, Double.MAX_VALUE, Double.MIN_VALUE, -Double.MIN_VALUE, Math.nextDown(Double.MIN_NORMAL),
                        Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NaN}) {
            final SqueakImageChunk chunk = newFloatChunk(UnsafeUtils.toBytes(new long[]{Double.doubleToRawLongBits(value)}));
            final Object object = chunk.asObject();
            assertSame(object, chunk.asObject());
            if (Double.isFinite(value) && (value == 0 || Math.abs(value) >= Double.MIN_NORMAL)) {
                assertEquals(Double.doubleToRawLongBits(value), Double.doubleToRawLongBits((double) object));
            } else {
                /* NaN, infinities, and subnormal doubles are always boxed. */
                assertTrue(object instanceof final FloatObject o && Double.doubleToRawLongBits(o.getValue()) == Double.doubleToRawLongBits(value));
            }
        }
    }

    private static SqueakImageChunk newFloatChunk(final byte[] data) {
        final SqueakImageChunk chunk = new SqueakImageChunk(
                        new SqueakImageReader(image),
                        ObjectHeader.getHeader(0, 3833906, 10, 34),
                        data // 2 words
        );
        chunk.setSqueakClass(image.floatClass);
        return chunk;
    }

    @Test
    public void testSistaV1ExtendedBlockSizeDecoder() {
        /*
         * EXT_B sequence for 0x8765 (34661): 225, 0, 225, 135, 225, 101. Followed by
         * EXT_PUSH_CLOSURE (250) with byteA=192 and byteB=42. byteA=192 (11000000 in binary)
         * encodes that there are 3 extensions (192 >> 6 == 3), 0 args, and 0 copied values.
         */
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final long header = makeHeaderWord(0, 0, 2, false, true);

        final CompiledCodeObject code = makeMethod(header, literals,
                        225, 0, 225, 135, 225, 101, 250, 192, 42);

        // shadowBlockIndex is the index immediately following the closure creation bytecode
        final int shadowBlockIndex = 9;

        final ShadowBlockParams params = DecoderSistaV1.SINGLETON.decodeShadowBlock(code, shadowBlockIndex);

        // Expected block size: (34661 << 8) | 42 = 8873258
        // If the leading zero bug is present, this would incorrectly yield -7903958
        assertEquals(8873258, params.blockSize());
        assertEquals(0, params.numArgs());
        assertEquals(0, params.numCopied());
    }

    public static class HostBase {
        public int value = 1;
    }

    public static final class HostSub extends HostBase {
        @SuppressWarnings("hiding") public int value = 2;
    }

    @Test
    public void testHostFieldOfSubclassHidesSuperclassField() throws Exception {
        assertEquals(2L, InteropLibrary.getUncached().readMember(JavaObjectWrapper.wrap(new HostSub()), "value"));
    }

    @Test
    public void testLanguageViewOfValueFromOtherLanguage() {
        // Truffle requests language views for primitives and values of other languages (here: host).
        final Object hostObject = image.env.asGuestValue(new Object());
        assertTrue(InteropLibrary.getUncached().hasLanguageId(SqueakLanguageView.create(hostObject)));
    }

    @Test
    public void testLanguageViewDisplayStringWithoutSideEffects() {
        assertEquals("42", InteropLibrary.getUncached().toDisplayString(SqueakLanguageView.create(42L), false));
    }

    @Test
    public void testHostArrayIndexBeyondIntRange() throws Exception {
        final InteropLibrary lib = InteropLibrary.getUncached();
        final Object array = JavaObjectWrapper.wrap(new long[]{1, 2, 3});
        assertEquals(2L, lib.readArrayElement(array, 1));
        assertThrows(InvalidArrayIndexException.class, () -> lib.readArrayElement(array, 1L << 32));
        assertThrows(InvalidArrayIndexException.class, () -> lib.writeArrayElement(array, (1L << 32) + 1, 4L));
    }

    @Test
    public void testLocalTimeFollowsTimeZoneRules() {
        final TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
            final long winter = 1767225600L; // 2026-01-01T00:00:00Z
            final long summer = 1782864000L; // 2026-07-01T00:00:00Z
            assertEquals(winter + MiscUtils.EPOCH_DELTA_SECONDS + 3600, MiscUtils.toSqueakSecondsLocal(winter));
            assertEquals(summer + MiscUtils.EPOCH_DELTA_SECONDS + 7200, MiscUtils.toSqueakSecondsLocal(summer));
            assertEquals(MiscUtils.toSqueakMicrosecondsUTC(summer * 1_000_000L) + 7200_000_000L, MiscUtils.toSqueakMicrosecondsLocal(summer * 1_000_000L));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    public void testFlushedMethodCacheEntriesReleaseTheirClass() {
        final NativeObject selector = NativeObject.newNativeBytes(image.getByteSymbolClass(), MiscUtils.stringToBytes("someSelector"));
        final MethodCacheEntry entry = image.findMethodCacheEntry(image.nilClass, selector);
        assertSame(image.nilClass, entry.getClassObject());
        assertSame(selector, entry.getSelector());
        image.flushMethodCache();
        assertNull(entry.getClassObject());
        assertNull(entry.getSelector());
        assertNull(entry.getResult());
        /* The slot can be found and reused again afterwards. */
        assertSame(image.nilClass, image.findMethodCacheEntry(image.nilClass, selector).getClassObject());
    }
}
