/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonLocalReturn;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonVirtualReturn;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.VariablePointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.METHOD_DICT;
import de.hpi.swa.trufflesqueak.nodes.StartContextRootNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAt0Node;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectSizeNode;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

@SuppressWarnings("static-method")
public final class SqueakBytecodeTest extends AbstractSqueakTestCaseWithDummyImage {
    @Test
    public void testPushReceiverVariables() {
        final Object[] expectedResults = getTestObjects(16);
        final AbstractSqueakObject rcvr = image.asArrayOfObjects(expectedResults);
        for (int i = 0; i < expectedResults.length; i++) {
            assertSame(expectedResults[i], runMethod(rcvr, i, 124));
        }
    }

    @Test
    public void testPopAndPushTemporaryLocations() {
        // header with numTemp=8
        final int header = 2097154;
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < 8; i++) {
            // push true, popIntoTemp i, pushTemp i, returnTop
            final CompiledCodeObject method = makeMethod(header, literals, 113, 104 + i, 16 + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.TRUE, result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testPushLiteralConstants() {
        final int numTestObjects = 32;
        final long header = makeHeaderWord(0, 0, numTestObjects + 2, false, false);
        final int bytecodeStart = 32;
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, bytecodeStart + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(expectedResults[i], result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testPushLiteralVariables() {
        final int numTestObjects = 32;
        final long header = makeHeaderWord(0, 0, numTestObjects + 2, false, false);
        final int bytecodeStart = 64;
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, bytecodeStart + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.FALSE, result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testPopIntoReceiverVariables() {
        final int numberOfBytecodes = 8;
        final ArrayObject rcvr = image.asArrayOfObjects(createDummyLiterals(numberOfBytecodes));
        for (int i = 0; i < numberOfBytecodes; i++) {
            final int pushBC = i % 2 == 0 ? 113 : 114;
            final boolean pushValue = BooleanObject.wrap(i % 2 == 0);
            // push value; popIntoReceiver; push true; return top
            assertSame(BooleanObject.TRUE, runMethod(rcvr, pushBC, 96 + i, 113, 124));
            assertSame(pushValue, rcvr.getObject(i));
        }
    }

    // See testPopAndPushTemporaryLocations for testPopIntoTemporaryLocations.

    @Test
    public void testPushReceiver() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        assertSame(rcvr, runMethod(rcvr, 112, 124));
    }

    @Test
    public void testPushConstants() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        final Object[] expectedResults = {true, false, NilObject.SINGLETON, -1L, 0L, 1L, 2L};
        for (int i = 0; i < expectedResults.length; i++) {
            assertSame(expectedResults[i], runMethod(rcvr, 113 + i, 124));
        }
    }

    @Test
    public void testReturnReceiver() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        assertSame(rcvr, runMethod(rcvr, 120));
    }

    @Test
    public void testReturnConstants() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        final Object[] expectedResults = {true, false, NilObject.SINGLETON};
        for (int i = 0; i < expectedResults.length; i++) {
            assertSame(expectedResults[i], runMethod(rcvr, 121 + i));
        }
    }

    @Test
    public void testUnknownBytecodes() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        int bytecode;
        for (int i = 0; i < 1; i++) {
            bytecode = 126 + i;
            try {
                runMethod(rcvr, bytecode);
                fail("Exception expected");
            } catch (final AssertionError ae) {
                assertEquals("Unknown bytecode", ae.getMessage());
            }
        }
    }

    @Test
    public void testExtendedPushReceiverVariables() {
        final Object[] expectedResults = getTestObjects(64);
        final AbstractSqueakObject rcvr = image.asArrayOfObjects(expectedResults);
        for (int i = 0; i < expectedResults.length; i++) {
            assertSame(expectedResults[i], runMethod(rcvr, 128, i, 124));
        }
    }

