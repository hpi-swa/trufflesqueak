/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.RECEIVERS;
import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.defineSender;
import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.findSendNode;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests sends whose lookup fails: the messages passed to {@code doesNotUnderstand:} and
 * {@code cannotInterpret:} record the class in which each lookup pass started.
 */
@SuppressWarnings("static-method")
public final class SqueakDispatchFallbackTest extends AbstractSqueakTestCaseWithImage {
    private static void assertEvaluatesToTrue(final String... lines) {
        assertTrue((boolean) evaluate(String.join(" ", lines)));
    }

    /**
     * Sends the probe to receivers that do not understand it until the send site is megamorphic,
     * so that failed lookups are no longer cached and use the megamorphic call.
     */
    private static void makeMegamorphic(final String sender, final String probe) {
        evaluate(RECEIVERS + " do: [:x | [Object new " + sender + ": x] on: MessageNotUnderstood do: [:e | e return: nil]]");
        assertTrue(findSendNode(sender, probe).isMegamorphicLookup());
    }

    /** The lookup class of a message is the class of the receiver, also at a shared send site. */
    @Test
    public void testLookupClassOfDoesNotUnderstand() {
        defineSender("tsSendDNUProbe", "tsDNUProbe");
        final String script = String.join(" ",
                        "| a b |",
                        "a := Object newSubclass. a compileSilently: 'doesNotUnderstand: aMessage ^ aMessage lookupClass'.",
                        "b := a newSubclass.",
                        "({a new. b new. a new. b new} collect: [:x | Object new tsSendDNUProbe: x]) = {a. b. a. b}");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendDNUProbe", "tsDNUProbe");
        assertEvaluatesToTrue(script);
    }

    /** The lookup of a super send starts in the superclass of the method's class. */
    @Test
    public void testLookupClassOfSuperSend() {
        assertEvaluatesToTrue(
                        "| base leaf |",
                        "base := Object newSubclass. base compileSilently: 'doesNotUnderstand: aMessage ^ aMessage lookupClass'.",
                        "leaf := base newSubclass.",
                        "leaf compileSilently: 'tsSuperSend ^ super tsMissingInSuper'.",
                        "leaf compileSilently: 'tsSelfSend ^ self tsMissingInSelf'.",
                        "(1 to: 3) allSatisfy: [:i | leaf new tsSuperSend == base and: [leaf new tsSelfSend == leaf]]");
    }

    /** A nil method dictionary sends {@code cannotInterpret:} to the receiver. */
    @Test
    public void testCannotInterpret() {
        defineSender("tsSendCIProbe", "tsCIProbe");
        final String script = String.join(" ",
                        "| base leaf leafDict messages |",
                        "base := Object newSubclass. base compileSilently: 'cannotInterpret: aMessage ^ aMessage'.",
                        "base compileSilently: 'tsCIProbe ^ 42'.",
                        "leaf := base newSubclass. leafDict := leaf methodDict.",
                        "(Object new tsSendCIProbe: leaf basicNew) = 42 ifFalse: [^ false].",
                        "[leaf methodDict: nil. messages := (1 to: 3) collect: [:i | Object new tsSendCIProbe: leaf basicNew]]",
                        "    ensure: [leaf methodDict: leafDict].",
                        "(messages allSatisfy: [:m | m selector == #tsCIProbe and: [m lookupClass == leaf and: [m arguments isEmpty]]])",
                        "    and: [(Object new tsSendCIProbe: leaf basicNew) = 42]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendCIProbe", "tsCIProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If the lookup of {@code cannotInterpret:} runs into a nil method dictionary as well, the
     * message is wrapped in a {@code cannotInterpret:} message, whose lookup class is the class in
     * which that lookup started.
     */
    @Test
    public void testNestedCannotInterpret() {
        defineSender("tsSendNestedCIProbe", "tsNestedCIProbe");
        final String script = String.join(" ",
                        "| base middle leaf middleDict leafDict messages |",
                        "base := Object newSubclass. base compileSilently: 'cannotInterpret: aMessage ^ aMessage'.",
                        "middle := base newSubclass. leaf := middle newSubclass.",
                        "middleDict := middle methodDict. leafDict := leaf methodDict.",
                        "[middle methodDict: nil. leaf methodDict: nil.",
                        "    messages := (1 to: 3) collect: [:i | Object new tsSendNestedCIProbe: leaf basicNew]]",
                        "    ensure: [middle methodDict: middleDict. leaf methodDict: leafDict].",
                        "messages allSatisfy: [:m | | inner |",
                        "    inner := m arguments first.",
                        "    m selector == #cannotInterpret: and: [m lookupClass == middle and: [m arguments size = 1",
                        "        and: [inner selector == #tsNestedCIProbe and: [inner lookupClass == leaf and: [inner arguments isEmpty]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendNestedCIProbe", "tsNestedCIProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If {@code cannotInterpret:} is not understood, the message is wrapped in a
     * {@code cannotInterpret:} message and {@code doesNotUnderstand:} is sent instead.
     */
    @Test
    public void testCannotInterpretNotUnderstood() {
        defineSender("tsSendCIMissingProbe", "tsCIMissingProbe");
        final String script = String.join(" ",
                        "| root leaf leafDict messages |",
                        "root := Object newSubclass. root compileSilently: 'doesNotUnderstand: aMessage ^ aMessage'.",
                        "leaf := root newSubclass. leafDict := leaf methodDict.",
                        "[root superclass: nil. leaf methodDict: nil.",
                        "    messages := (1 to: 3) collect: [:i | Object new tsSendCIMissingProbe: leaf basicNew]]",
                        "    ensure: [leaf methodDict: leafDict. root superclass: Object].",
                        "messages allSatisfy: [:m | | inner |",
                        "    inner := m arguments first.",
                        "    m selector == #cannotInterpret: and: [m lookupClass == root and: [m arguments size = 1",
                        "        and: [inner selector == #tsCIMissingProbe and: [inner lookupClass == leaf and: [inner arguments isEmpty]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendCIMissingProbe", "tsCIMissingProbe");
        assertEvaluatesToTrue(script);
    }
}
