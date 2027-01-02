/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.oracle.truffle.api.Assumption;

import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ClassObject.DispatchFailureResult;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;

/**
 * Tests sends whose lookup fails or resolves to an object-as-method: the messages passed to
 * {@code doesNotUnderstand:} and {@code cannotInterpret:} record the class in which each lookup
 * pass started, DNU shortcuts are called without a message, objects used as methods dispatch
 * {@code run:with:in:}, and negative lookups are cached.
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

    /**
     * An object used as a method that does not understand {@code run:with:in:} receives
     * {@code doesNotUnderstand:} for {@code run:with:in:} itself rather than on the outer receiver.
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
     * {@code run:with:in:} is dispatched as a normal send to that inner object-as-method.
     */
    @Test
    public void testObjectAsMethodWithNonMethodRunWithIn() {
        defineSender("tsSendOamNonMethodProbe", "tsOamNonMethodProbe");
        final String script = String.join(" ",
                        "| oamClass nonMethodClass recvClass oam nonMethod recv dnuResults runResults |",
                        "oamClass := Object newSubclass.",
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongOuterOam'.",
                        "nonMethodClass := Object newSubclass.",
                        "nonMethodClass compileSilently: 'doesNotUnderstand: aMessage ^ {self. aMessage selector. aMessage arguments. aMessage lookupClass}'.",
                        "recvClass := Object newSubclass.",
                        "recvClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongReceiver'.",
                        "oam := oamClass new. nonMethod := nonMethodClass new. recv := recvClass new.",
                        "[oamClass methodDict at: #run:with:in: put: nonMethod.",
                        "    recvClass methodDict at: #tsOamNonMethodProbe put: oam.",
                        "    #run:with:in: flushCache. #tsOamNonMethodProbe flushCache.",
                        "    dnuResults := (1 to: 3) collect: [:i | Object new tsSendOamNonMethodProbe: recv].",
                        "    nonMethodClass compileSilently: 'run: aSelector with: arguments in: aReceiver ^ {#wrapped. self. aSelector. arguments. aReceiver}'.",
                        "    runResults := (1 to: 3) collect: [:i | Object new tsSendOamNonMethodProbe: recv]]",
                        "    ensure: [nonMethodClass removeSelectorSilently: #run:with:in:.",
                        "        oamClass methodDict removeKey: #run:with:in: ifAbsent: [].",
                        "        recvClass methodDict removeKey: #tsOamNonMethodProbe ifAbsent: [].",
                        "        #run:with:in: flushCache. #tsOamNonMethodProbe flushCache].",
                        "(dnuResults allSatisfy: [:r | r first == nonMethod and: [r second == #run:with:in:",
                        "        and: [r third = {#run:with:in:. {#tsOamNonMethodProbe. #(). recv}. oam} and: [r fourth == nonMethodClass]]]])",
                        "    and: [runResults allSatisfy: [:r | r = {#wrapped. nonMethod. #run:with:in:. {#tsOamNonMethodProbe. #(). recv}. oam}]]");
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
     * Negative lookups return their {@link MethodCacheEntry} without being treated as empty slots,
     * so repeated lookups keep {@code dispatchFailure} intact instead of recomputing it.
     */
    @Test
    public void testNegativeLookupCachesResultAndPreservesDispatchFailure() {
        final ClassObject recvClass = (ClassObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'doesNotUnderstand: aMessage ^ #dnu'. c");
        context.enter();
        try {
            final NativeObject selector = image.asByteSymbol("tsNegCacheProbe");
            final Object rawResult = image.lookup(recvClass, selector);
            final MethodCacheEntry entry = image.findMethodCacheEntry(recvClass, selector);
            assertSame(entry, rawResult);
            assertTrue(entry.hasResult());
            assertSame(entry, entry.getRawResult());
            assertNull(entry.getResult());

            final DispatchFailureResult first = entry.getOrCreateDispatchFailure(recvClass, selector);
            assertSame(entry, image.lookup(recvClass, selector));
            assertTrue(entry.hasResult());
            assertNull(entry.getResult());
            assertSame(first, entry.getOrCreateDispatchFailure(recvClass, selector));

            entry.setResult(null);
            assertSame(first, entry.getOrCreateDispatchFailure(recvClass, selector));
        } finally {
            context.leave();
        }
    }

    /**
     * A negative lookup assumption created by a pure lookup is shared with the send sites that
     * later record the fallback method of the same failed lookup. Another fallback method for
     * that lookup means that the recorded one is outdated, which invalidates the assumption.
     */
    @Test
    public void testSharedNegativeLookupAssumption() {
        final ClassObject recvClass = (ClassObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'doesNotUnderstand: aMessage ^ #dnu'. c");
        final CompiledCodeObject altMethod = (CompiledCodeObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'tsAltFallback: aMessage ^ aMessage'. c >> #tsAltFallback:");
        context.enter();
        try {
            final NativeObject selector = image.asByteSymbol("tsSharedNegAssumptionProbe");
            final Assumption lookupOnly = image.getLookupAssumption(recvClass, selector, null);
            assertTrue(lookupOnly.isValid());
            final DispatchFailureResult failure = recvClass.resolveDispatchFailure(selector);
            assertSame(lookupOnly, image.getLookupAssumption(recvClass, selector, null, failure.fallbackMethod()));
            assertSame(lookupOnly, image.getLookupAssumption(recvClass, selector, null, failure.fallbackMethod()));
            assertSame(lookupOnly, image.getLookupAssumption(recvClass, selector, null));
            assertTrue(lookupOnly.isValid());
            final Assumption alternative = image.getLookupAssumption(recvClass, selector, null, altMethod);
            assertNotSame(lookupOnly, alternative);
            assertFalse(lookupOnly.isValid());
            assertTrue(alternative.isValid());
            assertSame(alternative, image.getLookupAssumption(recvClass, selector, null, altMethod));
            assertSame(alternative, image.getLookupAssumption(recvClass, selector, null));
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
                        "oamClass compileSilently: 'doesNotUnderstand: aMessage ^ #wrongOuterOam'.",
                        "nonMethodClass := Object newSubclass.",
                        "nonMethodClass compileSilently: 'doesNotUnderstand: aMessage ^ #nonMethodDnu'.",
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
            assertEvaluatesToTrue("(Object new tsSendOamNonMethodCacheProbe: (Smalltalk at: #TsOamNonMethodSetup) third new) == #nonMethodDnu");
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
     * Fallback direct dispatch nodes whose classes move to new targets must be reclaimed in place
     * rather than accumulating orphaned target slots until the send site overflows to megamorphic
     * lookup.
     */
    @Test
    public void testFallbackTargetsReclaimedInPlace() {
        defineSender("tsSendReclaimProbe", "tsReclaimProbe");
        assertEvaluatesToTrue(
                        "| base a b sender |",
                        "base := Object newSubclass. base compileSilently: 'doesNotUnderstand: aMessage ^ aMessage lookupClass'.",
                        "a := base newSubclass. b := base newSubclass.",
                        "sender := Object new.",
                        "[1 to: 10 do: [:i |",
                        "    ((sender tsSendReclaimProbe: a new) == a and: [(sender tsSendReclaimProbe: b new) == b]) ifFalse: [^ false].",
                        "    base compileSilently: 'tsReclaimProbe ^ ', i printString.",
                        "    ((sender tsSendReclaimProbe: a new) = i and: [(sender tsSendReclaimProbe: b new) = i]) ifFalse: [^ false].",
                        "    base compileSilently: 'tsReclaimProbe ^ ', (i + 100) printString.",
                        "    ((sender tsSendReclaimProbe: a new) = (i + 100) and: [(sender tsSendReclaimProbe: b new) = (i + 100)]) ifFalse: [^ false].",
                        "    base removeSelectorSilently: #tsReclaimProbe]]",
                        "    ensure: [base removeSelectorSilently: #tsReclaimProbe].",
                        "(sender tsSendReclaimProbe: a new) == a and: [(sender tsSendReclaimProbe: b new) == b]");
        final Dispatch0Node sendNode = findSend0Node("tsSendReclaimProbe", "tsReclaimProbe");
        assertFalse(sendNode.isMegamorphicLookup());
        assertFalse(sendNode.isMegamorphicCall());
        assertEquals(2, sendNode.getNumCachedClasses());
        assertEquals(2, sendNode.getNumCachedTargets());
        assertEquals(0, sendNode.getNumOutdatedClasses());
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

    private static void assertShortcutsState(final boolean expectedPresent) {
        context.enter();
        try {
            assertEquals(expectedPresent, image.hasDNUShortcuts());
            assertEquals(!expectedPresent, image.getDNUShortcutsAbsent().isValid());
        } finally {
            context.leave();
        }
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
        patchMethod("Object", "tsSendShortcut5:", "tsSendShortcut5: x ^ x tsShortcut5: 1 with: 2 with: 3 with: 4 with: 5");
        patchMethod("Object", "tsSendShortcut6:", "tsSendShortcut6: x ^ x tsShortcut6: 1 with: 2 with: 3 with: 4 with: 5 with: 6");
        final String script = String.join(" ",
                        "| a sender results |",
                        SHORTCUT_CLASS,
                        "sender := Object new.",
                        withShortcuts(SHORTCUTS, String.join(" ",
                                        "results := (1 to: 3) collect: [:i | {sender tsSendShortcut0: a new. sender tsSendShortcut1: a new.",
                                        "    sender tsSendShortcut2: a new. sender tsSendShortcut3: a new. sender tsSendShortcut4: a new.",
                                        "    sender tsSendShortcut5: a new. sender tsSendShortcut6: a new}]")),
                        "results allSatisfy: [:r | (r first: 4) = #(#(#tsShortcut0) #(1 #tsShortcut1:) #(1 2 #tsShortcut2:with:) #(1 2 3 #tsShortcut3:with:with:))",
                        "    and: [(r at: 5) selector == #tsShortcut4:with:with:with: and: [(r at: 5) arguments = #(1 2 3 4) and: [(r at: 5) lookupClass == a",
                        "    and: [(r at: 6) selector == #tsShortcut5:with:with:with:with: and: [(r at: 6) arguments = #(1 2 3 4 5) and: [(r at: 6) lookupClass == a",
                        "    and: [(r at: 7) selector == #tsShortcut6:with:with:with:with:with: and: [(r at: 7) arguments = #(1 2 3 4 5 6) and: [(r at: 7) lookupClass == a]]]]]]]]]]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendShortcut0", "tsShortcut0");
        makeMegamorphic1("tsSendShortcut1", "tsShortcut1:");
        evaluate(RECEIVERS + " do: [:x | [Object new tsSendShortcut2: x] on: MessageNotUnderstood do: [:e | e return: nil]]");
        evaluate(RECEIVERS + " do: [:x | [Object new tsSendShortcut3: x] on: MessageNotUnderstood do: [:e | e return: nil]]");
        assertEvaluatesToTrue(script);
    }

    /**
     * A perform with an arguments array does not know the number of arguments in advance, so the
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
                        withShortcuts(SHORTCUTS,
                                        "results := (1 to: 3) collect: [:i | #(#() #(1) #(1 2) #(1 2 3) #(1 2 3 4)) collect: [:arguments | sender tsPerformShortcut: a new with: arguments]]"),
                        "last := sender tsPerformShortcut: a new with: #(1).",
                        "(results allSatisfy: [:r |",
                        "    (r first: 4) = #(#(#tsPerformShortcutProbe) #(1 #tsPerformShortcutProbe) #(1 2 #tsPerformShortcutProbe) #(1 2 3 #tsPerformShortcutProbe))",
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
     * Cached, indirect, and generic {@code perform:withArguments:inSuperclass:} and
     * {@code Context>>#object:perform:withArguments:inClass:} calls use DNU shortcuts when
     * {@code lookupClass == receiver class} (mirror sends) and bypass shortcuts when
     * {@code lookupClass ~= receiver class} so {@code Message>>#lookupClass} is preserved.
     */
    @Test
    public void testShortcutsAreNotUsedForMegamorphicPerformInSuperclass() {
        defineShortcutPrimitive();
        patchMethod("Object", "tsPerformSuperShortcut:selector:in:",
                        "tsPerformSuperShortcut: x selector: s in: cls ^ x perform: s withArguments: #(42) inSuperclass: cls");
        patchMethod("Object", "tsPerformContextShortcut:selector:in:",
                        "tsPerformContextShortcut: x selector: s in: cls ^ thisContext object: x perform: s withArguments: #(42) inClass: cls");
        assertEvaluatesToTrue(
                        "| a classes leafClasses selectors sender superResults mirrorResults |",
                        SHORTCUT_CLASS,
                        "classes := (1 to: 4) collect: [:i | a newSubclass].",
                        "leafClasses := classes collect: [:c | c newSubclass].",
                        "selectors := #(#tsSuperShort1: #tsSuperShort2: #tsSuperShort3: #tsSuperShort4: #tsSuperShort5:).",
                        "sender := Object new.",
                        "superResults := OrderedCollection new.",
                        "mirrorResults := OrderedCollection new.",
                        withShortcuts(SHORTCUTS, String.join(" ",
                                        "2 timesRepeat: [selectors do: [:s | 1 to: 4 do: [:idx | | cls inst leaf |",
                                        "    cls := classes at: idx. inst := cls new. leaf := (leafClasses at: idx) new.",
                                        "    mirrorResults add: {sender tsPerformSuperShortcut: inst selector: s in: cls. s}.",
                                        "    mirrorResults add: {sender tsPerformContextShortcut: inst selector: s in: cls. s}.",
                                        "    superResults add: {sender tsPerformSuperShortcut: leaf selector: s in: cls. s. cls}.",
                                        "    superResults add: {sender tsPerformContextShortcut: leaf selector: s in: cls. s. cls}]]]")),
                        "(mirrorResults allSatisfy: [:entry | entry first = {42. entry second}]) and: [",
                        "superResults allSatisfy: [:entry | | msg s cls |",
                        "    msg := entry first. s := entry second. cls := entry third.",
                        "    (msg isKindOf: Message) and: [msg selector == s and: [msg arguments = #(42) and: [msg lookupClass == cls]]]]]");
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
            final String script = String.join(" ",
                            "(Object new tsSendSharedLookupProbe: TsSharedLookupBase new) = #(#tsSharedLookupProbe)",
                            "and: [TsSharedLookupLeaf new tsSuperSend lookupClass == TsSharedLookupBase]");
            for (int i = 0; i < 3; i++) {
                assertEvaluatesToTrue(script);
                assertEquals(0, findSend0Node("tsSendSharedLookupProbe", "tsSharedLookupProbe").getNumOutdatedClasses());
            }
        } finally {
            evaluate("Object tsSetDNUShortcuts: #(). Smalltalk globals removeKey: #TsSharedLookupBase; removeKey: #TsSharedLookupLeaf");
        }
    }

    /**
     * A negative lookup assumption can simultaneously record one Message fallback method and one
     * DNU shortcut method, while a second distinct shortcut method invalidates the assumption.
     */
    @Test
    public void testSharedNegativeLookupAssumptionWithShortcut() {
        final ClassObject recvClass = (ClassObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'doesNotUnderstand: aMessage ^ #dnu'. c compileSilently: 'tsDnu0: s ^ s'. c");
        final CompiledCodeObject shortcut0 = (CompiledCodeObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'tsShortA: s ^ s'. c >> #tsShortA:");
        final CompiledCodeObject altShortcut = (CompiledCodeObject) evaluate(
                        "| c | c := Object newSubclass. c compileSilently: 'tsShortB: s ^ s'. c >> #tsShortB:");
        context.enter();
        try {
            final NativeObject selector = image.asByteSymbol("tsSharedNegShortcutProbe");
            final Assumption shared = image.getLookupAssumption(recvClass, selector, null);
            final DispatchFailureResult failure = recvClass.resolveDispatchFailure(selector);
            assertSame(shared, image.getLookupAssumption(recvClass, selector, null, failure.fallbackMethod(), false));
            assertSame(shared, image.getLookupAssumption(recvClass, selector, null, shortcut0, true));
            assertSame(shared, image.getLookupAssumption(recvClass, selector, null, shortcut0, true));
            assertSame(shared, image.getLookupAssumption(recvClass, selector, null, failure.fallbackMethod(), false));
            assertTrue(shared.isValid());
            final Assumption replaced = image.getLookupAssumption(recvClass, selector, null, altShortcut, true);
            assertNotSame(shared, replaced);
            assertFalse(shared.isValid());
            assertTrue(replaced.isValid());
        } finally {
            context.leave();
        }
    }

    /** A shortcut method with an unexpected number of arguments or non-method entry is ignored. */
    @Test
    public void testMisconfiguredShortcut() {
        defineShortcutPrimitive();
        defineSender("tsSendMisconfiguredProbe", "tsMisconfiguredProbe");
        final String script = String.join(" ",
                        "| a nonMethodClass wrongArity nonMethod |",
                        SHORTCUT_CLASS,
                        withShortcuts("#(#tsDnu1:selector:)", "wrongArity := Object new tsSendMisconfiguredProbe: a new"),
                        "nonMethodClass := Object newSubclass. nonMethodClass compileSilently: 'doesNotUnderstand: aMessage ^ aMessage'.",
                        "nonMethodClass methodDict at: #tsDnu0: put: Object new. #tsDnu0: flushCache.",
                        withShortcuts("#(#tsDnu0:)", "nonMethod := Object new tsSendMisconfiguredProbe: nonMethodClass new"),
                        "wrongArity selector == #tsMisconfiguredProbe and: [nonMethod selector == #tsMisconfiguredProbe]");
        assertEvaluatesToTrue(script);
        makeMegamorphic("tsSendMisconfiguredProbe", "tsMisconfiguredProbe");
        assertEvaluatesToTrue(script);
    }

    /** The primitive only accepts up to four symbols or nils. */
    @Test
    public void testShortcutPrimitiveArguments() {
        defineShortcutPrimitive();
        defineSender("tsSendPartialProbe", "tsPartialProbe");
        assertEvaluatesToTrue(
                        "| failed |",
                        "failed := [:shortcuts | [Object tsSetDNUShortcuts: shortcuts. false] on: Error do: [:e | e return: true]].",
                        "[(failed value: #(1)) and: [(failed value: #(#a #b #c #d #e)) and: [(failed value: 3) and: [(failed value: {Object new})]]]]",
                        "    ensure: [Object tsSetDNUShortcuts: #()]");
        /* A nil entry means that there is no shortcut for that number of arguments. */
        assertEvaluatesToTrue(
                        "| a result |",
                        SHORTCUT_CLASS,
                        withShortcuts("{nil. #tsDnu1:selector:}", "result := Object new tsSendPartialProbe: a new"),
                        "result selector == #tsPartialProbe");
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
            assertNull(image.getDNUShortcutSelector(4));
        } finally {
            context.leave();
        }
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
                initialAssumption = image.getDNUShortcutsAbsent();
                final NativeObject selector = image.asByteSymbol("tsNoOpCacheProbe");
                final Object rawResult = image.lookup(recvClass, selector);
                final MethodCacheEntry entry = image.findMethodCacheEntry(recvClass, selector);
                assertSame(entry, rawResult);
                final DispatchFailureResult cachedFailure = entry.getOrCreateDispatchFailure(recvClass, selector, 0);
                image.setDNUShortcutSelectors(new NativeObject[]{null, null});
                assertFalse(image.hasDNUShortcuts());
                assertSame(initialAssumption, image.getDNUShortcutsAbsent());
                assertTrue(entry.hasResult());
                assertSame(cachedFailure, entry.getOrCreateDispatchFailure(recvClass, selector, 0));
            } finally {
                context.leave();
            }

            /* Primitive calls with #() or all-nil arrays while unset are also no-ops. */
            evaluate("Object tsSetDNUShortcuts: #(). Object tsSetDNUShortcuts: {nil. nil}");
            assertShortcutsState(false);
            assertEquals(0, sendNode.getNumOutdatedClasses());
            context.enter();
            try {
                assertSame(initialAssumption, image.getDNUShortcutsAbsent());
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
     * A {@link MethodCacheEntry} caches {@code NO_SHORTCUTS} and per-arity shortcut resolutions
     * simultaneously without eviction, and primitive 116 flushes cached shortcut methods.
     */
    @Test
    public void testMethodCacheEntryCoexistingShortcutAndMessageFallbacks() {
        defineShortcutPrimitive();
        defineSender("tsSendPrim116ShortcutProbe", "tsPrim116ShortcutProbe");
        patchMethod("Object", "tsPerformPrim116ShortcutProbe:arguments:",
                        "tsPerformPrim116ShortcutProbe: x arguments: args ^ x perform: #tsPrim116PerformProbe withArguments: args");
        final ClassObject recvClass = (ClassObject) evaluate(String.join(" ",
                        "| a b |",
                        SHORTCUT_CLASS,
                        "b := Object newSubclass. b compileSilently: 'tsDnu0: selector ^ #replacedShortcut'.",
                        "Smalltalk at: #TsCacheShortcutClass put: a.",
                        "Smalltalk at: #TsPrim116OldShortcut put: (a >> #tsDnu0:).",
                        "Smalltalk at: #TsPrim116NewShortcut put: (b >> #tsDnu0:). a"));
        try {
            evaluate("Object tsSetDNUShortcuts: " + SHORTCUTS);
            context.enter();
            try {
                final NativeObject selector = image.asByteSymbol("tsCoexistingCacheProbe");
                final MethodCacheEntry entry = (MethodCacheEntry) image.lookup(recvClass, selector);
                final DispatchFailureResult messageFallback = entry.getOrCreateDispatchFailure(recvClass, selector);
                assertFalse(messageFallback.isShortcut());
                final DispatchFailureResult shortcut0 = entry.getOrCreateDispatchFailure(recvClass, selector, 0);
                final DispatchFailureResult shortcut2 = entry.getOrCreateDispatchFailure(recvClass, selector, 2);
                assertTrue(shortcut0.isShortcut());
                assertTrue(shortcut2.isShortcut());
                assertNotSame(shortcut0.fallbackMethod(), shortcut2.fallbackMethod());
                assertSame(messageFallback, entry.getOrCreateDispatchFailure(recvClass, selector));
                assertSame(messageFallback, entry.getOrCreateDispatchFailure(recvClass, selector, 4));
                assertSame(shortcut0, entry.getOrCreateDispatchFailure(recvClass, selector, 0));
                assertSame(shortcut2, entry.getOrCreateDispatchFailure(recvClass, selector, 2));
                assertTrue(entry.usesMethod(messageFallback.fallbackMethod()));
                assertTrue(entry.usesMethod(shortcut0.fallbackMethod()));
                assertTrue(entry.usesMethod(shortcut2.fallbackMethod()));

                assertTrue(image.getLookupAssumption(recvClass, selector, null, shortcut0.fallbackMethod(), true).isValid());
                assertSame(image.getLookupAssumption(recvClass, selector, null, shortcut0.fallbackMethod(), true),
                                image.getLookupAssumption(recvClass, selector, null, shortcut2.fallbackMethod(), true));
                assertSame(image.getLookupAssumption(recvClass, selector, null, shortcut0.fallbackMethod(), true),
                                image.getLookupAssumption(recvClass, selector, null, messageFallback.fallbackMethod(), false));
                assertTrue(image.getLookupAssumption(recvClass, selector, null, shortcut0.fallbackMethod(), true).isValid());
            } finally {
                context.leave();
            }

            evaluate("Object tsSetDNUShortcuts: #()");
            context.enter();
            try {
                final NativeObject disabledSelector = image.asByteSymbol("tsCoexistingCacheProbeDisabled");
                final MethodCacheEntry disabledEntry = (MethodCacheEntry) image.lookup(recvClass, disabledSelector);
                final DispatchFailureResult disabled0 = disabledEntry.getOrCreateDispatchFailure(recvClass, disabledSelector, 0);
                assertFalse(disabled0.isShortcut());
                assertSame(disabled0, disabledEntry.getOrCreateDispatchFailure(recvClass, disabledSelector));
            } finally {
                context.leave();
            }
            evaluate("Object tsSetDNUShortcuts: " + SHORTCUTS);

            makeMegamorphic("tsSendPrim116ShortcutProbe", "tsPrim116ShortcutProbe");
            assertEvaluatesToTrue("(Object new tsSendPrim116ShortcutProbe: TsCacheShortcutClass new) = #(#tsPrim116ShortcutProbe)");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #()) = #(#tsPrim116PerformProbe)");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1)) = #(1 #tsPrim116PerformProbe)");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1 2)) = #(1 2 #tsPrim116PerformProbe)");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1 2 3)) = #(1 2 3 #tsPrim116PerformProbe)");
            assertEvaluatesToTrue("((Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1 2 3 4)) isKindOf: Message)");
            evaluate("| values | values := TsCacheShortcutClass methodDict instVarNamed: #array. values at: (values indexOf: TsPrim116OldShortcut) put: TsPrim116NewShortcut");
            assertEvaluatesToTrue("(Object new tsSendPrim116ShortcutProbe: TsCacheShortcutClass new) = #(#tsPrim116ShortcutProbe)");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #()) = #(#tsPrim116PerformProbe)");
            evaluate("TsPrim116OldShortcut flushCache");
            assertEvaluatesToTrue("(Object new tsSendPrim116ShortcutProbe: TsCacheShortcutClass new) == #replacedShortcut");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #()) == #replacedShortcut");
            assertEvaluatesToTrue("(Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1)) = #(1 #tsPrim116PerformProbe)");
            assertEvaluatesToTrue("((Object new tsPerformPrim116ShortcutProbe: TsCacheShortcutClass new arguments: #(1 2 3 4)) isKindOf: Message)");
        } finally {
            evaluate(String.join(" ",
                            "TsCacheShortcutClass methodDict at: #tsDnu0: put: TsPrim116OldShortcut.",
                            "Object tsSetDNUShortcuts: #(). #tsDnu0: flushCache.",
                            "Smalltalk globals removeKey: #TsCacheShortcutClass; removeKey: #TsPrim116OldShortcut; removeKey: #TsPrim116NewShortcut"));
        }
    }

    @Test
    public void testFixingWrongArityShortcutInPlaceAndWideSymbolSelector() {
        defineShortcutPrimitive();
        defineSender("tsSendWrongArityFixProbe", "tsWrongArityFixProbe");
        patchMethod("Object", "tsDirectWrongArityFixProbe:",
                        "tsDirectWrongArityFixProbe: x ^ x tsDirectWrongArityProbe");
        patchMethod("Object", "tsPerformWrongArityFixProbe:",
                        "tsPerformWrongArityFixProbe: x ^ x perform: #tsWrongArityPerformProbe withArguments: #()");
        patchMethod("Object", "tsSend6ArgOnShortcutClass:",
                        "tsSend6ArgOnShortcutClass: x ^ x tsSix1: 1 a2: 2 a3: 3 a4: 4 a5: 5 a6: 6");
        evaluate(String.join(" ",
                        "| a donor |",
                        "a := Object newSubclass.",
                        "a compileSilently: 'doesNotUnderstand: m ^ #dnuFallback'.",
                        "donor := Object newSubclass.",
                        "donor compileSilently: 'tsWrong0: x extra: y ^ #wrongArity'.",
                        "donor compileSilently: 'tsRight0: s ^ {#fixedShortcut. s}'.",
                        "a methodDict at: #tsDnu0: put: (donor >> #tsWrong0:extra:).",
                        "Smalltalk at: #TsWrongArityClass put: a.",
                        "Smalltalk at: #TsRightArityMethod put: (donor >> #tsRight0:)"));
        try {
            evaluate("Object tsSetDNUShortcuts: #(#tsDnu0:)");
            makeMegamorphic("tsSendWrongArityFixProbe", "tsWrongArityFixProbe");
            assertEvaluatesToTrue("(Object new tsDirectWrongArityFixProbe: TsWrongArityClass new) == #dnuFallback");
            assertEvaluatesToTrue("(Object new tsPerformWrongArityFixProbe: TsWrongArityClass new) == #dnuFallback");
            assertEvaluatesToTrue("(Object new tsSendWrongArityFixProbe: TsWrongArityClass new) == #dnuFallback");

            evaluate("TsWrongArityClass methodDict at: #tsDnu0: put: TsRightArityMethod");
            assertEvaluatesToTrue("(Object new tsDirectWrongArityFixProbe: TsWrongArityClass new) = #(#fixedShortcut #tsDirectWrongArityProbe)");
            assertEvaluatesToTrue("(Object new tsPerformWrongArityFixProbe: TsWrongArityClass new) = #(#fixedShortcut #tsWrongArityPerformProbe)");
            assertEvaluatesToTrue("(Object new tsSendWrongArityFixProbe: TsWrongArityClass new) = #(#fixedShortcut #tsWrongArityFixProbe)");
            assertEvaluatesToTrue("(Object new tsSend6ArgOnShortcutClass: TsWrongArityClass new) == #dnuFallback");

            assertEvaluatesToTrue(
                            "| wideSel |",
                            "wideSel := ('tsWideDnu0', (String with: (Character value: 16r03B1)), ':') asSymbol.",
                            "TsWrongArityClass methodDict at: wideSel put: TsRightArityMethod.",
                            "Object tsSetDNUShortcuts: {wideSel}.",
                            "wideSel class name = 'WideSymbol' and: [(Object new tsDirectWrongArityFixProbe: TsWrongArityClass new) = #(#fixedShortcut #tsDirectWrongArityProbe)]");
        } finally {
            evaluate(String.join(" ",
                            "Object tsSetDNUShortcuts: #(). #tsDnu0: flushCache.",
                            "Smalltalk globals removeKey: #TsWrongArityClass; removeKey: #TsRightArityMethod"));
        }
    }

    /**
     * Direct message-fallback and shortcut-fallback targets whose classes move to new targets must
     * be reclaimed in place without overflowing the send site to megamorphic lookup.
     */
    @Test
    public void testShortcutTargetsReclaimedInPlace() {
        defineShortcutPrimitive();
        defineSender("tsSendShortcutReclaimProbe", "tsShortcutReclaimProbe");
        assertEvaluatesToTrue(
                        "| base a b sender |",
                        "base := Object newSubclass. base compileSilently: 'doesNotUnderstand: aMessage ^ aMessage lookupClass'.",
                        "a := base newSubclass. b := base newSubclass.",
                        "sender := Object new.",
                        "[1 to: 10 do: [:i |",
                        "    Object tsSetDNUShortcuts: #().",
                        "    ((sender tsSendShortcutReclaimProbe: a new) == a and: [(sender tsSendShortcutReclaimProbe: b new) == b]) ifFalse: [^ false].",
                        "    Object tsSetDNUShortcuts: #(#tsDnu0:).",
                        "    base compileSilently: 'tsDnu0: selector ^ ', i printString.",
                        "    ((sender tsSendShortcutReclaimProbe: a new) = i and: [(sender tsSendShortcutReclaimProbe: b new) = i]) ifFalse: [^ false].",
                        "    base compileSilently: 'tsDnu0: selector ^ ', (i + 100) printString.",
                        "    ((sender tsSendShortcutReclaimProbe: a new) = (i + 100) and: [(sender tsSendShortcutReclaimProbe: b new) = (i + 100)]) ifFalse: [^ false].",
                        "    base removeSelectorSilently: #tsDnu0:]]",
                        "    ensure: [Object tsSetDNUShortcuts: #()].",
                        "(sender tsSendShortcutReclaimProbe: a new) == a and: [(sender tsSendShortcutReclaimProbe: b new) == b]");
        final Dispatch0Node sendNode = findSend0Node("tsSendShortcutReclaimProbe", "tsShortcutReclaimProbe");
        assertFalse(sendNode.isMegamorphicLookup());
        assertFalse(sendNode.isMegamorphicCall());
        assertEquals(2, sendNode.getNumCachedClasses());
        assertEquals(2, sendNode.getNumCachedTargets());
        assertEquals(0, sendNode.getNumOutdatedClasses());
    }
}