    @Test
    public void testExtendedPushTemporaryVariables() {
        final int maxNumTemps = CONTEXT.LARGE_FRAMESIZE - 1; // one stack slot required for code
        final long header = makeHeaderWord(0, maxNumTemps, 2, false, true);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < maxNumTemps; i++) {
            // push true, popIntoTemp i, pushTemp i, returnTop
            final CompiledCodeObject method = makeMethod(header, new Object[0], 113, 130, 64 + i, 128, 64 + i, 124);
            try {
                assertSame(BooleanObject.TRUE, runMethod(method, rcvr));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedPushLiteralConstants() {
        final int numTestObjects = 64;
        final long header = makeHeaderWord(0, numTestObjects, numTestObjects + 2, false, true);
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, 128, 128 + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(expectedResults[i], result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedPushLiteralVariables() {
        final int numTestObjects = 64;
        final long header = makeHeaderWord(0, numTestObjects, numTestObjects + 2, false, true);
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, 128, 192 + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.FALSE, result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedStoreIntoReceiverVariables() {
        final int numberOfBytecodes = 64;
        final ArrayObject rcvr = image.asArrayOfObjects(createDummyLiterals(numberOfBytecodes));
        for (int i = 0; i < numberOfBytecodes; i++) {
            final int pushBC = i % 2 == 0 ? 113 : 114;
            final boolean pushValue = BooleanObject.wrap(i % 2 == 0);
            // push value; storeTopIntoReceiver; return top
            assertSame(pushValue, runMethod(rcvr, pushBC, 129, i, 124));
            assertSame(pushValue, rcvr.getObject(i));
        }
    }

    @Test
    public void testExtendedStoreIntoTemporaryVariables() {
        final int maxNumTemps = CONTEXT.LARGE_FRAMESIZE - 2; // two stack slots required for code
        final long header = makeHeaderWord(0, maxNumTemps, 2, false, true);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < maxNumTemps; i++) {
            // push true, push 1, storeIntoTemp i, pop, pushTemp i, returnTop
            final CompiledCodeObject method = makeMethod(header, new Object[0], 113, 118, 129, 64 + i, 135, 128, 64 + i, 124);
            try {
                assertSame(1L, runMethod(method, rcvr));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedStoreIntoAssociation() {
        final int numTestObjects = 64;
        final ArrayObject testObject = image.asArrayOfObjects(createDummyLiterals(numTestObjects));
        final long header = makeHeaderWord(0, 0, numTestObjects + 2, false, true);
        final List<Object> literalsList = new ArrayList<>(numTestObjects);
        for (int i = 0; i < numTestObjects; i++) {
            literalsList.add(testObject);
        }
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            // push true, storeIntoLiteral i, returnTop
            final CompiledCodeObject method = makeMethod(header, literalsList.toArray(), 113, 129, 192 + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.TRUE, result);
                final ArrayObject literal = (ArrayObject) method.getLiteral(i);
                assertSame(BooleanObject.TRUE, literal.getObject(ASSOCIATION.VALUE));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedPopIntoReceiverVariables() {
        final int numberOfBytecodes = 64;
        final ArrayObject rcvr = image.asArrayOfObjects(createDummyLiterals(numberOfBytecodes));
        for (int i = 0; i < numberOfBytecodes; i++) {
            final int pushBC = i % 2 == 0 ? 113 : 114;
            final boolean pushValue = BooleanObject.wrap(i % 2 == 0);
            // push value; popIntoReceiver; push true; return top
            assertSame(BooleanObject.TRUE, runMethod(rcvr, pushBC, 130, i, 113, 124));
            assertSame(pushValue, rcvr.getObject(i));
        }
    }

    @Test
    public void testExtendedPopIntoTemporaryVariables() {
        final int maxNumTemps = CONTEXT.LARGE_FRAMESIZE - 2; // two stack slots required for code
        final long header = makeHeaderWord(0, maxNumTemps, 2, false, true);
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < maxNumTemps; i++) {
            // push true, push 1, popIntoTemp i, pushTemp i, quickReturnTop
            final CompiledCodeObject method = makeMethod(header, literals, 113, 118, 130, 64 + i, 128, 64 + i, 124);
            try {
                assertSame(1L, runMethod(method, rcvr));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testExtendedPopIntoLiteralVariables() {
        final int maxNumLiterals = 64; // number of accepted bytecodes
        final ArrayObject testObject = image.asArrayOfObjects(createDummyLiterals(maxNumLiterals));
        final long header = makeHeaderWord(0, 0, maxNumLiterals + 2, false, true);
        final List<Object> literalsList = new ArrayList<>(maxNumLiterals);
        for (int i = 0; i < maxNumLiterals; i++) {
            literalsList.add(testObject);
        }
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < maxNumLiterals; i++) {
            // push rcvr, push true, popIntoLiteral i, returnTop
            final CompiledCodeObject method = makeMethod(header, literalsList.toArray(), 112, 113, 130, 192 + i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(rcvr, result);
                final ArrayObject literal = (ArrayObject) method.getLiteral(i);
                assertSame(BooleanObject.TRUE, literal.getObject(ASSOCIATION.VALUE));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testSingleExtendedSend() {
        for (int numArgs = 0; numArgs <= 7; numArgs++) {
            for (final int selectorIndex : new int[]{0, 31}) {
                assertSend(numArgs, selectorIndex, 131, numArgs << 5 | selectorIndex);
            }
        }
    }

    @Test
    public void testDoubleExtendedSendSelf() {
        for (int numArgs = 0; numArgs <= 15; numArgs++) {
            for (final int selectorIndex : new int[]{0, 255}) {
                assertSend(numArgs, selectorIndex, 132, numArgs, selectorIndex);
            }
        }
    }

    @Test
    public void testSecondExtendedSend() {
        for (int numArgs = 0; numArgs <= 3; numArgs++) {
            for (final int selectorIndex : new int[]{0, 63}) {
                assertSend(numArgs, selectorIndex, 134, numArgs << 6 | selectorIndex);
            }
        }
    }

    @Test
    public void testDoubleExtendedPushReceiverVariables() {
        final Object[] expectedResults = getTestObjects(255);
        final AbstractSqueakObject rcvr = image.asArrayOfObjects(expectedResults);
        for (int i = 0; i < expectedResults.length; i++) {
            assertSame(expectedResults[i], runMethod(rcvr, 132, 64, i, 124));
        }
    }

    @Test
    public void testDoubleExtendedPushLiteralConstants() {
        final int numTestObjects = 255;
        final long header = makeHeaderWord(0, 0, numTestObjects + 2, false, true);
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, 132, 96, i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(expectedResults[i], result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testDoubleExtendedPushLiteralVariables() {
        final int numTestObjects = 255;
        final long header = makeHeaderWord(0, 0, numTestObjects + 2, false, true);
        final Object[] expectedResults = getTestObjects(numTestObjects);
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numTestObjects; i++) {
            final CompiledCodeObject method = makeMethod(header, expectedResults, 132, 128, i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.FALSE, result);
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    @Test
    public void testDoubleExtendedStoreIntoReceiverVariables() {
        final int numberOfVariables = 255;
        final ArrayObject rcvr = image.asArrayOfObjects(createDummyLiterals(numberOfVariables));
        for (int i = 0; i < numberOfVariables; i++) {
            final int pushBC = i % 2 == 0 ? 113 : 114;
            final boolean pushValue = BooleanObject.wrap(i % 2 == 0);
            // push value; storeTopIntoReceiver; return top
            assertSame(pushValue, runMethod(rcvr, pushBC, 132, 160, i, 124));
            assertSame(pushValue, rcvr.getObject(i));
        }
    }

    @Test
    public void testDoubleExtendedPopIntoReceiverVariables() {
        final int numberOfBytecodes = 255;
        final ArrayObject rcvr = image.asArrayOfObjects(createDummyLiterals(numberOfBytecodes));
        for (int i = 0; i < numberOfBytecodes; i++) {
            final int pushBC = i % 2 == 0 ? 113 : 114;
            final boolean pushValue = BooleanObject.wrap(i % 2 == 0);
            // push value; popIntoReceiver; push true; return top
            assertSame(BooleanObject.TRUE, runMethod(rcvr, pushBC, 132, 192, i, 113, 124));
            assertSame(pushValue, rcvr.getObject(i));
        }
    }

    @Test
    public void testDoubleExtendedStoreIntoAssociation() {
        final int numberOfAssociations = 255;
        final long header = makeHeaderWord(0, 0, numberOfAssociations + 2, false, true);
        final ArrayObject testObject = image.asArrayOfObjects(createDummyLiterals(numberOfAssociations));
        final List<Object> literalsList = new ArrayList<>(numberOfAssociations);
        for (int i = 0; i < numberOfAssociations; i++) {
            literalsList.add(testObject);
        }
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < numberOfAssociations; i++) {
            // push true, storeIntoLiteral i, returnTop
            final CompiledCodeObject method = makeMethod(header, literalsList.toArray(), 113, 132, 224, i, 124);
            try {
                final Object result = runMethod(method, rcvr);
                assertSame(BooleanObject.TRUE, result);
                final ArrayObject literal = (ArrayObject) method.getLiteral(i);
                assertSame(BooleanObject.TRUE, literal.getObject(ASSOCIATION.VALUE));
            } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
                fail("broken test");
            }
        }
    }

    // TODO: testSingleExtendedSuper()

    @Test
    public void testPop() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        // push true, push false, pop, return top
        assertSame(BooleanObject.TRUE, runMethod(rcvr, 113, 114, 135, 124));
    }

    @Test
    public void testDup() {
        // push true, dup, dup, pop, pop, returnTop
        assertSame(BooleanObject.TRUE, runMethod(1L, 113, 136, 136, 135, 135, 124));
    }

    @Test
    public void testPushActiveContext() {
        final Object receiver = image.specialObjectsArray;
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 137, 124);
        final ContextObject result = (ContextObject) runMethod(method, receiver);
        assertSame(method, result.getCodeObject());
        assertSame(receiver, result.getReceiver());
        assertSame(NilObject.SINGLETON, result.getSender());
        assertTrue(result.isDead());
    }

    @Test
    public void testCopiedContextFrameIdentity() {
        final Object receiver = image.specialObjectsArray;
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 137, 124);
        final ContextObject original = (ContextObject) runMethod(method, receiver);
        final ContextObject copy = ContextObject.createCopy(original);
        assertNotSame(original.getTruffleFrame(), copy.getTruffleFrame());
        assertSame(original, FrameAccess.getContext(original.getTruffleFrame()));
        assertSame(copy, FrameAccess.getContext(copy.getTruffleFrame()));
        assertSame(method, copy.getCodeObject());
        assertSame(receiver, copy.getReceiver());
        assertEquals(original.getInstructionPointerForBytecodeLoop(), copy.getInstructionPointerForBytecodeLoop());
        assertEquals(original.getStackPointer(), copy.getStackPointer());
    }

    @Test
    public void testPushNewArray() {
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        // pushNewArray (size 127), returnTop
        CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, true), new Object[0], 138, 127, 124);
        Object result = runMethod(method, rcvr);
        assertTrue(result instanceof ArrayObject);
        ArrayObject resultList = (ArrayObject) result;
        assertEquals(127, SqueakObjectSizeNode.executeUncached(resultList));

        // pushNewArray and pop
        final int arraySize = CONTEXT.LARGE_FRAMESIZE;
        final int[] intbytes = new int[arraySize + 3];
        for (int i = 0; i < arraySize; i++) {
            intbytes[i] = i % 2 == 0 ? 113 : 114; // push true or false
        }
        intbytes[arraySize] = 138; // pushNewArray
        intbytes[arraySize + 1] = 128 + arraySize; // pop, size 127
        intbytes[arraySize + 2] = 124; // returnTop
        method = makeMethod(makeHeaderWord(0, 0, 2, false, true), new Object[0], intbytes);
        result = runMethod(method, rcvr);
        assertTrue(result instanceof ArrayObject);
        resultList = (ArrayObject) result;
        assertEquals(arraySize, SqueakObjectSizeNode.executeUncached(resultList));
        for (int i = 0; i < arraySize; i++) {
            assertEquals(BooleanObject.wrap(i % 2 == 0), SqueakObjectAt0Node.executeUncached(resultList, i));
        }
    }

    @Test
    public void testCallPrimitive() {
        assertEquals(2L, runPrimitive(1, 1L, 1L));
    }

    @Test
    public void testCallPrimitiveFailure() {
        final int primCode = 1;
        final long rcvr = 1L;
        final NativeObject argument = image.asByteString("foo");
        // similar to SmallInteger>>#+ callPrimitive 1, returnNil
        final CompiledCodeObject method = makeMethod(makeHeaderWord(1, 1, 2, true, false), new Object[0], 139, primCode & 0xFF, (primCode & 0xFF00) >> 8, 123);
        assertEquals(NilObject.SINGLETON, runMethod(method, rcvr, argument));
    }

    @Test
    public void testPushRemoteTemp() {
        final long header = 2097154; // header with numTemp=8
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        // push true, pushNewArray (size 1 and pop), popIntoTemp 2, pushRemoteTemp
        // (at(0), temp 2), returnTop
        final CompiledCodeObject method = makeMethod(header, literals, 113, 138, 128 + 1, 104 + 2, 140, 0, 2, 124);
        try {
            final Object result = runMethod(method, rcvr);
            assertSame(BooleanObject.TRUE, result);
        } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
            fail("broken test");
        }
    }

    @Test
    public void testStoreRemoteTemp() {
        final int header = 2097154; // header with numTemp=8
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        // pushNewArray (size 2), popIntoTemp 3, push true, push false,
        // storeIntoRemoteTemp (0, temp 3), storeIntoRemoteTemp (1, temp 3), pushTemp 3,
        // returnTop
        final CompiledCodeObject method = makeMethod(header, literals, 138, 2, 104 + 3, 113, 114, 141, 0, 3, 141, 1, 3, 19, 124);
        try {
            final Object result = runMethod(method, rcvr);
            assertTrue(result instanceof ArrayObject);
            final ArrayObject resultList = (ArrayObject) result;
            assertEquals(2, SqueakObjectSizeNode.executeUncached(resultList));
            assertEquals(BooleanObject.FALSE, SqueakObjectAt0Node.executeUncached(resultList, 0));
            assertEquals(BooleanObject.FALSE, SqueakObjectAt0Node.executeUncached(resultList, 1));
        } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
            fail("broken test");
        }
    }

    @Test
    public void testStoreAndPopRemoteTemp() {
        final int header = 2097154; // header with numTemp=8
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        // pushNewArray (size 2), popIntoTemp 3, push true, push false,
        // storeIntoRemoteTemp (0, temp 3), storeIntoRemoteTemp (1, temp 3), pushTemp 3,
        // returnTop
        final CompiledCodeObject method = makeMethod(header, literals, 138, 2, 104 + 3, 113, 114, 142, 0, 3, 142, 1, 3, 19, 124);
        try {
            final Object result = runMethod(method, rcvr);
            assertTrue(result instanceof ArrayObject);
            final ArrayObject resultList = (ArrayObject) result;
            assertEquals(2, SqueakObjectSizeNode.executeUncached(resultList));
            assertEquals(BooleanObject.FALSE, SqueakObjectAt0Node.executeUncached(resultList, 0));
            assertEquals(BooleanObject.TRUE, SqueakObjectAt0Node.executeUncached(resultList, 1));
        } catch (NonLocalReturn | NonVirtualReturn | ProcessSwitch e) {
            fail("broken test");
        }
    }

    @Test
    public void testPushClosure() {
        // ^ [ :arg1 :arg2 | arg1 + arg2 ]
        final Object[] literals = {NilObject.SINGLETON, NilObject.SINGLETON};
        final long rcvr = 1L;
        final CompiledCodeObject method = makeMethod(2, literals, 0x8F, 0x02, 0x00, 0x04, 0x10, 0x11, 0xB0, 0x7D, 0x7C);
        final Object result = runMethod(method, rcvr);
        assertTrue(result instanceof BlockClosureObject);
        final BlockClosureObject closure = (BlockClosureObject) result;
        assertEquals(2, closure.getNumArgs());
        assertEquals(0, closure.getNumCopied());
        assertEquals(2, closure.getInitialSP());
        assertTrue(closure.getCompiledBlock().getSqueakClass().isCompiledMethodClassType());
    }

    @Test
    public void testUnconditionalJump() {
        // 18 <90+x> jump: x
        // ...
        // x <75> pushConstant: 0
        // x+1 <7C> returnTop
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        for (int i = 0; i < 8; i++) {
            final int length = 4 + i;
            final int[] intBytes = new int[length];
            intBytes[0] = 0x90 + i;
            intBytes[length - 2] = 0x75;
            intBytes[length - 1] = 0x7C;
            assertSame(0L, runMethod(rcvr, intBytes));
        }

        // long jumpForward
        // ...
        // 40 <75> pushConstant: 0
        // 41 <7C> returnTop
        for (int i = 0; i < 4; i++) {
            final int bytecode = 164 + i;
            final int gap = ((bytecode & 7) - 4 << 8) + 20;
            final int length = 4 + gap;
            final int[] intBytes = new int[length];
            intBytes[0] = bytecode;
            intBytes[1] = 20;
            for (int index = 3; index < length - 2; index += 2) {
                // uninitialized intBytes = "pushRcvr: 0"
                // must cancel with "pop" to avoid stack overflow
                intBytes[index] = 0x87;
            }
            intBytes[length - 2] = 0x75;
            intBytes[length - 1] = 0x7C;
            assertSame(0L, runMethod(rcvr, intBytes));
        }
    }

    @Test
    public void testConditionalJump() {
        // 17 <71/72> pushConstant: true/false
        // 18 <99> jumpFalse: 21
        // 19 <76> pushConstant: 1
        // 20 <7C> returnTop
        // 21 <75> pushConstant: 0
        // 22 <7C> returnTop
        final AbstractSqueakObject rcvr = image.specialObjectsArray;
        assertSame(1L, runMethod(rcvr, 113, 0x99, 0x76, 0x7C, 0x75, 0x7C));
        assertSame(0L, runMethod(rcvr, 114, 0x99, 0x76, 0x7C, 0x75, 0x7C));

        // 17 <71> pushConstant: true
        // 18 <A8 14> jumpTrue: 40
        // ...
        // 40 <75> pushConstant: 0
        // 41 <7C> returnTop
        assertSame(0L, runMethod(rcvr,
                        113, 168, 0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x75, 0x7C));

        // 17 <72> pushConstant: false
        // 18 <AC 14> jumpFalse: 40
        // ...
        // 40 <75> pushConstant: 0
        // 41 <7C> returnTop
        assertSame(0L, runMethod(rcvr,
                        114, 172, 0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x75, 0x7C));
    }

    // TODO: testSendSelector()

    @Test
    public void testSend() {
        for (int numArgs = 0; numArgs <= 2; numArgs++) {
            for (int selectorIndex = 0; selectorIndex < 16; selectorIndex++) {
                assertSend(numArgs, selectorIndex, 208 + (numArgs << 4) + selectorIndex);
            }
        }
    }

    private static void assertSend(final int numArgs, final int selectorIndex, final int... sendBytecodes) {
        final NativeObject selector = NativeObject.newNativeBytes(image.getByteSymbolClass(), new byte[]{'t', 'e', 's', 't'});
        final ClassObject receiverClass = new ClassObject(image, image.metaClass, 0);
        receiverClass.setFormat(0);
        final PointersObject receiver = new PointersObject(receiverClass);

        // Return an array containing the receiver followed by every argument, in order.
        final int[] calleeBytecodes = new int[numArgs + 4];
        calleeBytecodes[0] = 112;
        for (int i = 0; i < numArgs; i++) {
            calleeBytecodes[i + 1] = 16 + i;
        }
        calleeBytecodes[numArgs + 1] = 138;
        calleeBytecodes[numArgs + 2] = 128 + numArgs + 1;
        calleeBytecodes[numArgs + 3] = 124;
        final CompiledCodeObject callee = makeMethod(makeHeaderWord(numArgs, numArgs, 2, false, true), new Object[0], calleeBytecodes);
        final ClassObject methodDictClass = new ClassObject(image, image.metaClass, 0);
        methodDictClass.setFormat(METHOD_DICT.NAMES);
        final VariablePointersObject methodDict = new VariablePointersObject(methodDictClass, methodDictClass.getLayout(), 2);
        final int index = selector.getSqueakHashInt() & 1;
        methodDict.putIntoVariablePart(index, selector);
        final Object[] methods = createDummyLiterals(2);
        methods[index] = callee;
        methodDict.instVarAtPut0Slow(METHOD_DICT.VALUES, image.asArrayOfObjects(methods));
        receiverClass.setMethodDict(methodDict);

        // Keep a value below the send operands to check that the send preserves the stack.
        final int[] callerBytecodes = new int[numArgs + sendBytecodes.length + 5];
        callerBytecodes[0] = 114;
        callerBytecodes[1] = 112;
        for (int i = 0; i < numArgs; i++) {
            callerBytecodes[i + 2] = 16 + i;
        }
        System.arraycopy(sendBytecodes, 0, callerBytecodes, numArgs + 2, sendBytecodes.length);
        callerBytecodes[callerBytecodes.length - 3] = 138;
        callerBytecodes[callerBytecodes.length - 2] = 130;
        callerBytecodes[callerBytecodes.length - 1] = 124;
        final Object[] literals = createDummyLiterals(selectorIndex + 1);
        literals[selectorIndex] = selector;
        final CompiledCodeObject caller = makeMethod(makeHeaderWord(numArgs, numArgs, literals.length + 2, false, true), literals, callerBytecodes);
        final Object[] arguments = getTestObjects(numArgs);
        final ArrayObject result = (ArrayObject) runMethod(caller, receiver, arguments);
        assertEquals(2, result.size());
        assertSame(BooleanObject.FALSE, result.getObject(0));
        final ArrayObject sendResult = (ArrayObject) result.getObject(1);
        assertEquals(numArgs + 1, sendResult.size());
        assertSame(receiver, sendResult.getObject(0));
        for (int i = 0; i < numArgs; i++) {
            assertSame(arguments[i], sendResult.getObject(i + 1));
        }
    }

    private static Object[] createDummyLiterals(final int numLiterals) {
        return ArrayUtils.withAll(numLiterals, NilObject.SINGLETON);
    }

    private static Object[] getTestObjects(final int n) {
        final List<Object> list = new ArrayList<>();
        while (list.size() < n) {
            list.add(getTestObject());
        }
        return list.toArray();
    }

    private static ArrayObject getTestObject() {
        return image.asArrayOfObjects(NilObject.SINGLETON, BooleanObject.FALSE, BooleanObject.TRUE, image.characterClass, image.metaClass,
                        image.schedulerAssociation, image.smallIntegerClass, image.smalltalk,
                        image.specialObjectsArray);
    }

    @Test
    public void testPushToStackUsesCurrentStackPointer() {
        // One node used with two frames of different stack depths, as by a shared primitive node.
        final CompiledCodeObject code = makeMethod(makeHeaderWord(0, 5, 2, false, true), new Object[0], 0x7C);
        for (final int sp : new int[]{1, 3}) {
            final VirtualFrame frame = Truffle.getRuntime().createVirtualFrame(FrameAccess.newWith(NilObject.SINGLETON, null, NilObject.SINGLETON), code.getFrameDescriptor());
            FrameAccess.setStackPointer(frame, sp);
            FrameAccess.pushToStack(frame, (long) sp);
            assertEquals(sp + 1, FrameAccess.getStackPointer(frame));
            assertEquals((long) sp, FrameAccess.getStackValue(frame, sp));
        }
    }

    @Test
    public void testLiteralWriteInvalidatesCachedLiteralVariable() {
        // 0 <40> pushLitVar: 0, 1 <7C> returnTop (the interpreter caches the read-only binding's value)
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 3, false, false), new Object[]{nilClassBinding}, 0x40, 0x7C);
        assertSame(image.nilClass, runMethod(method, NilObject.SINGLETON));
        final PointersObject arrayClassBinding = new PointersObject(nilClassBinding.getSqueakClass());
        arrayClassBinding.instVarAtPut0Slow(1, image.arrayClass);
        runPrimitive(69, method, 2L, arrayClassBinding); // CompiledMethod>>#objectAt:put:
        assertSame(image.arrayClass, runMethod(method, NilObject.SINGLETON));
    }

    @Test
    public void testCopiedMethodHasItsOwnFrameDescriptor() {
        final CompiledCodeObject original = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 0x7C);
        assertSame(original, original.getFrameDescriptor().getInfo());
        final CompiledCodeObject copy = new CompiledCodeObject(original); // as by shallowCopy
        assertSame(copy, copy.getFrameDescriptor().getInfo());
    }

    @Test
    public void testBytecodeWriteResetsFrameDescriptor() {
        // 0 <70> self, 1 <87> pop, 2 <70> self, 3 <7C> returnTop
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 0x70, 0x87, 0x70, 0x7C);
        final int oldNumSlots = method.getFrameDescriptor().getNumberOfSlots();
        method.atput0(method.getBytecodeOffset() + 1, 0x70); // pop -> self needs more stack slots
        assertTrue(method.getFrameDescriptor().getNumberOfSlots() > oldNumSlots);
    }

    @Test
    public void testContextSlotsAboveStackPointerAreNil() {
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 4, 2, false, false), new Object[0], 0x7C);
        final MaterializedFrame frame = Truffle.getRuntime().createMaterializedFrame(FrameAccess.newWith(NilObject.SINGLETON, null, NilObject.SINGLETON), method.getFrameDescriptor());
        final ContextObject contextObject = ContextObject.createMaterialized(frame);
        FrameAccess.setStackValue(frame, 0, BooleanObject.TRUE);
        FrameAccess.setStackValue(frame, 2, BooleanObject.TRUE); // stale value above the stack pointer
        FrameAccess.setStackPointer(frame, 1);
        assertSame(BooleanObject.TRUE, contextObject.atTemp(0));
        assertSame(NilObject.SINGLETON, contextObject.atTemp(2));
    }

