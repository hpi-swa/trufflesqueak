/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NilObject;

@SuppressWarnings("static-method")
public final class BecomeOneWayTest extends AbstractSqueakTestCaseWithImage {

    private static AbstractSqueakObjectWithClassAndHash newDummyObject() {
        return image.asArrayOfObjects(NilObject.SINGLETON);
    }

    @After
    public void cleanUpBecomeMap() {
        if (image.objectGraphUtils.isUnfollowNeeded()) {
            image.objectGraphUtils.unfollow();
        }
    }

    @Test
    public void testBulkReverseOrderedChain() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();

        // B -> C appears before A -> B; both must resolve directly to C in one hop.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{b, a}, new Object[]{c, b}, false);
        assertTrue(image.objectGraphUtils.isUnfollowNeeded());
        assertSame(c, a.resolveForwardingPointer());
        assertSame(c, b.resolveForwardingPointer());
        assertTrue(c.isNotForwarded());

        image.objectGraphUtils.unfollow();
        assertFalse(image.objectGraphUtils.isUnfollowNeeded());

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b c refA refB |
                        a := Object new.
                        b := Object new.
                        c := Object new.
                        refA := { a }.
                        refB := { b }.
                        { b. a } elementsForwardIdentityTo: { c. b }.
                        (refA first == c) and: [ refB first == c ]
                        """));
    }

    @Test
    public void testConsecutiveLazyChains() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();

        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a}, new Object[]{b}, false);
        assertSame(b, a.resolveForwardingPointer());

        // Extending B -> C must collapse A's forwarding pointer directly to C.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{b}, new Object[]{c}, false);
        assertSame(c, a.resolveForwardingPointer());
        assertSame(c, b.resolveForwardingPointer());

        image.objectGraphUtils.unfollow();

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b c refA |
                        a := Object new.
                        b := Object new.
                        c := Object new.
                        refA := { a }.
                        { a } elementsForwardIdentityTo: { b }.
                        { b } elementsForwardIdentityTo: { c }.
                        refA first == c
                        """));
    }

    @Test
    public void testLazyChainsWithSharedTargets() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash d = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash e = newDummyObject();

        // A -> C and B -> C in separate calls, then C -> D must redirect both A and B to D.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a}, new Object[]{c}, false);
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{b}, new Object[]{c}, false);
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{c}, new Object[]{d}, false);
        assertSame(d, a.resolveForwardingPointer());
        assertSame(d, b.resolveForwardingPointer());
        assertSame(d, c.resolveForwardingPointer());
        assertTrue(d.isNotForwarded());

        // Extending the chain again (D -> E) must redirect all earlier sources once more.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{d}, new Object[]{e}, false);
        for (final AbstractSqueakObjectWithClassAndHash object : new AbstractSqueakObjectWithClassAndHash[]{a, b, c, d}) {
            assertSame(e, object.resolveForwardingPointer());
        }
        assertTrue(e.isNotForwarded());

        image.objectGraphUtils.unfollow();
        assertFalse(image.objectGraphUtils.isUnfollowNeeded());

        // After a full traversal, the reverse index must not redirect objects of earlier chains.
        final AbstractSqueakObjectWithClassAndHash f = newDummyObject();
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{e}, new Object[]{f}, false);
        assertSame(f, e.resolveForwardingPointer());
        assertTrue(f.isNotForwarded());
        for (final AbstractSqueakObjectWithClassAndHash object : new AbstractSqueakObjectWithClassAndHash[]{a, b, c, d}) {
            assertSame(e, object.getForwardingPointer());
        }

        image.objectGraphUtils.unfollow();

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b c d refs |
                        a := Object new.
                        b := Object new.
                        c := Object new.
                        d := Object new.
                        refs := { a. b. c }.
                        { a } elementsForwardIdentityTo: { c }.
                        { b } elementsForwardIdentityTo: { c }.
                        { c } elementsForwardIdentityTo: { d }.
                        refs allSatisfy: [ :each | each == d ]
                        """));
    }

    @Test
    public void testLazyChainFollowedByEagerImmediateBecome() {
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b refA refB |
                        a := Object new.
                        b := Object new.
                        refA := { a }.
                        refB := { b }.
                        { a } elementsForwardIdentityTo: { b }.
                        { b } elementsForwardIdentityTo: { nil }.
                        (refA first == nil) and: [ refB first == nil ]
                        """));
        assertFalse(image.objectGraphUtils.isUnfollowNeeded());
    }

    @Test
    public void testEagerBecomeForwardsHeapObjects() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();

        // C -> nil makes the whole batch eager, but A must still be forwarded (and its assumptions invalidated).
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a, c}, new Object[]{b, NilObject.SINGLETON}, false);
        assertFalse(image.objectGraphUtils.isUnfollowNeeded());
        assertSame(b, a.resolveForwardingPointer());
        assertTrue(b.isNotForwarded());
    }

    @Test
    public void testForwardedObjectsReadByRunningCode() {
        // The same send sites read A from the heap before and after it is forwarded to B.
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b holder assoc block sum |
                        a := OrderedCollection with: 1.
                        b := OrderedCollection with: 100.
                        holder := { a }.
                        assoc := #key -> a.
                        block := [:x :y | x value first + y first first ].
                        sum := 0.
                        1 to: 1000 do: [:i | sum := sum + (block value: assoc value: holder) ].
                        a becomeForward: b.
                        1 to: 1000 do: [:i | sum := sum + (block value: assoc value: holder) ].
                        sum = 202000 and: [ assoc value == b and: [ holder first == b and: [ a == b ] ] ]
                        """));
    }

    @Test
    public void testForwardedObjectsInArrays() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();

        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a}, new Object[]{b}, false);

        // Heap slots may still refer to the forwarded A. As `to`, it stands for B (B -> B).
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{b}, new Object[]{a}, false);
        assertSame(b, a.resolveForwardingPointer());
        assertTrue(b.isNotForwarded());

        // As `from`, it stands for B as well (B -> C).
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a}, new Object[]{c}, false);
        assertSame(c, a.resolveForwardingPointer());
        assertSame(c, b.resolveForwardingPointer());
        assertTrue(c.isNotForwarded());

        image.objectGraphUtils.unfollow();

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b arr |
                        a := Object new.
                        b := Object new.
                        arr := { a }.
                        { a } elementsForwardIdentityTo: { b }.
                        { b } elementsForwardIdentityTo: arr.
                        (arr first == b) and: [ a == b ]
                        """));
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b c arr ref |
                        a := Object new.
                        b := Object new.
                        c := Object new.
                        arr := { a }.
                        ref := { a }.
                        { a } elementsForwardIdentityTo: { b }.
                        arr elementsForwardIdentityTo: { c }.
                        (ref first == c) and: [ b == c ]
                        """));
    }

    @Test
    public void testCyclesAreProcessedInOrder() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash d = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash e = newDummyObject();

        // A -> B, then B -> A stands for B -> B.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a, b}, new Object[]{b, a}, true);
        assertSame(b, a.resolveForwardingPointer());
        assertTrue(b.isNotForwarded());

        // C -> D, D -> E, then E -> D stands for E -> E.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{c, d, e}, new Object[]{d, e, d}, true);
        assertSame(e, c.resolveForwardingPointer());
        assertSame(e, d.resolveForwardingPointer());
        assertTrue(e.isNotForwarded());

        image.objectGraphUtils.unfollow();

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b refA refB |
                        a := Object new.
                        b := Object new.
                        refA := { a }.
                        refB := { b }.
                        { a. b } elementsForwardIdentityTo: { b. a }.
                        (refA first == b) and: [ refB first == b ]
                        """));
    }

    @Test
    public void testDuplicateFromEntries() {
        final AbstractSqueakObjectWithClassAndHash a = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash b = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash c = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash d = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash e = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash f = newDummyObject();
        final AbstractSqueakObjectWithClassAndHash g = newDummyObject();
        final long originalHashC = c.getOrCreateSqueakHash();

        // The first occurrence wins, the second one is ignored.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{a, a}, new Object[]{b, c}, true);
        assertSame(b, a.resolveForwardingPointer());
        assertTrue(b.isNotForwarded());
        assertTrue(c.isNotForwarded());
        assertEquals(originalHashC, c.getOrCreateSqueakHash());

        // Identical duplicate pairs (D -> E, D -> E) forward D to E.
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{d, d}, new Object[]{e, e}, true);
        assertSame(e, d.resolveForwardingPointer());
        assertTrue(e.isNotForwarded());

        // A self-pair (F -> F) is a no-op and does not block a later occurrence (F -> G).
        image.objectGraphUtils.pointersBecomeOneWay(new Object[]{f, f}, new Object[]{f, g}, true);
        assertSame(g, f.resolveForwardingPointer());
        assertTrue(g.isNotForwarded());

        image.objectGraphUtils.unfollow();

        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b c refA |
                        a := Object new.
                        b := Object new.
                        c := Object new.
                        refA := { a }.
                        { a. a } elementsForwardIdentityTo: { b. c }.
                        (refA first == b) and: [ b ~~ c ]
                        """));
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b refA |
                        a := Object new.
                        b := Object new.
                        refA := { a }.
                        { a. a } elementsForwardIdentityTo: { b. b }.
                        refA first == b
                        """));
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | a b refA |
                        a := Object new.
                        b := Object new.
                        refA := { a }.
                        { a. a } elementsForwardIdentityTo: { a. b }.
                        refA first == b
                        """));
    }

    @Test
    public void testSelfReferentialReceiverArray() {
        // Lazy path: `arr` forwards itself to a non-array heap object; return value must not be a forwarded pointer.
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | arr target result |
                        arr := Array new: 1.
                        arr at: 1 put: arr.
                        target := Object new.
                        result := arr elementsForwardIdentityTo: { target }.
                        (result == target) and: [ result identityHash = target identityHash ]
                        """));
        image.objectGraphUtils.unfollow();

        // Eager path: `arr` forwards itself to an immediate/singleton (`nil` and SmallInteger).
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | arr1 arr2 res1 res2 |
                        arr1 := Array new: 1.
                        arr1 at: 1 put: arr1.
                        res1 := arr1 elementsForwardIdentityTo: { nil }.
                        arr2 := Array new: 1.
                        arr2 at: 1 put: arr2.
                        res2 := arr2 elementsForwardIdentityTo: { 42 }.
                        (res1 == nil) and: [ res2 == 42 ]
                        """));
    }
}
