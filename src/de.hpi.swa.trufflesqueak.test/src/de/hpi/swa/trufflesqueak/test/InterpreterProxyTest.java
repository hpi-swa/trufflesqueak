/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import java.lang.foreign.MemorySegment;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.interpreterproxy.InterpreterProxy;
import de.hpi.swa.trufflesqueak.interpreterproxy.bindings.VirtualMachine;
import de.hpi.swa.trufflesqueak.model.NilObject;

/** Calls interpreter proxy functions through their upcall stubs, as native plugins do. */
@SuppressWarnings("static-method")
public final class InterpreterProxyTest extends AbstractSqueakTestCaseWithDummyImage {

    @Test
    public void testPositive32BitIntegers() {
        try (InterpreterProxy proxy = InterpreterProxy.SINGLETON.newInvocation(image, new Object[]{NilObject.SINGLETON})) {
            final MemorySegment vm = proxy.getPointer();
            for (final int value : new int[]{0, 1, Integer.MAX_VALUE, Integer.MIN_VALUE, 0x80000001, -1}) {
                final long oop = VirtualMachine.positive32BitIntegerFor.invoke(VirtualMachine.positive32BitIntegerFor(vm), value);
                assertEquals(Integer.toUnsignedLong(value), VirtualMachine.positive32BitValueOf.invoke(VirtualMachine.positive32BitValueOf(vm), oop));
            }
            assertEquals(0L, VirtualMachine.failed.invoke(VirtualMachine.failed(vm)));
            final long negative = VirtualMachine.integerObjectOf.invoke(VirtualMachine.integerObjectOf(vm), -1L);
            VirtualMachine.positive32BitValueOf.invoke(VirtualMachine.positive32BitValueOf(vm), negative);
            assertEquals(1L, VirtualMachine.failed.invoke(VirtualMachine.failed(vm)));
        }
        try (InterpreterProxy proxy = InterpreterProxy.SINGLETON.newInvocation(image, new Object[]{NilObject.SINGLETON})) {
            final MemorySegment vm = proxy.getPointer();
            final long tooLarge = VirtualMachine.integerObjectOf.invoke(VirtualMachine.integerObjectOf(vm), 1L << 32);
            VirtualMachine.positive32BitValueOf.invoke(VirtualMachine.positive32BitValueOf(vm), tooLarge);
            assertEquals(1L, VirtualMachine.failed.invoke(VirtualMachine.failed(vm)));
        }
    }

    @Test
    public void testPositive64BitIntegers() {
        try (InterpreterProxy proxy = InterpreterProxy.SINGLETON.newInvocation(image, new Object[]{NilObject.SINGLETON})) {
            final MemorySegment vm = proxy.getPointer();
            for (final long value : new long[]{0L, 1L, Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + 1, -1L}) {
                final long oop = VirtualMachine.positive64BitIntegerFor.invoke(VirtualMachine.positive64BitIntegerFor(vm), value);
                assertEquals(value, VirtualMachine.positive64BitValueOf.invoke(VirtualMachine.positive64BitValueOf(vm), oop));
            }
            assertEquals(0L, VirtualMachine.failed.invoke(VirtualMachine.failed(vm)));
            final long negative = VirtualMachine.integerObjectOf.invoke(VirtualMachine.integerObjectOf(vm), -5L);
            VirtualMachine.positive64BitValueOf.invoke(VirtualMachine.positive64BitValueOf(vm), negative);
            assertEquals(1L, VirtualMachine.failed.invoke(VirtualMachine.failed(vm)));
        }
    }
}
