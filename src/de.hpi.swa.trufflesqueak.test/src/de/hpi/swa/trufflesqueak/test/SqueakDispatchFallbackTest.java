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
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;

import org.junit.Test;

/**
 * Tests sends whose lookup fails: the messages passed to {@code doesNotUnderstand:} and
 * {@code cannotInterpret:} record the class in which each lookup pass started, and DNU shortcuts
 * are called without a message.
 */
@SuppressWarnings("static-method")
public final class SqueakDispatchFallbackTest extends AbstractSqueakTestCaseWithImage {
    private static final String SHORTCUTS = "#(#tsDnu0: #tsDnu1:selector: #tsDnu2:and:selector: #tsDnu3:and:and:selector:)";

    /** A class whose instances understand the shortcut selectors and answer their arguments. */
    private static final String SHORTCUT_CLASS = String.join(" ",
                    "a := Object newSubclass.",
                    "a compileSilently: 'tsDnu0: selector ^ {selector}'.",
                    "a compileSilently: 'tsDnu1: arg1 selector: selector ^ {arg1. selector}'.",
                    "a compileSilently: 'tsDnu2: arg1 and: arg2 selector: selector ^ {arg1. arg2. selector}'.",
                    "a compileSilently: 'tsDnu3: arg1 and: arg2 and: arg3 selector: selector ^ {arg1. arg2. arg3. selector}'.",
                    "a compileSilently: 'doesNotUnderstand: aMessage ^ aMessage'.");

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

    /*
     * DNU shortcuts
     */

    private static void defineShortcutPrimitive() {
        patchMethod("Object class", "tsSetDNUShortcuts:",
                        "tsSetDNUShortcuts: anArray <primitive: ''primitiveSetDNUShortcutSelectors'' module: ''TruffleSqueakPlugin''> ^ self primitiveFailed");
    }

    /** Evaluates the script with the given shortcuts and removes them afterwards. */
    private static String withShortcuts(final String shortcuts, final String script) {
        return "[Object tsSetDNUShortcuts: " + shortcuts + ". " + script + "] ensure: [Object tsSetDNUShortcuts: #()].";
    }

    /** A shortcut is called with the arguments of the send followed by the selector. */
    @Test
    public void testShortcuts() {
        defineShortcutPrimitive();
        patchMethod("Object", "tsSendShortcut0:", "tsSendShortcut0: x ^ x tsShortcut0");
        patchMethod("Object", "tsSendShortcut1:", "tsSendShortcut1: x ^ x tsShortcut1: 1");
        patchMethod("Object", "tsSendShortcut2:", "tsSendShortcut2: x ^ x tsShortcut2: 1 with: 2");
        patchMethod("Object", "tsSendShortcut3:", "tsSendShortcut3: x ^ x tsShortcut3: 1 with: 2 with: 3");
        patchMethod("Object", "tsSendShortcut4:", "tsSendShortcut4: x ^ x tsShortcut4: 1 with: 2 with: 3 with: 4");
        final String script = String.join(" ",
                        "| a sender results |",
                        SHORTCUT_CLASS,
                        "sender := Object new.",
                        withShortcuts(SHORTCUTS, "results := (1 to: 3) collect: [:i | {sender tsSendShortcut0: a new. sender tsSendShortcut1: a new. sender tsSendShortcut2: a new." +
                                        " sender tsSendShortcut3: a new. sender tsSendShortcut4: a new}]"),
                        "results allSatisfy: [:r | (r first: 4) = #(#(#tsShortcut0) #(1 #tsShortcut1:) #(1 2 #tsShortcut2:with:) #(1 2 3 #tsShortcut3:with:with:))",
                        "    and: [r last selector == #tsShortcut4:with:with:with: and: [r last arguments = #(1 2 3 4) and: [r last lookupClass == a]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendShortcut0", "tsShortcut0");
        assertEvaluatesToTrue(script);
    }

