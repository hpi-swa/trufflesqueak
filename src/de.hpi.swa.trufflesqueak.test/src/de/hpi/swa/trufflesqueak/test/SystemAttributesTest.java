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

@SuppressWarnings("static-method")
public final class SystemAttributesTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int PRIMITIVE_GET_ATTRIBUTE = 149;

    @Test
    public void testIndexIsNotTruncated() {
        assertSame(NilObject.SINGLETON, getAttribute((1L << 32) + 1));
        assertSame(NilObject.SINGLETON, getAttribute((1L << 32) + 1001));
        assertSame(NilObject.SINGLETON, getAttribute(1L << 62));
        assertSame(NilObject.SINGLETON, getAttribute(Long.MIN_VALUE));
        assertEquals("255", ((NativeObject) getAttribute(1201)).asStringUnsafe());
    }

    @Test
    public void testImagePathFollowsImageName() {
        image.setImagePath("/tmp/first.image");
        assertEquals("/tmp/first.image", ((NativeObject) getAttribute(1)).asStringUnsafe());
        image.setImagePath("/tmp/second.image");
        assertEquals("/tmp/second.image", ((NativeObject) getAttribute(1)).asStringUnsafe());
        assertNotSame(getAttribute(1), getAttribute(1));
    }

    private static Object getAttribute(final long index) {
        return runPrimitive(PRIMITIVE_GET_ATTRIBUTE, NilObject.SINGLETON, index);
    }
}
