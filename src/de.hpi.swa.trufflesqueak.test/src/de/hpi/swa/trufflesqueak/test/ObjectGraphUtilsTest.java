/*
 * Copyright (c) 2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.BooleanObject;

@SuppressWarnings("static-method")
public final class ObjectGraphUtilsTest extends AbstractSqueakTestCaseWithImage {

    /**
     * An object that is only weakly reachable during one traversal of the heap must be found by
     * the following traversals when it is strongly reachable again.
     */
    @Test
    public void testAllInstancesAfterOnlyWeaklyReachable() {
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | class holder weak first second third |
                        class := Object newSubclass.
                        holder := Array with: class new.
                        weak := WeakArray with: holder first.
                        first := class allInstances size.
                        holder at: 1 put: nil.
                        second := class allInstances size.
                        "The Java GC may have cleared the weak reference in the meantime."
                        (weak at: 1) ifNil: [ first = 1 and: [ second = 0 ] ] ifNotNil: [ :object |
                            holder at: 1 put: object.
                            third := class allInstances size.
                            first = 1 and: [ second = 0 and: [ third = 1 ] ] ]
                        """));
    }

    /** The objects that an only weakly reachable object refers to must not be skipped either. */
    @Test
    public void testAllInstancesBehindOnlyWeaklyReachable() {
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | class holder weak first second third |
                        class := Object newSubclass.
                        holder := Array with: (Array with: class new).
                        weak := WeakArray with: holder first.
                        first := class allInstances size.
                        holder at: 1 put: nil.
                        second := class allInstances size.
                        (weak at: 1) ifNil: [ first = 1 and: [ second = 0 ] ] ifNotNil: [ :object |
                            "A fresh object, so only the one it refers to was marked before."
                            holder at: 1 put: (Array with: object first).
                            third := class allInstances size.
                            first = 1 and: [ second = 0 and: [ third = 1 ] ] ]
                        """));
    }

    /** Forwarding pointers must also be resolved in objects that are only weakly reachable. */
    @Test
    public void testBecomeForwardInOnlyWeaklyReachable() {
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | class a b holder weak |
                        class := Object newSubclass.
                        a := class new.
                        b := class new.
                        holder := Array with: (Array with: a).
                        weak := WeakArray with: holder first.
                        holder at: 1 put: nil.
                        a becomeForward: b.
                        "Traverses the heap, which resolves all forwarding pointers."
                        class allInstances.
                        (weak at: 1) ifNil: [ true ] ifNotNil: [ :object |
                            holder at: 1 put: object.
                            class allInstances.
                            object first == b and: [ (object first == a) and: [ (object pointsTo: b) and: [ class allInstances size = 1 ] ] ] ]
                        """));
    }
}