    @Test
    public void testBytecodeWriteResetsSource() {
        // 0 <70> self, 1 <7C> returnTop
        final CompiledCodeObject method = makeMethod(makeHeaderWord(0, 0, 2, false, false), new Object[0], 0x70, 0x7C);
        final String oldContents = method.getSource().getCharacters().toString();
        method.atput0(method.getBytecodeOffset(), 0x71); // self -> true
        assertNotEquals(oldContents, method.getSource().getCharacters().toString());
    }

    @Test
    public void testShadowBlocksAreSharedPerStartPC() {
        // ^ [ :arg1 :arg2 | arg1 + arg2 ]
        final CompiledCodeObject method = makeMethod(2, new Object[]{NilObject.SINGLETON, NilObject.SINGLETON}, 0x8F, 0x02, 0x00, 0x04, 0x10, 0x11, 0xB0, 0x7D, 0x7C);
        final CompiledCodeObject block = ((BlockClosureObject) runMethod(method, 1L)).getCompiledBlock();
        // Closures loaded from an image or given a new start pc must use the same shadow block.
        assertSame(block, method.getOrCreateShadowBlock(block.getOuterMethodStartPC()));
    }

    @Test
    public void testTrivialCode() {
        assertTrue(isTrivial(0x70, 0x7C)); // ^ self
        assertTrue(isTrivial(0x00, 0x7C)); // ^ instVar0
        assertTrue(isTrivial(0x10, 0x60, 0x78)); // instVar0 := arg
        assertTrue(isTrivial(0x80, 0x40, 0x7C)); // ^ arg, with an extended push
        assertTrue(isTrivial(0x10, 0x76, 0xB0, 0x7C)); // ^ arg + 1
        assertTrue(isTrivial(0x10, 0x73, 0xC6, 0x7C)); // ^ arg == nil
        assertTrue(isTrivial(0x71, 0x98, 0x7A, 0x79)); // true ifTrue: [^ false]. ^ true
        assertTrue(isTrivial(0xA4, 0x00, 0x78)); // long jump forward

        assertFalse(isTrivial(0x70, 0xD0, 0x7C)); // send
        assertFalse(isTrivial(0x10, 0x76, 0xB8, 0x7C)); // special selector without fast path
        assertFalse(isTrivial(0x89, 0x7C)); // ^ thisContext
        assertFalse(isTrivial(0x8A, 0x00, 0x7C)); // ^ Array new: 0
        assertFalse(isTrivial(0x70, 0x87, 0xA3, 0xFC, 0x78)); // long jump backward
        assertFalse(isTrivial(0x70, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x88, 0x87, 0x7C)); // too long
    }