    /**
     * A perform with an arguments array does not know the number of arguments in advance, the
     * shortcut is resolved on each call.
     */
    @Test
    public void testShortcutsOfPerformWithArguments() {
        defineShortcutPrimitive();
        patchMethod("Object", "tsPerformShortcut:with:", "tsPerformShortcut: x with: arguments ^ x perform: #tsPerformShortcutProbe withArguments: arguments");
        assertEvaluatesToTrue(
                        "| a sender results last |",
                        SHORTCUT_CLASS,
                        "sender := Object new.",
                        withShortcuts(SHORTCUTS, "results := (1 to: 3) collect: [:i | #(#() #(1) #(1 2) #(1 2 3) #(1 2 3 4)) collect: [:arguments | sender tsPerformShortcut: a new with: arguments]]"),
                        "last := sender tsPerformShortcut: a new with: #(1).",
                        "(results allSatisfy: [:r | (r first: 4) = #(#(#tsPerformShortcutProbe) #(1 #tsPerformShortcutProbe) #(1 2 #tsPerformShortcutProbe) #(1 2 3 #tsPerformShortcutProbe))",
                        "    and: [r last selector == #tsPerformShortcutProbe and: [r last arguments = #(1 2 3 4)]]])",
                        "    and: [last selector == #tsPerformShortcutProbe and: [last arguments = #(1)]]");
    }

