/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.model.BooleanObject;

/**
 * Tests that the stack of a context can be inspected while the context is suspended in a send. The
 * Bytecode DSL interpreter does not store all stack values in their stack slots: some are
 * recomputed, others live on the operand stack of the generated interpreter.
 */
@SuppressWarnings("static-method")
public final class ContextStackTest extends AbstractSqueakTestCaseWithImage {
    private static final String PROLOG = """
                    | inspect t r |
                    inspect := [:ctx | ((1 to: ctx stackPtr) collect: [:i | ctx at: i]) asArray].
                    t := 42.
                    """;

    @Test
    public void testSendResultBelowSend() {
        /* A literal variable and the result of a send are below the operands of the inspecting send. */
        assertEquals(BooleanObject.TRUE, evaluate(PROLOG + """
                        r := Array with: 3 + 4 printString size with: (inspect value: thisContext).
                        r last = {inspect. 42. nil. Array. 4}
                        """));
    }

    @Test
    public void testTemporaryBelowSend() {
        assertEquals(BooleanObject.TRUE, evaluate(PROLOG + """
                        r := Array with: t with: 'abc' size with: (inspect value: thisContext) with: t + 1.
                        r third = {inspect. 42. nil. Array. 42. 3}
                        """));
    }

    @Test
    public void testNestedSends() {
        assertEquals(BooleanObject.TRUE, evaluate(PROLOG + """
                        r := Array with: (t max: 50) with: (Array with: (t min: 7) with: #sym with: (inspect value: thisContext)).
                        r last last = {inspect. 42. nil. Array. 50. Array. 7. #sym}
                        """));
    }

    @Test
    public void testReceiverAndStatementValue() {
        assertEquals(BooleanObject.TRUE, evaluate(PROLOG + """
                        r := (t printString, 'x') -> (inspect value: thisContext).
                        r value = {inspect. 42. nil. '42x'}
                        """));
    }

    @Test
    public void testArithmeticOperands() {
        /* The operands of arithmetic operations stay on the stack during a send. */
        assertEquals(BooleanObject.TRUE, evaluate(PROLOG + """
                        r := nil.
                        t := t + (t * ((r := inspect value: thisContext) size)).
                        t = (42 + (42 * 5)) and: [r = {inspect. 42. nil. 42. 42}]
                        """));
    }

    @Test
    public void testRemoteTemporaryStore() {
        /* Only stack values are on the operand stack while the value to store is computed. */
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | inspect remote blk r |
                        inspect := [:ctx | ((1 to: ctx stackPtr) collect: [:i | ctx at: i]) asArray].
                        remote := 5.
                        blk := [remote].
                        remote := remote + (r := inspect value: thisContext) size.
                        r last = 5 and: [blk value = (5 + r size)]
                        """));
    }

    @Test
    public void testContextForBlockWithoutClosure() {
        /* The image creates contexts for the methods of blocks without a closure (ClosureExtractor). */
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | blocks |
                        blocks := (Smalltalk at: #CompiledBlock) allInstances select: [:b | b numTemps > b numArgs].
                        blocks := blocks first: (blocks size min: 100).
                        blocks allSatisfy: [:b | | ctx |
                            ctx := Context sender: nil receiver: nil method: b arguments: (Array new: b numArgs).
                            ctx stackPtr = b numTemps and: [(ctx tempAt: b numTemps) isNil]]
                        """));
    }

    @Test
    public void testTemporariesOfReturnedContext() {
        /* The image reads the temporaries of contexts that have returned (e.g., Inspector fields). */
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | ctx |
                        ctx := [:a | | t | t := a + 1. thisContext] value: 41.
                        ctx isDead and: [(ctx tempAt: 1) = 41 and: [(ctx tempAt: 2) = 42]]
                        """));
    }

    @Test
    public void testModifiedTemporary() {
        /* Storing into a temporary of a suspended context is visible to the context's code. */
        assertEquals(BooleanObject.TRUE, evaluate("""
                        | change t |
                        change := [:ctx | ctx tempAt: 2 put: 7. 1].
                        t := 42.
                        (change value: thisContext) + t = 8
                        """));
    }
}
