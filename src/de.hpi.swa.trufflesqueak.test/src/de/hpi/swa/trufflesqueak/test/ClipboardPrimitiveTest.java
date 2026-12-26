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

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;

@SuppressWarnings("static-method")
public final class ClipboardPrimitiveTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int PRIMITIVE_CLIPBOARD_TEXT = 141;

    @Test
    public void testHeadlessClipboardCopiesText() {
        final Object receiver = NilObject.SINGLETON;
        final NativeObject text = image.asByteString("hello");
        assertSame(receiver, runPrimitive(PRIMITIVE_CLIPBOARD_TEXT, receiver, text));
        text.getByteStorage()[0] = 'J';
        final NativeObject first = getClipboardText();
        assertNotSame(text, first);
        assertSame(image.byteStringClass, first.getSqueakClass());
        assertEquals("hello", first.asStringUnsafe());
        first.getByteStorage()[0] = 'X';
        assertNotSame(first, getClipboardText());
        assertEquals("hello", getClipboardText().asStringUnsafe());
    }

    @Test
    public void testHeadlessClipboardAnswersStrings() {
        final Object receiver = NilObject.SINGLETON;
        for (final NativeObject bytes : new NativeObject[]{NativeObject.newNativeBytes(image.getByteSymbolClass(), new byte[]{'s', 'y', 'm'}), image.asByteArray(new byte[]{'s', 'y', 'm'})}) {
            assertSame(receiver, runPrimitive(PRIMITIVE_CLIPBOARD_TEXT, receiver, bytes));
            final NativeObject text = getClipboardText();
            assertNotSame(bytes, text);
            assertSame(image.byteStringClass, text.getSqueakClass());
            assertEquals("sym", text.asStringUnsafe());
        }
    }

    private static NativeObject getClipboardText() {
        return (NativeObject) ((Primitive0) PrimitiveNodeFactory.getOrCreateIndexed(PRIMITIVE_CLIPBOARD_TEXT, 1)).execute(null, NilObject.SINGLETON);
    }
}