    /** Send sites follow the configuration of the shortcuts. */
    @Test
    public void testShortcutsCanBeToggled() {
        defineShortcutPrimitive();
        defineSender("tsSendToggleProbe", "tsToggleProbe");
        final String script = String.join(" ",
                        "| a sender before during after |",
                        SHORTCUT_CLASS,
                        "sender := Object new.",
                        "before := sender tsSendToggleProbe: a new.",
                        withShortcuts(SHORTCUTS, "during := sender tsSendToggleProbe: a new"),
                        "after := sender tsSendToggleProbe: a new.",
                        "before selector == #tsToggleProbe and: [during = #(#tsToggleProbe) and: [after selector == #tsToggleProbe]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendToggleProbe", "tsToggleProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * A receiver that does not understand the shortcut selector gets {@code doesNotUnderstand:}
     * until its class implements the shortcut selector, and again after the method was removed.
     */
    @Test
    public void testShortcutMethodAddedAndRemoved() {
        defineShortcutPrimitive();
        defineSender("tsSendLateProbe", "tsLateProbe");
        final String script = String.join(" ",
                        "| a sender before during after |",
                        "a := Object newSubclass. a compileSilently: 'doesNotUnderstand: aMessage ^ aMessage'.",
                        "sender := Object new.",
                        withShortcuts(SHORTCUTS, String.join(" ",
                                        "before := sender tsSendLateProbe: a new.",
                                        "a compileSilently: 'tsDnu0: selector ^ {selector}'.",
                                        "during := sender tsSendLateProbe: a new.",
                                        "a removeSelectorSilently: #tsDnu0:.",
                                        "after := sender tsSendLateProbe: a new")),
                        "before selector == #tsLateProbe and: [during = #(#tsLateProbe) and: [after selector == #tsLateProbe]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendLateProbe", "tsLateProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * Sends whose lookup does not start in the class of the receiver do not use shortcuts, so that
     * the message records the lookup class.
     */
    @Test
    public void testShortcutsAreNotUsedForSuperSends() {
        defineShortcutPrimitive();
        assertEvaluatesToTrue(
                        "| a leaf results |",
                        SHORTCUT_CLASS,
                        "leaf := a newSubclass.",
                        "leaf compileSilently: 'tsSuperSend ^ super tsMissingInSuper'.",
                        "leaf compileSilently: 'tsSelfSend ^ self tsMissingInSelf'.",
                        withShortcuts(SHORTCUTS,
                                        "results := (1 to: 3) collect: [:i | {leaf new tsSuperSend. leaf new tsSelfSend. leaf new perform: #tsMissingInSuper withArguments: #() inSuperclass: a}]"),
                        "results allSatisfy: [:r | r first selector == #tsMissingInSuper and: [r first lookupClass == a",
                        "    and: [r second = #(#tsMissingInSelf) and: [r third selector == #tsMissingInSuper and: [r third lookupClass == a]]]]]");
    }

    /**
     * A send that uses a shortcut and a super send that must not use it fail the same lookup, but
     * call different methods. Their send sites must not invalidate the caches of each other.
     */
    @Test
    public void testShortcutAndMessageFallbackOfSameLookup() {
        defineShortcutPrimitive();
        defineSender("tsSendSharedLookupProbe", "tsSharedLookupProbe");
        evaluate(String.join(" ",
                        "| a leaf |",
                        SHORTCUT_CLASS,
                        "leaf := a newSubclass.",
                        "leaf compileSilently: 'tsSuperSend ^ super tsSharedLookupProbe'.",
                        "Smalltalk at: #TsSharedLookupBase put: a. Smalltalk at: #TsSharedLookupLeaf put: leaf"));
        try {
            evaluate("Object tsSetDNUShortcuts: " + SHORTCUTS);
            final String script = "(Object new tsSendSharedLookupProbe: TsSharedLookupBase new) = #(#tsSharedLookupProbe) and: [TsSharedLookupLeaf new tsSuperSend lookupClass == TsSharedLookupBase]";
            for (int i = 0; i < 3; i++) {
                assertEvaluatesToTrue(script);
                assertEquals(0, findSendNode("tsSendSharedLookupProbe", "tsSharedLookupProbe").getNumOutdatedClasses());
            }
        } finally {
            evaluate("Object tsSetDNUShortcuts: #(). Smalltalk globals removeKey: #TsSharedLookupBase; removeKey: #TsSharedLookupLeaf");
        }
    }

    /** A shortcut method with an unexpected number of arguments is ignored. */
    @Test
    public void testMisconfiguredShortcut() {
        defineShortcutPrimitive();
        defineSender("tsSendMisconfiguredProbe", "tsMisconfiguredProbe");
        assertEvaluatesToTrue(
                        "| a result |",
                        SHORTCUT_CLASS,
                        withShortcuts("#(#tsDnu1:selector:)", "result := Object new tsSendMisconfiguredProbe: a new"),
                        "result selector == #tsMisconfiguredProbe");
    }

    /** The primitive only accepts up to four symbols or nils. */
    @Test
    public void testShortcutPrimitiveArguments() {
        defineShortcutPrimitive();
        defineSender("tsSendPartialProbe", "tsPartialProbe");
        assertEvaluatesToTrue(
                        "| failed |",
                        "failed := [:shortcuts | [Object tsSetDNUShortcuts: shortcuts. false] on: Error do: [:e | e return: true]].",
                        "[(failed value: #(1)) and: [(failed value: #(#a #b #c #d #e)) and: [(failed value: 3) and: [(failed value: {'tsDnu0:'})]]]]",
                        "    ensure: [Object tsSetDNUShortcuts: #()]");
        /* A nil entry means that there is no shortcut for that number of arguments. */
        assertEvaluatesToTrue(
                        "| a result |",
                        SHORTCUT_CLASS,
                        withShortcuts("{nil. #tsDnu1:selector:}", "result := Object new tsSendPartialProbe: a new"),
                        "result selector == #tsPartialProbe");
    }

    private static void assertShortcutsState(final boolean expectedPresent) {
        context.enter();
        try {
            final SqueakImageContext image = SqueakImageContext.getSlow();
            assertEquals(expectedPresent, image.hasDNUShortcuts());
            assertEquals(!expectedPresent, image.getDnuShortcutsAbsent().isValid());
        } finally {
            context.leave();
        }
    }

    /**
     * A megamorphic send site that first sees a failed lookup while shortcuts are already set
     * must still use the shortcut, and clearing shortcuts restores the assumption for new sites.
     */
    @Test
    public void testMegamorphicSiteCreatedWhileShortcutsAreSet() {
        defineShortcutPrimitive();
        defineSender("tsSendWhileShortcutsSetProbe", "tsWhileShortcutsSetProbe");
        try {
            evaluate("Object tsSetDNUShortcuts: " + SHORTCUTS);
            assertShortcutsState(true);
            makeMegamorphic("tsSendWhileShortcutsSetProbe", "tsWhileShortcutsSetProbe");
            assertEvaluatesToTrue(
                    "| a |",
                    SHORTCUT_CLASS,
                    "(1 to: 3) allSatisfy: [:i | (Object new tsSendWhileShortcutsSetProbe: a new) = #(#tsWhileShortcutsSetProbe)]");
        } finally {
            evaluate("Object tsSetDNUShortcuts: #()");
        }
        assertShortcutsState(false);
    }

    /** Querying shortcut selectors while none are configured answers {@code null}. */
    @Test
    public void testGetDNUShortcutSelectorWhenUnset() {
        context.enter();
        try {
            final SqueakImageContext image = SqueakImageContext.getSlow();
            assertFalse(image.hasDNUShortcuts());
            assertNull(image.getDNUShortcutSelector(0));
            assertNull(image.getDNUShortcutSelector(3));
            assertNull(image.getDNUShortcutSelector(-1));
        } finally {
            context.leave();
        }
    }
}