    @Test
    public void testTrivialCodeStaysTrivialOnFastPath() {
        final CompiledCodeObject method = makeMethod(makeHeaderWord(1, 1, 2, false, false), new Object[0], 0x10, 0x76, 0xB0, 0x7C); // ^ arg + 1
        assertEquals(3L, runMethod(method, NilObject.SINGLETON, 2L));
        assertTrue(isTrivial(method));
    }

    @Test
    public void testTrivialShadowBlocks() {
        // ^ [ :arg1 :arg2 | arg1 + arg2 ]
        final CompiledCodeObject method = makeMethod(2, new Object[]{NilObject.SINGLETON, NilObject.SINGLETON}, 0x8F, 0x02, 0x00, 0x04, 0x10, 0x11, 0xB0, 0x7D, 0x7C);
        assertFalse(isTrivial(method));
        assertTrue(isTrivial(((BlockClosureObject) runMethod(method, 1L)).getCompiledBlock()));
        // ^ [ ^ self ], with a non-local return
        final CompiledCodeObject methodWithReturn = makeMethod(2, new Object[]{NilObject.SINGLETON, NilObject.SINGLETON}, 0x8F, 0x00, 0x00, 0x02, 0x70, 0x7C, 0x7C);
        assertFalse(isTrivial(((BlockClosureObject) runMethod(methodWithReturn, 1L)).getCompiledBlock()));
    }

    private static boolean isTrivial(final int... intbytes) {
        return isTrivial(makeMethod(makeHeaderWord(1, 1, 2, false, false), new Object[0], intbytes));
    }

    private static boolean isTrivial(final CompiledCodeObject code) {
        return ((StartContextRootNode) code.getCallTarget().getRootNode()).isTrivial();
    }
}
