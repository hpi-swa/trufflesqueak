/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.HostWindowPlugin;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

@SuppressWarnings("static-method")
public final class HostWindowPluginTest extends AbstractSqueakTestCaseWithDummyImage {
    /* The name that the OpenSmalltalk VM exports and that HostWindowProxy>>primitiveWindowClose: calls. */
    @Test
    public void testCloseHostWindow() {
        final Primitive1 primitive = (Primitive1) new HostWindowPlugin().getFactories().stream().filter(factory -> Arrays.asList(factory.getNodeClass().getAnnotation(
                        SqueakPrimitive.class).names()).contains(
                                        "primitiveCloseHostWindow")).findFirst().orElseThrow().createNode();
        final Object receiver = NilObject.SINGLETON;
        assertSame(receiver, primitive.execute(null, receiver, HostWindowPlugin.DEFAULT_HOST_WINDOW_ID));
        assertThrows(PrimitiveFailed.class, () -> primitive.execute(null, receiver, HostWindowPlugin.DEFAULT_HOST_WINDOW_ID + 1));
    }
}
