/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.RECEIVERS;
import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.defineSender;
import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.findSend0Node;
import static de.hpi.swa.trufflesqueak.test.SqueakSendDispatchTest.findSend1Node;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.oracle.truffle.api.Assumption;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;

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
        assertTrue(findSend0Node(sender, probe).isMegamorphicLookup());
    }

    /**
     * Same as {@link #makeMegamorphic}, for a sender whose probe takes one argument
     * ({@link de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector1Node.Dispatch1Node}).
     */
    private static void makeMegamorphic1(final String sender, final String probe) {
        evaluate(RECEIVERS + " do: [:x | [Object new " + sender + ": x] on: MessageNotUnderstood do: [:e | e return: nil]]");
        assertTrue(findSend1Node(sender, probe).isMegamorphicLookup());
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
                assertEquals(0, findSend0Node("tsSendSharedLookupProbe", "tsSharedLookupProbe").getNumOutdatedClasses());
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
            assertFalse(image.hasDNUShortcuts());
            assertNull(image.getDNUShortcutSelector(0));
            assertNull(image.getDNUShortcutSelector(3));
            assertNull(image.getDNUShortcutSelector(-1));
        } finally {
            context.leave();
        }
    }

    /**
     * An object used as a method whose class does not understand {@code run:with:in:} receives
     * {@code doesNotUnderstand:} for {@code run:with:in:} with the outer selector, arguments, and
     * receiver (not the outer receiver's {@code doesNotUnderstand:}).
     */
    @Test
    public void testObjectAsMethodWithoutRunWithIn() {
        defineSender("tsSendOamProbe", "tsOamProbe");
        patchMethod("Object", "tsSendOam1Probe:", "tsSendOam1Probe: x ^ x tsOam1Probe: 42");
        final String script = String.join(" ",
                        "| oamClass recvClass oam recv results0 results1 |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage selector. aMessage arguments. aMessage lookupClass}'.",
                        "recvClass := Object newSubclass.",
                        "recvClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongReceiver'.",
                        "oam := oamClass new. recv := recvClass new.",
                        "[recvClass methodDict at: #tsOamProbe put: oam; at: #tsOam1Probe: put: oam.",
                        "    #tsOamProbe flushCache. #tsOam1Probe: flushCache.",
                        "    results0 := (1 to: 3) collect: [:i | Object new tsSendOamProbe: recv].",
                        "    results1 := (1 to: 3) collect: [:i | Object new tsSendOam1Probe: recv]]",
                        "    ensure: [recvClass methodDict removeKey: #tsOamProbe ifAbsent: []; removeKey: #tsOam1Probe: ifAbsent: [].",
                        "        #tsOamProbe flushCache. #tsOam1Probe: flushCache].",
                        "(results0 allSatisfy: [:r | r first == oam and: [r second == #run:with:in:",
                        "        and: [r third = {#tsOamProbe. #(). recv} and: [r fourth == oamClass]]]])",
                        "    and: [results1 allSatisfy: [:r | r first == oam and: [r second == #run:with:in:",
                        "        and: [r third = {#tsOam1Probe:. #(42). recv} and: [r fourth == oamClass]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamProbe", "tsOamProbe");
        makeMegamorphic1("tsSendOam1Probe", "tsOam1Probe:");
        assertEvaluatesToTrue(script);
    }

    /**
     * With DNU shortcuts configured, an object used as a method without {@code run:with:in:} uses
     * the arity-3 shortcut on the object-as-method itself (not the outer send's arity or receiver).
     */
    @Test
    public void testObjectAsMethodWithoutRunWithInUsesArity3Shortcut() {
        defineShortcutPrimitive();
        defineSender("tsSendOamShortcutProbe", "tsOamShortcutProbe");
        final String script = String.join(" ",
                        "| oamClass recvClass oam recv results |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'tsDnu0: selector ^ #wrongArity'.",
                        "oamClass compileSilently: 'tsDnu3: arg1 and: arg2 and: arg3 selector: selector ^ {self. arg1. arg2. arg3. selector}'.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ #unexpectedDNU'.",
                        "recvClass := Object newSubclass.",
                        "recvClass compileSilently: 'tsDnu0: selector ^ #wrongReceiver'.",
                        "recvClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongReceiver'.",
                        "oam := oamClass new. recv := recvClass new.",
                        withShortcuts(SHORTCUTS, String.join(" ",
                                        "[recvClass methodDict at: #tsOamShortcutProbe put: oam. #tsOamShortcutProbe flushCache.",
                                        "    results := (1 to: 3) collect: [:i | Object new tsSendOamShortcutProbe: recv]]",
                                        "    ensure: [recvClass methodDict removeKey: #tsOamShortcutProbe ifAbsent: []. #tsOamShortcutProbe flushCache]")),
                        "results allSatisfy: [:r | r = {oam. #tsOamShortcutProbe. #(). recv. #run:with:in:}]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamShortcutProbe", "tsOamShortcutProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If the class of an object used as a method has a nil method dictionary, {@code cannotInterpret:}
     * is sent to that object for {@code run:with:in:}.
     */
    @Test
    public void testObjectAsMethodWithoutRunWithInCannotInterpret() {
        defineSender("tsSendOamCIProbe", "tsOamCIProbe");
        final String script = String.join(" ",
                        "| oamBase oamClass oamDict recvClass oam recv results |",
                        "oamBase := Object newSubclass. oamBase compileSilently: 'cannotInterpret: aMessage ^ {self. aMessage}'.",
                        "oamClass := oamBase newSubclass. oamDict := oamClass methodDict.",
                        "recvClass := Object newSubclass.",
                        "oam := oamClass new. recv := recvClass new.",
                        "[oamClass methodDict: nil. recvClass methodDict at: #tsOamCIProbe put: oam. #tsOamCIProbe flushCache.",
                        "    results := (1 to: 3) collect: [:i | Object new tsSendOamCIProbe: recv]]",
                        "    ensure: [oamClass methodDict: oamDict. recvClass methodDict removeKey: #tsOamCIProbe ifAbsent: []. #tsOamCIProbe flushCache].",
                        "results allSatisfy: [:r | | msg | msg := r second.",
                        "    r first == oam and: [msg selector == #run:with:in: and: [msg lookupClass == oamClass",
                        "        and: [msg arguments = {#tsOamCIProbe. #(). recv}]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamCIProbe", "tsOamCIProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If both the class and superclass of an object used as a method have nil method dictionaries,
     * {@code cannotInterpret:} wraps the {@code run:with:in:} message in a second
     * {@code cannotInterpret:} message recording the superclass as lookup class.
     */
    @Test
    public void testObjectAsMethodWithoutRunWithInNestedCannotInterpret() {
        defineSender("tsSendOamNestedCIProbe", "tsOamNestedCIProbe");
        final String script = String.join(" ",
                        "| oamBase oamMiddle oamClass middleDict leafDict recvClass oam recv results |",
                        "oamBase := Object newSubclass. oamBase compileSilently: 'cannotInterpret: aMessage ^ {self. aMessage}'.",
                        "oamMiddle := oamBase newSubclass. oamClass := oamMiddle newSubclass.",
                        "middleDict := oamMiddle methodDict. leafDict := oamClass methodDict.",
                        "recvClass := Object newSubclass.",
                        "oam := oamClass basicNew. recv := recvClass new.",
                        "[oamMiddle methodDict: nil. oamClass methodDict: nil.",
                        "    recvClass methodDict at: #tsOamNestedCIProbe put: oam. #tsOamNestedCIProbe flushCache.",
                        "    results := (1 to: 3) collect: [:i | Object new tsSendOamNestedCIProbe: recv]]",
                        "    ensure: [oamMiddle methodDict: middleDict. oamClass methodDict: leafDict.",
                        "        recvClass methodDict removeKey: #tsOamNestedCIProbe ifAbsent: []. #tsOamNestedCIProbe flushCache].",
                        "results allSatisfy: [:r | | msg inner |",
                        "    msg := r second. inner := msg arguments first.",
                        "    r first == oam and: [msg selector == #cannotInterpret: and: [msg lookupClass == oamMiddle and: [msg arguments size = 1",
                        "        and: [inner selector == #run:with:in: and: [inner lookupClass == oamClass",
                        "            and: [inner arguments = {#tsOamNestedCIProbe. #(). recv}]]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamNestedCIProbe", "tsOamNestedCIProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If the class of an object used as a method has a nil method dictionary and does not
     * understand {@code cannotInterpret:}, the {@code run:with:in:} message is wrapped in a
     * {@code cannotInterpret:} message and sent via {@code doesNotUnderstand:}.
     */
    @Test
    public void testObjectAsMethodWithoutRunWithInCannotInterpretNotUnderstood() {
        defineSender("tsSendOamCIMissingProbe", "tsOamCIMissingProbe");
        final String script = String.join(" ",
                        "| oamRoot oamClass oamDict recvClass oam recv results |",
                        "oamRoot := Object newSubclass. oamRoot compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage}'.",
                        "oamClass := oamRoot newSubclass. oamDict := oamClass methodDict.",
                        "recvClass := Object newSubclass.",
                        "oam := oamClass basicNew. recv := recvClass new.",
                        "[oamRoot superclass: nil. oamClass methodDict: nil.",
                        "    recvClass methodDict at: #tsOamCIMissingProbe put: oam. #tsOamCIMissingProbe flushCache.",
                        "    results := (1 to: 3) collect: [:i | Object new tsSendOamCIMissingProbe: recv]]",
                        "    ensure: [oamClass methodDict: oamDict. oamRoot superclass: Object.",
                        "        recvClass methodDict removeKey: #tsOamCIMissingProbe ifAbsent: []. #tsOamCIMissingProbe flushCache].",
                        "results allSatisfy: [:r | | msg inner |",
                        "    msg := r second. inner := msg arguments first.",
                        "    r first == oam and: [msg selector == #cannotInterpret: and: [msg lookupClass == oamRoot and: [msg arguments size = 1",
                        "        and: [inner selector == #run:with:in: and: [inner lookupClass == oamClass",
                        "            and: [inner arguments = {#tsOamCIMissingProbe. #(). recv}]]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamCIMissingProbe", "tsOamCIMissingProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * Adding {@code run:with:in:} to the class of an object used as a method invalidates a
     * cached fallback target, and removing it switches back to the fallback.
     */
    @Test
    public void testObjectAsMethodRunWithInAddedAndRemoved() {
        defineSender("tsSendOamToggleProbe", "tsOamToggleProbe");
        final String script = String.join(" ",
                        "| oamClass recvClass oam recv before during after |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage selector. aMessage arguments. aMessage lookupClass}'.",
                        "recvClass := Object newSubclass.",
                        "recvClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongReceiver'.",
                        "oam := oamClass new. recv := recvClass new.",
                        "[recvClass methodDict at: #tsOamToggleProbe put: oam. #tsOamToggleProbe flushCache.",
                        "    before := (1 to: 3) collect: [:i | Object new tsSendOamToggleProbe: recv].",
                        "    oamClass compileSilently: 'run: aSelector with: arguments in: aReceiver ^ {#ran. self. aSelector. arguments. aReceiver}'.",
                        "    during := (1 to: 3) collect: [:i | Object new tsSendOamToggleProbe: recv].",
                        "    oamClass removeSelectorSilently: #run:with:in:.",
                        "    after := (1 to: 3) collect: [:i | Object new tsSendOamToggleProbe: recv]]",
                        "    ensure: [oamClass removeSelectorSilently: #run:with:in:.",
                        "        recvClass methodDict removeKey: #tsOamToggleProbe ifAbsent: []. #tsOamToggleProbe flushCache].",
                        "(before allSatisfy: [:r | r first == oam and: [r second == #run:with:in:",
                        "        and: [r third = {#tsOamToggleProbe. #(). recv} and: [r fourth == oamClass]]]])",
                        "    and: [(during allSatisfy: [:r | r = {#ran. oam. #tsOamToggleProbe. #(). recv}])",
                        "    and: [after allSatisfy: [:r | r first == oam and: [r second == #run:with:in:",
                        "        and: [r third = {#tsOamToggleProbe. #(). recv} and: [r fourth == oamClass]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamToggleProbe", "tsOamToggleProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * If {@code run:with:in:} resolves to a non-method object on an object used as a method,
     * dispatch falls back to {@code doesNotUnderstand:} for {@code run:with:in:} on the outer
     * object-as-method instead of recursing into the non-method object.
     */
    @Test
    public void testObjectAsMethodWithNonMethodRunWithIn() {
        defineSender("tsSendOamNonMethodProbe", "tsOamNonMethodProbe");
        final String script = String.join(" ",
                        "| oamClass nonMethodClass recvClass oam nonMethod recv results |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage selector. aMessage arguments. aMessage lookupClass}'.",
                        "nonMethodClass := Object newSubclass.",
                        "nonMethodClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongNonMethod'.",
                        "recvClass := Object newSubclass.",
                        "recvClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongReceiver'.",
                        "oam := oamClass new. nonMethod := nonMethodClass new. recv := recvClass new.",
                        "[oamClass methodDict at: #run:with:in: put: nonMethod.",
                        "    recvClass methodDict at: #tsOamNonMethodProbe put: oam.",
                        "    #run:with:in: flushCache. #tsOamNonMethodProbe flushCache.",
                        "    results := (1 to: 3) collect: [:i | Object new tsSendOamNonMethodProbe: recv]]",
                        "    ensure: [oamClass methodDict removeKey: #run:with:in: ifAbsent: [].",
                        "        recvClass methodDict removeKey: #tsOamNonMethodProbe ifAbsent: [].",
                        "        #run:with:in: flushCache. #tsOamNonMethodProbe flushCache].",
                        "results allSatisfy: [:r | r first == oam and: [r second == #run:with:in:",
                        "    and: [r third = {#tsOamNonMethodProbe. #(). recv} and: [r fourth == oamClass]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendOamNonMethodProbe", "tsOamNonMethodProbe");
        assertEvaluatesToTrue(script);
    }

    /**
     * Builds a script exercising 5 selectors (exceeding {@code PERFORM_SELECTOR_CACHE_LIMIT = 4})
     * across 4 receiver subclasses (exceeding {@code DirectedSuperDispatchNaryPrimNode}'s cache
     * limit of 3) over two passes, hitting cached, indirect, and generic perform paths.
     */
    private static String performOamScript(final String senderPrefix) {
        return String.join(" ",
                        "| oamClass oam classes selectors sender results |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage selector. aMessage arguments. aMessage lookupClass}'.",
                        "oam := oamClass new.",
                        "classes := (1 to: 4) collect: [:i | Object newSubclass].",
                        "selectors := #(#tsOamPerformProbe1: #tsOamPerformProbe2: #tsOamPerformProbe3: #tsOamPerformProbe4: #tsOamPerformProbe5:).",
                        "sender := Object new.",
                        "results := OrderedCollection new.",
                        "[classes do: [:c | selectors do: [:s | c methodDict at: s put: oam]]. selectors do: [:s | s flushCache].",
                        "    2 timesRepeat: [selectors do: [:s | classes do: [:c | results add: {sender " + senderPrefix + " c new selector: s in: c. s. c}]]]]",
                        "    ensure: [classes do: [:c | selectors do: [:s | c methodDict removeKey: s ifAbsent: []]]. selectors do: [:s | s flushCache]].",
                        "results allSatisfy: [:entry | | r s cls |",
                        "    r := entry first. s := entry second. cls := entry third.",
                        "    r first == oam and: [r second == #run:with:in: and: [r fourth == oamClass",
                        "        and: [r third first == s and: [r third second = #(42) and: [r third third class == cls]]]]]]");
    }

    /**
     * {@code perform:withArguments:inSuperclass:} hitting an object used as a method without
     * {@code run:with:in:} dispatches {@code doesNotUnderstand:} to that object on cached,
     * indirect, and generic paths.
     */
    @Test
    public void testPerformInSuperclassObjectAsMethodWithoutRunWithIn() {
        patchMethod("Object", "tsPerformOam:selector:in:",
                        "tsPerformOam: x selector: s in: cls ^ x perform: s withArguments: #(42) inSuperclass: cls");
        assertEvaluatesToTrue(performOamScript("tsPerformOam:"));
    }

    /**
     * {@code Context>>#object:perform:withArguments:inClass:} hitting an object used as a method
     * without {@code run:with:in:} dispatches {@code doesNotUnderstand:} to that object on cached,
     * indirect, and generic paths.
     */
    @Test
    public void testPerformContextObjectAsMethodWithoutRunWithIn() {
        patchMethod("Object", "tsPerformContextOam:selector:in:",
                        "tsPerformContextOam: x selector: s in: cls ^ thisContext object: x perform: s withArguments: #(42) inClass: cls");
        assertEvaluatesToTrue(performOamScript("tsPerformContextOam:"));
    }

    /**
     * Negative lookups are cached without being treated as empty slots, so repeated lookups keep
     * {@code dispatchFailure} intact instead of recomputing it on every call.
     */
    @Test
    public void testNegativeLookupCachesResultAndPreservesDispatchFailure() {
        final ClassObject recvClass = (ClassObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'doesNotUnderstand: aMessage ^ #dnu'. c");
        context.enter();
        try {
            final NativeObject selector = image.asByteSymbol("tsNegCacheProbe");
            assertSame(SqueakImageContext.NOT_FOUND, image.lookup(recvClass, selector));
            final MethodCacheEntry entry = image.findMethodCacheEntry(recvClass, selector);
            assertTrue(entry.hasResult());
            assertNull(entry.getResult());

            final DispatchFailureResult first = entry.getOrCreateDispatchFailureResult(0);
            assertSame(SqueakImageContext.NOT_FOUND, image.lookup(recvClass, selector));
            assertTrue(entry.hasResult());
            assertNull(entry.getResult());
            assertSame(first, entry.getOrCreateDispatchFailureResult(0));

            entry.setResult(null);
            assertSame(first, entry.getOrCreateDispatchFailureResult(0));
        } finally {
            context.leave();
        }
    }

    /**
     * Resolving an object-as-method whose {@code run:with:in:} maps to a non-method object must
     * keep that non-method object in the method cache rather than caching a negative lookup.
     */
    @Test
    public void testObjectAsMethodNonMethodRunWithInPreservedInMethodCache() {
        defineSender("tsSendOamNonMethodCacheProbe", "tsOamNonMethodCacheProbe");
        final Object[] setup = new Object[2];
        evaluate(String.join(" ",
                        "| oamClass nonMethodClass recvClass oam nonMethod |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ #oamDnu'.",
                        "nonMethodClass := Object newSubclass.",
                        "recvClass := Object newSubclass.",
                        "oam := oamClass new. nonMethod := nonMethodClass new.",
                        "Smalltalk at: #TsOamNonMethodSetup put: {oamClass. nonMethod. recvClass. oam}"));
        try {
            makeMegamorphic("tsSendOamNonMethodCacheProbe", "tsOamNonMethodCacheProbe");
            evaluate(String.join(" ",
                            "| s oamClass nonMethod recvClass oam |",
                            "s := Smalltalk at: #TsOamNonMethodSetup.",
                            "oamClass := s first. nonMethod := s second. recvClass := s third. oam := s fourth.",
                            "oamClass methodDict at: #run:with:in: put: nonMethod.",
                            "recvClass methodDict at: #tsOamNonMethodCacheProbe put: oam.",
                            "#run:with:in: flushCache. #tsOamNonMethodCacheProbe flushCache."));
            assertEvaluatesToTrue("(Object new tsSendOamNonMethodCacheProbe: (Smalltalk at: #TsOamNonMethodSetup) third new) == #oamDnu");
            setup[0] = evaluate("(Smalltalk at: #TsOamNonMethodSetup) first");
            setup[1] = evaluate("(Smalltalk at: #TsOamNonMethodSetup) second");
            context.enter();
            try {
                assertSame(setup[1], image.lookup((ClassObject) setup[0], image.runWithInSelector));
            } finally {
                context.leave();
            }
        } finally {
            evaluate(String.join(" ",
                            "| s | s := Smalltalk at: #TsOamNonMethodSetup.",
                            "s first methodDict removeKey: #run:with:in: ifAbsent: [].",
                            "s third methodDict removeKey: #tsOamNonMethodCacheProbe ifAbsent: [].",
                            "#run:with:in: flushCache. #tsOamNonMethodCacheProbe flushCache.",
                            "Smalltalk globals removeKey: #TsOamNonMethodSetup."));
        }
    }

    /**
     * Primitive 116 ({@code CompiledCode>>#flushCache}) must clear cached dispatch failures that
     * reference the flushed fallback method, not only entries whose lookup result is that method.
     */
    @Test
    public void testFlushMethodCacheForMethodClearsDispatchFailure() {
        defineSender("tsSendPrim116FallbackProbe", "tsPrim116FallbackProbe");
        evaluate(String.join(" ",
                        "| a b |",
                        "a := Object newSubclass. a compileSilently: 'doesNotUnderstand: aMessage ^ #old'.",
                        "b := Object newSubclass. b compileSilently: 'doesNotUnderstand: aMessage ^ #new'.",
                        "Smalltalk at: #TsPrim116Class put: a. Smalltalk at: #TsPrim116Old put: (a >> #doesNotUnderstand:).",
                        "Smalltalk at: #TsPrim116New put: (b >> #doesNotUnderstand:)."));
        try {
            makeMegamorphic("tsSendPrim116FallbackProbe", "tsPrim116FallbackProbe");
            assertEvaluatesToTrue("(Object new tsSendPrim116FallbackProbe: TsPrim116Class new) == #old");
            /* Mutate the backing values array directly so neither primitive 116 nor 119 runs yet. */
            evaluate("| values | values := TsPrim116Class methodDict instVarNamed: #array. values at: (values indexOf: TsPrim116Old) put: TsPrim116New");
            /* Still cached across negative lookups until primitive 116 runs on the old method. */
            assertEvaluatesToTrue("(Object new tsSendPrim116FallbackProbe: TsPrim116Class new) == #old");
            evaluate("TsPrim116Old flushCache");
            assertEvaluatesToTrue("(Object new tsSendPrim116FallbackProbe: TsPrim116Class new) == #new");
            /* MethodDictionary>>#at:put: overwrites an existing key using only primitive 116. */
            evaluate("TsPrim116Class methodDict at: #doesNotUnderstand: put: TsPrim116Old");
            assertEvaluatesToTrue("(Object new tsSendPrim116FallbackProbe: TsPrim116Class new) == #old");
        } finally {
            evaluate(String.join(" ",
                            "TsPrim116Class methodDict at: #doesNotUnderstand: put: TsPrim116Old.",
                            "#doesNotUnderstand: flushCache.",
                            "Smalltalk globals removeKey: #TsPrim116Class; removeKey: #TsPrim116Old; removeKey: #TsPrim116New."));
        }
    }

    /**
     * All-{@code nil} shortcut arrays disable shortcuts like {@code #()}, and setting an unchanged
     * shortcut configuration does not invalidate assumptions or flush the method cache.
     */
    @Test
    public void testAllNilShortcutsAndNoOpFlush() {
        defineShortcutPrimitive();
        defineSender("tsSendNoOpShortcutProbe", "tsNoOpShortcutProbe");
        final ClassObject recvClass = (ClassObject) evaluate(
                        "| a | " + SHORTCUT_CLASS + " Smalltalk at: #TsNoOpShortcutClass put: a. a");
        try {
            assertEvaluatesToTrue("(Object new tsSendNoOpShortcutProbe: TsNoOpShortcutClass new) selector == #tsNoOpShortcutProbe");
            final Dispatch0Node sendNode = findSend0Node("tsSendNoOpShortcutProbe", "tsNoOpShortcutProbe");
            assertEquals(0, sendNode.getNumOutdatedClasses());

            final Assumption initialAssumption;
            context.enter();
            try {
                initialAssumption = image.getDnuShortcutsAbsent();
                final NativeObject selector = image.asByteSymbol("tsNoOpCacheProbe");
                assertSame(SqueakImageContext.NOT_FOUND, image.lookup(recvClass, selector));
                final MethodCacheEntry entry = image.findMethodCacheEntry(recvClass, selector);
                final DispatchFailureResult cachedFailure = entry.getOrCreateDispatchFailureResult(0);
                image.setDNUShortcutSelectors(new NativeObject[]{null, null});
                assertFalse(image.hasDNUShortcuts());
                assertSame(initialAssumption, image.getDnuShortcutsAbsent());
                assertTrue(entry.hasResult());
                assertSame(cachedFailure, entry.getOrCreateDispatchFailureResult(0));
            } finally {
                context.leave();
            }

            /* Primitive calls with #() or all-nil arrays while unset are also no-ops. */
            evaluate("Object tsSetDNUShortcuts: #(). Object tsSetDNUShortcuts: {nil. nil}");
            assertShortcutsState(false);
            assertEquals(0, sendNode.getNumOutdatedClasses());
            context.enter();
            try {
                assertSame(initialAssumption, image.getDnuShortcutsAbsent());
            } finally {
                context.leave();
            }

            /* Trailing nils normalize to the same configuration, so re-setting is a no-op. */
            evaluate("Object tsSetDNUShortcuts: {#tsDnu0:. nil}");
            assertShortcutsState(true);
            assertEvaluatesToTrue("(Object new tsSendNoOpShortcutProbe: TsNoOpShortcutClass new) = #(#tsNoOpShortcutProbe)");
            assertEquals(0, sendNode.getNumOutdatedClasses());
            evaluate("Object tsSetDNUShortcuts: #(#tsDnu0:)");
            assertShortcutsState(true);
            assertEquals(0, sendNode.getNumOutdatedClasses());

            /* An all-nil array clears active shortcuts and restores the fast-path assumption. */
            evaluate("Object tsSetDNUShortcuts: {nil. nil. nil. nil}");
            assertShortcutsState(false);
            assertEvaluatesToTrue("(Object new tsSendNoOpShortcutProbe: TsNoOpShortcutClass new) selector == #tsNoOpShortcutProbe");
        } finally {
            evaluate("Object tsSetDNUShortcuts: #(). Smalltalk globals removeKey: #TsNoOpShortcutClass ifAbsent: []");
        }
    }

    /**
     * Fallback and shortcut direct dispatch nodes whose classes move to new targets must be
     * reclaimed in place rather than accumulating orphaned target slots until the send site
     * overflows to megamorphic lookup.
     */
    @Test
    public void testFallbackTargetsReclaimedInPlace() {
        defineShortcutPrimitive();
        defineSender("tsSendReclaimProbe", "tsReclaimProbe");
        assertEvaluatesToTrue(
                        "| base a b sender |",
                        "base := Object newSubclass. base compileSilently: 'doesNotUnderstand: aMessage ^ aMessage lookupClass'.",
                        "a := base newSubclass. b := base newSubclass.",
                        "sender := Object new.",
                        "[1 to: 10 do: [:i |",
                        "    Object tsSetDNUShortcuts: #().",
                        "    ((sender tsSendReclaimProbe: a new) == a and: [(sender tsSendReclaimProbe: b new) == b]) ifFalse: [^ false].",
                        "    Object tsSetDNUShortcuts: #(#tsDnu0:).",
                        "    base compileSilently: 'tsDnu0: selector ^ ', i printString.",
                        "    ((sender tsSendReclaimProbe: a new) = i and: [(sender tsSendReclaimProbe: b new) = i]) ifFalse: [^ false].",
                        "    base compileSilently: 'tsDnu0: selector ^ ', (i + 100) printString.",
                        "    ((sender tsSendReclaimProbe: a new) = (i + 100) and: [(sender tsSendReclaimProbe: b new) = (i + 100)]) ifFalse: [^ false].",
                        "    base removeSelectorSilently: #tsDnu0:]]",
                        "    ensure: [Object tsSetDNUShortcuts: #()].",
                        "(sender tsSendReclaimProbe: a new) == a and: [(sender tsSendReclaimProbe: b new) == b]");
        final Dispatch0Node sendNode = findSend0Node("tsSendReclaimProbe", "tsReclaimProbe");
        assertFalse(sendNode.isMegamorphicLookup());
        assertFalse(sendNode.isMegamorphicCall());
        assertEquals(2, sendNode.getNumCachedClasses());
        assertEquals(2, sendNode.getNumCachedTargets());
        assertEquals(0, sendNode.getNumOutdatedClasses());
    }
}
