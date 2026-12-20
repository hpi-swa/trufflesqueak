/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.ObjectHeaderUtils;

@SuppressWarnings("static-method")
public final class ObjectHeaderUtilsTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final int NUM_OBJECTS = 50_000;
    private static volatile Object sink;

    private static AbstractSqueakObjectWithClassAndHash newObject() {
        return image.asArrayOfObjects(NilObject.SINGLETON);
    }

    /** Moves the objects around: young collections, promotion, and full collections. */
    private static void collectGarbage() {
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 500_000; i++) {
                sink = new byte[64];
            }
            MiscUtils.systemGC();
        }
    }

    @Test
    public void testFreshObject() {
        final AbstractSqueakObjectWithClassAndHash object = newObject();
        assertTrue(object.needsSqueakHash());
        assertTrue(object.isNotForwarded());
        assertFalse(object.isMarkedWith(true));
        assertFalse(object.isMarkedWith(false));
        final long hash = object.getOrCreateSqueakHash();
        assertNotEquals(0, hash);
        assertEquals(hash, object.getSqueakHash());
        assertEquals(hash, object.getOrCreateSqueakHash());
    }

    @Test
    public void testHashCreatedByVM() {
        final AbstractSqueakObjectWithClassAndHash object = newObject();
        /* For example, the compiler hashes a constant. Must not look like a flag. */
        final int identityHash = System.identityHashCode(object);
        assertTrue(object.isNotForwarded());
        assertFalse(object.isMarkedWith(true));
        assertFalse(object.isMarkedWith(false));
        final long hash = object.getOrCreateSqueakHash();
        assertNotEquals(0, hash);
        assertEquals(hash, object.getOrCreateSqueakHash());
        if (!object.needsSqueakHash() && (identityHash & 0x3FFFFF) != 0) {
            assertEquals(identityHash & 0x3FFFFF, hash);
        }
    }

    @Test
    public void testFlagsAreIndependent() {
        final AbstractSqueakObjectWithClassAndHash object = newObject();
        object.setSqueakHash(0x2ABCDE);
        final int javaHash = object.hashCode();
        assertTrue(object.tryToMarkWith(true));
        assertFalse(object.tryToMarkWith(true));
        assertTrue(object.isMarkedWith(true));
        assertFalse(object.isMarkedWith(false));
        assertEquals(0x2ABCDE, object.getSqueakHashInt());
        object.unmarkWith(true);
        assertFalse(object.isMarkedWith(true));
        assertTrue(object.isMarkedWith(false));
        final AbstractSqueakObjectWithClassAndHash target = newObject();
        object.forwardTo(target);
        assertFalse(object.isNotForwarded());
        assertTrue(target.isNotForwarded());
        assertTrue(object.isMarkedWith(false));
        assertEquals("The Java hash code must not depend on the flags", javaHash, object.hashCode());
        assertEquals(0x2ABCDE, ObjectHeaderUtils.getSqueakHash(object));
    }

    @Test
    public void testSetSqueakHashKeepsFlags() {
        final AbstractSqueakObjectWithClassAndHash object = newObject();
        assertTrue(object.tryToMarkWith(false));
        object.setSqueakHash(1);
        assertTrue(object.isMarkedWith(false));
        object.setSqueakHash(0x3FFFFF);
        assertTrue(object.isMarkedWith(false));
        assertTrue(object.isNotForwarded());
        assertEquals(0x3FFFFF, object.getSqueakHashInt());
    }

    @Test
    public void testHashAndFlagsSurviveGarbageCollections() {
        final AbstractSqueakObjectWithClassAndHash[] objects = new AbstractSqueakObjectWithClassAndHash[NUM_OBJECTS];
        final AbstractSqueakObjectWithClassAndHash target = newObject();
        for (int i = 0; i < NUM_OBJECTS; i++) {
            final AbstractSqueakObjectWithClassAndHash object = objects[i] = newObject();
            /* All combinations of hash, VM hash, marking, and forwarding. */
            if ((i & 1) != 0) {
                object.setSqueakHash(i);
            } else if ((i & 2) != 0) {
                System.identityHashCode(object);
            }
            if ((i & 4) != 0) {
                object.tryToMarkWith((i & 8) != 0);
            }
            if ((i & 16) != 0) {
                object.forwardTo(target);
            }
        }
        final int[] hashes = new int[NUM_OBJECTS];
        for (int i = 0; i < NUM_OBJECTS; i++) {
            hashes[i] = ObjectHeaderUtils.getSqueakHash(objects[i]);
        }
        collectGarbage();
        /* Change the flags of old objects, too. */
        for (int i = 0; i < NUM_OBJECTS; i++) {
            if ((i & 32) != 0) {
                objects[i].tryToMarkWith((i & 8) != 0);
            }
        }
        collectGarbage();
        for (int i = 0; i < NUM_OBJECTS; i++) {
            final AbstractSqueakObjectWithClassAndHash object = objects[i];
            final boolean flag = (i & 8) != 0;
            final boolean marked = (i & 4) != 0 || (i & 32) != 0;
            if ((i & 1) != 0) {
                assertEquals(i, ObjectHeaderUtils.getSqueakHash(object));
            } else if (hashes[i] != 0) {
                /* An object without a hash may get one together with its first flag. */
                assertEquals(hashes[i], ObjectHeaderUtils.getSqueakHash(object));
            }
            assertEquals(marked, object.isMarkedWith(flag));
            assertFalse(object.isMarkedWith(!flag));
            assertEquals((i & 16) == 0, object.isNotForwarded());
        }
    }

    @Test
    public void testClassHash() {
        final ClassObject classObject = new ClassObject(image);
        final int javaHash = classObject.hashCode();
        System.identityHashCode(classObject); // hash created by the VM is not a class index
        assertFalse(classObject.hasBehaviorHash());
        assertEquals(0, classObject.getSqueakHash());
        classObject.setBehaviorHash(4711);
        assertTrue(classObject.hasBehaviorHash());
        assertEquals(4711, classObject.getSqueakHash());
        assertEquals(javaHash, classObject.hashCode());
    }

    @Test
    public void testArrayObjectsStayDistinct() {
        final ArrayObject a = (ArrayObject) newObject();
        final ArrayObject b = (ArrayObject) newObject();
        a.setSqueakHash(42);
        b.setSqueakHash(42);
        assertNotEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }
}
