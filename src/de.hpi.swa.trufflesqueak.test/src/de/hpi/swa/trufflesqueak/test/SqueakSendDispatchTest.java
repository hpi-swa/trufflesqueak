/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.oracle.truffle.api.nodes.NodeUtil;
import com.oracle.truffle.api.nodes.RootNode;

import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.nodes.dispatch.DispatchSelector0Node.Dispatch0Node;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterNode;

/**
 * Tests the inline caches of send sites: receiver classes that resolve to the same method share
 * one cache target, and caches follow changes to the class hierarchy.
 */
@SuppressWarnings("static-method")
public final class SqueakSendDispatchTest extends AbstractSqueakTestCaseWithImage {
    /** Twelve receivers of twelve different classes. */
    private static final String RECEIVERS = "{3. 'a'. #a. nil. true. false. $a. 1.5. Object new. Array new. OrderedCollection new. 1 -> 2}";

    /** Defines {@code Object>>sender} with a single send of {@code probe} to its argument. */
    private static void defineSender(final String sender, final String probe) {
        patchMethod("Object", sender + ":", sender + ": x ^ x " + probe);
    }

    private static boolean sendToAll(final String sender, final String expectedResults) {
        return (boolean) evaluate("(" + RECEIVERS + " collect: [:x | Object new " + sender + ": x]) = " + expectedResults);
    }

    private static Dispatch0Node findSendNode(final String sender, final String probe) {
        final CompiledCodeObject method = (CompiledCodeObject) evaluate("Object >> #" + sender + ":");
        context.enter();
        try {
            final RootNode rootNode = method.getCallTarget().getRootNode();
            final List<Dispatch0Node> nodes = new ArrayList<>();
            /* Send nodes are not regular children of the interpreter node. */
            NodeUtil.findAllNodeInstances(rootNode, AbstractInterpreterNode.class).getFirst().visitDataNodes(n -> {
                if (n instanceof final Dispatch0Node sendNode) {
                    nodes.add(sendNode);
                }
                return true;
            });
            return nodes.stream().filter(n -> n.getSelector().asStringUnsafe().equals(probe)).findFirst().orElseThrow();
        } finally {
            context.leave();
        }
    }

    @Test
    public void testManyClassesOneTarget() {
        patchMethod("Object", "tsOneTarget", "tsOneTarget ^ 42");
        defineSender("tsSendOneTarget", "tsOneTarget");
        assertTrue((boolean) evaluate("({3. 'a'. #a. nil. Object new} collect: [:x | Object new tsSendOneTarget: x]) = #(42 42 42 42 42)"));
        final Dispatch0Node node = findSendNode("tsSendOneTarget", "tsOneTarget");
        assertEquals(5, node.getNumCachedClasses());
        assertEquals(1, node.getNumCachedTargets());
        assertFalse(node.isMegamorphicLookup());
        assertFalse(node.isMegamorphicCall());
    }

    @Test
    public void testClassOverflowKeepsDirectCalls() {
        patchMethod("Object", "tsOverflow", "tsOverflow ^ 1");
        patchMethod("String", "tsOverflow", "tsOverflow ^ 2");
        defineSender("tsSendOverflow", "tsOverflow");
        for (int i = 0; i < 3; i++) {
            assertTrue(sendToAll("tsSendOverflow", "#(1 2 2 1 1 1 1 1 1 1 1 1)"));
        }
        final Dispatch0Node node = findSendNode("tsSendOverflow", "tsOverflow");
        /* With too many classes, none is cached: all of them are looked up and cost the same. */
        assertEquals(0, node.getNumCachedClasses());
        assertEquals(2, node.getNumCachedTargets());
        assertTrue(node.isMegamorphicLookup());
        assertFalse(node.isMegamorphicCall());
    }

    @Test
    public void testTargetOverflow() {
        final String[] classes = {"Object", "SmallInteger", "String", "Symbol", "UndefinedObject", "True", "False", "Character", "Float", "Array", "OrderedCollection"};
        for (int i = 0; i < classes.length; i++) {
            patchMethod(classes[i], "tsManyTargets", "tsManyTargets ^ " + i);
        }
        defineSender("tsSendManyTargets", "tsManyTargets");
        for (int i = 0; i < 3; i++) {
            assertTrue(sendToAll("tsSendManyTargets", "#(1 2 3 4 5 6 7 8 0 9 10 0)"));
        }
        final Dispatch0Node node = findSendNode("tsSendManyTargets", "tsManyTargets");
        /* With too many targets, none is cached: all sends use the megamorphic call. */
        assertEquals(0, node.getNumCachedTargets());
        assertTrue(node.isMegamorphicLookup());
        assertTrue(node.isMegamorphicCall());
    }

    /**
     * At a send site with megamorphic calls, neither classes nor targets are cached, and sends
     * follow changed lookups.
     */
    @Test
    public void testMegamorphicCallsFollowLookups() {
        /* Symbol inherits the method of String. */
        final String[] classes = {"Object", "SmallInteger", "String", "UndefinedObject", "True", "False", "Character", "Float", "Array", "OrderedCollection"};
        for (int i = 0; i < classes.length; i++) {
            patchMethod(classes[i], "tsMegaCalls", "tsMegaCalls ^ " + i);
        }
        defineSender("tsSendMegaCalls", "tsMegaCalls");
        assertTrue(sendToAll("tsSendMegaCalls", "#(1 2 2 3 4 5 6 7 0 8 9 0)"));
        final Dispatch0Node node = findSendNode("tsSendMegaCalls", "tsMegaCalls");
        assertTrue(node.isMegamorphicCall());
        assertEquals(0, node.getNumCachedClasses());
        assertEquals(0, node.getNumCachedTargets());
        patchMethod("Symbol", "tsMegaCalls", "tsMegaCalls ^ 99");
        assertTrue(sendToAll("tsSendMegaCalls", "#(1 2 99 3 4 5 6 7 0 8 9 0)"));
        evaluate("Float removeSelectorSilently: #tsMegaCalls");
        assertTrue(sendToAll("tsSendMegaCalls", "#(1 2 99 3 4 5 6 0 0 8 9 0)"));
        assertEquals(0, node.getNumCachedTargets());
    }

    /**
     * At a send site with megamorphic lookup, the target of a removed method is replaced, and
     * receivers that do not understand the message do not affect the cached targets.
     */
    @Test
    public void testMegamorphicLookupTargets() {
        final String[] classes = {"SmallInteger", "String", "Float"};
        for (int i = 0; i < classes.length; i++) {
            patchMethod(classes[i], "tsMegaLookup", "tsMegaLookup ^ " + (i + 1));
        }
        defineSender("tsSendMegaLookup", "tsMegaLookup");
        final String sendToAllOrZero = "(" + RECEIVERS + " collect: [:x | [Object new tsSendMegaLookup: x] on: MessageNotUnderstood do: [:e | e return: 0]]) = ";
        for (int i = 0; i < 2; i++) {
            assertTrue((boolean) evaluate(sendToAllOrZero + "#(1 2 2 0 0 0 0 3 0 0 0 0)"));
        }
        final Dispatch0Node node = findSendNode("tsSendMegaLookup", "tsMegaLookup");
        assertTrue(node.isMegamorphicLookup());
        assertFalse(node.isMegamorphicCall());
        assertEquals(0, node.getNumCachedClasses());
        assertEquals(3, node.getNumCachedTargets());
        evaluate("Float removeSelectorSilently: #tsMegaLookup");
        assertEquals(1, node.getNumOutdatedTargets());
        patchMethod("Symbol", "tsMegaLookup", "tsMegaLookup ^ 4");
        for (int i = 0; i < 2; i++) {
            assertTrue((boolean) evaluate(sendToAllOrZero + "#(1 2 4 0 0 0 0 0 0 0 0 0)"));
        }
        assertEquals(0, node.getNumOutdatedTargets());
        assertEquals(3, node.getNumCachedTargets());
        assertFalse(node.isMegamorphicCall());
    }

    /**
     * A method whose call target is invalidated in place (primitive 116) is still the same lookup
     * result. Compiled code must not add a second target for it: lookups would stop at the
     * outdated one and deoptimize again and again.
     */
    @Test
    public void testInPlaceInvalidationWithMegamorphicLookup() {
        final String[] classes = {"SmallInteger", "String", "Float"};
        for (int i = 0; i < classes.length; i++) {
            patchMethod(classes[i], "tsMegaInPlace", "tsMegaInPlace ^ " + (i + 1));
        }
        patchMethod("Object", "tsMegaInPlace", "tsMegaInPlace ^ 0");
        defineSender("tsSendMegaInPlace", "tsMegaInPlace");
        final String expected = "#(1 2 2 0 0 0 0 3 0 0 0 0)";
        assertTrue(sendToAll("tsSendMegaInPlace", expected));
        final Dispatch0Node node = findSendNode("tsSendMegaInPlace", "tsMegaInPlace");
        assertTrue(node.isMegamorphicLookup());
        assertEquals(4, node.getNumCachedTargets());

        /* From the interpreter, the outdated target is replaced. */
        evaluate("(SmallInteger >> #tsMegaInPlace) flushCache");
        assertEquals(1, node.getNumOutdatedTargets());
        assertTrue(sendToAll("tsSendMegaInPlace", expected));
        assertEquals(0, node.getNumOutdatedTargets());
        assertEquals(4, node.getNumCachedTargets());
        assertFalse(node.isMegamorphicCall());

        /* Compiled code must change the form of the cache, and cannot add the method again. */
        evaluate("(SmallInteger >> #tsMegaInPlace) flushCache");
        assertEquals(1, node.getNumOutdatedTargets());
        context.enter();
        try {
            node.specializeLikeCompiledCode(3L);
        } finally {
            context.leave();
        }
        assertTrue(node.isMegamorphicCall());
        assertEquals(0, node.getNumCachedTargets());
        assertTrue(sendToAll("tsSendMegaInPlace", expected));
    }

    @Test
    public void testDoesNotUnderstand() {
        patchMethod("Object", "tsSendUnknown:", "tsSendUnknown: x ^ [x tsUnknownSelector] on: MessageNotUnderstood do: [:e | e return: e message selector]");
        for (int i = 0; i < 3; i++) {
            assertTrue((boolean) evaluate("(" + RECEIVERS + " collect: [:x | Object new tsSendUnknown: x]) asSet asArray = #(#tsUnknownSelector)"));
        }
    }

    @Test
    public void testMethodInstallAndRemoval() {
        patchMethod("Object", "tsInstall", "tsInstall ^ 1");
        defineSender("tsSendInstall", "tsInstall");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendInstall: x]) = #(1 1 1)"));
        assertEquals(1, findSendNode("tsSendInstall", "tsInstall").getNumCachedTargets());
        /* A new override in a subclass must be found by cached receiver classes. */
        patchMethod("Symbol", "tsInstall", "tsInstall ^ 2");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendInstall: x]) = #(1 2 1)"));
        patchMethod("String", "tsInstall", "tsInstall ^ 3");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendInstall: x]) = #(3 2 1)"));
        evaluate("Symbol removeSelectorSilently: #tsInstall");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendInstall: x]) = #(3 3 1)"));
        evaluate("String removeSelectorSilently: #tsInstall");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendInstall: x]) = #(1 1 1)"));
    }

    /**
     * Removing a method must release the sends that are bound to it, although neither the classes
     * their lookups went through nor the method itself changed.
     */
    @Test
    public void testSendsAfterMethodRemoval() {
        patchMethod("Object", "tsRemovalProbe", "tsRemovalProbe ^ #super");
        patchMethod("OrderedCollection", "tsRemovalProbe", "tsRemovalProbe ^ #sub");
        patchMethod("Object", "tsRemovalCaller:", "tsRemovalCaller: obj ^ [obj tsRemovalProbe] on: MessageNotUnderstood do: [:e | e return: #dnu]");
        assertTrue((boolean) evaluate(String.join(" ",
                        "| coll results |",
                        "coll := OrderedCollection new.",
                        "results := OrderedCollection new.",
                        "1 to: 3 do: [:i | results add: (nil tsRemovalCaller: coll)].",
                        "OrderedCollection removeSelectorSilently: #tsRemovalProbe.",
                        "1 to: 3 do: [:i | results add: (nil tsRemovalCaller: coll)].",
                        "Object removeSelectorSilently: #tsRemovalProbe.",
                        "1 to: 3 do: [:i | results add: (nil tsRemovalCaller: coll)].",
                        "Object removeSelectorSilently: #tsRemovalCaller:.",
                        "results asArray = #(#sub #sub #sub #super #super #super #dnu #dnu #dnu)")));
    }

    /**
     * The target of a removed method is outdated, so that the send site can replace it. Removing a
     * method only flushes its selector, not the method.
     */
    @Test
    public void testRemovedMethodReleasesTarget() {
        patchMethod("Object", "tsRemovedTarget", "tsRemovedTarget ^ 1");
        patchMethod("String", "tsRemovedTarget", "tsRemovedTarget ^ 2");
        defineSender("tsSendRemovedTarget", "tsRemovedTarget");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendRemovedTarget: x]) = #(2 2 1)"));
        final Dispatch0Node node = findSendNode("tsSendRemovedTarget", "tsRemovedTarget");
        assertEquals(2, node.getNumCachedTargets());
        assertEquals(0, node.getNumOutdatedTargets());
        evaluate("String removeSelectorSilently: #tsRemovedTarget");
        assertEquals(1, node.getNumOutdatedTargets());
        assertEquals(2, node.getNumOutdatedClasses());
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendRemovedTarget: x]) = #(1 1 1)"));
        assertEquals(0, node.getNumOutdatedClasses());
        /* A method that replaces an inherited one must not be affected. */
        patchMethod("Symbol", "tsRemovedTarget", "tsRemovedTarget ^ 3");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendRemovedTarget: x]) = #(1 3 1)"));
        assertEquals(2, node.getNumCachedTargets());
        assertEquals(0, node.getNumOutdatedTargets());
    }

    @Test
    public void testMethodInstallWithMegamorphicLookup() {
        patchMethod("Object", "tsInstallMega", "tsInstallMega ^ 1");
        defineSender("tsSendInstallMega", "tsInstallMega");
        assertTrue(sendToAll("tsSendInstallMega", "#(1 1 1 1 1 1 1 1 1 1 1 1)"));
        assertTrue(findSendNode("tsSendInstallMega", "tsInstallMega").isMegamorphicLookup());
        /* The first is a cached receiver class, the second is looked up in the method cache. */
        patchMethod("SmallInteger", "tsInstallMega", "tsInstallMega ^ 2");
        patchMethod("Association", "tsInstallMega", "tsInstallMega ^ 3");
        assertTrue(sendToAll("tsSendInstallMega", "#(2 1 1 1 1 1 1 1 1 1 1 3)"));
        evaluate("SmallInteger removeSelectorSilently: #tsInstallMega. Association removeSelectorSilently: #tsInstallMega");
        assertTrue(sendToAll("tsSendInstallMega", "#(1 1 1 1 1 1 1 1 1 1 1 1)"));
    }

    /**
     * Outdated classes and targets are replaced in place: the cache must not grow when the same
     * method is installed again and again.
     */
    @Test
    public void testRepeatedMethodInstall() {
        patchMethod("Object", "tsReinstall", "tsReinstall ^ 0");
        defineSender("tsSendReinstall", "tsReinstall");
        for (int i = 1; i <= 20; i++) {
            patchMethod("String", "tsReinstall", "tsReinstall ^ " + i);
            assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendReinstall: x]) = #(" + i + " " + i + " 0)"));
        }
        final Dispatch0Node node = findSendNode("tsSendReinstall", "tsReinstall");
        assertEquals(3, node.getNumCachedClasses());
        assertEquals(2, node.getNumCachedTargets());
        assertFalse(node.isMegamorphicLookup());
    }

    /**
     * Installing a method flushes its selector. Only the cached classes whose lookup result
     * changes are affected, not every send site of the selector.
     */
    @Test
    public void testSelectorFlushIsSelective() {
        patchMethod("Object", "tsSelective", "tsSelective ^ 1");
        defineSender("tsSendSelective", "tsSelective");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendSelective: x]) = #(1 1 1)"));
        final Dispatch0Node node = findSendNode("tsSendSelective", "tsSelective");
        assertEquals(3, node.getNumCachedClasses());
        /* A method in a class that is not on the lookup path of any cached class. */
        patchMethod("Association", "tsSelective", "tsSelective ^ 2");
        assertEquals(0, node.getNumOutdatedClasses());
        /* Symbol inherits from String, SmallInteger does not. */
        patchMethod("String", "tsSelective", "tsSelective ^ 3");
        assertEquals(2, node.getNumOutdatedClasses());
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendSelective: x]) = #(3 3 1)"));
        assertEquals(0, node.getNumOutdatedClasses());
        assertEquals(3, node.getNumCachedClasses());
        evaluate("String removeSelectorSilently: #tsSelective");
        assertEquals(2, node.getNumOutdatedClasses());
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendSelective: x]) = #(1 1 1)"));
        assertFalse(node.isMegamorphicLookup());
    }

    /**
     * A full flush (primitive 89) must release the sends whose lookup has a different result,
     * here after methods were stored into a method dictionary without flushing their selectors.
     */
    @Test
    public void testFullFlushAfterMethodDictionaryChange() {
        patchMethod("Object", "tsFullFlushCaller:", "tsFullFlushCaller: obj ^ [obj tsFullFlushProbe] on: MessageNotUnderstood do: [:e | e return: #dnu]");
        patchMethod("Object", "tsFullFlushPerformer:", "tsFullFlushPerformer: obj ^ [obj perform: #tsFullFlushProbe] on: MessageNotUnderstood do: [:e | e return: #dnu]");
        assertTrue((boolean) evaluate(String.join(" ",
                        "| results send |",
                        "results := OrderedCollection new.",
                        "send := [2 timesRepeat: [results add: (nil tsFullFlushCaller: 3); add: (nil tsFullFlushPerformer: 3); add: (3 respondsTo: #tsFullFlushProbe)]].",
                        "send value.",
                        "Object methodDict at: #tsFullFlushProbe put: (ProtoObject >> #isNil) copy.",
                        "Object flushCache.",
                        "send value.",
                        "Object methodDict at: #tsFullFlushProbe put: (ProtoObject >> #notNil) copy.",
                        "Object flushCache.",
                        "send value.",
                        "Object methodDict removeKey: #tsFullFlushProbe.",
                        "Object flushCache.",
                        "send value.",
                        "results asArray = #(#dnu #dnu false #dnu #dnu false false false true false false true true true true true true true #dnu #dnu false #dnu #dnu false)")));
    }

    /** A full flush only affects the cached classes whose lookup result changed. */
    @Test
    public void testFullFlushIsSelective() {
        patchMethod("Object", "tsFullSelective", "tsFullSelective ^ 1");
        defineSender("tsSendFullSelective", "tsFullSelective");
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendFullSelective: x]) = #(1 1 1)"));
        final Dispatch0Node node = findSendNode("tsSendFullSelective", "tsFullSelective");
        assertEquals(3, node.getNumCachedClasses());
        evaluate("Object flushCache");
        assertEquals(0, node.getNumOutdatedClasses());
        /* Symbol inherits from String, SmallInteger does not. */
        evaluate("String methodDict at: #tsFullSelective put: (ProtoObject >> #isNil) copy. Object flushCache");
        assertEquals(2, node.getNumOutdatedClasses());
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendFullSelective: x]) = #(false false 1)"));
        assertEquals(0, node.getNumOutdatedClasses());
        assertEquals(3, node.getNumCachedClasses());
        evaluate("String methodDict removeKey: #tsFullSelective. Object flushCache");
        assertEquals(2, node.getNumOutdatedClasses());
        assertEquals(1, node.getNumOutdatedTargets());
        assertTrue((boolean) evaluate("({'a'. #a. 3} collect: [:x | Object new tsSendFullSelective: x]) = #(1 1 1)"));
        assertFalse(node.isMegamorphicLookup());
    }

    /** A full flush must also release the sends that call a fallback method. */
    @Test
    public void testFullFlushAfterFallbackMethodInstall() {
        evaluate("Object subclass: #TsFullFlushFallbackProbe instanceVariableNames: '' classVariableNames: '' poolDictionaries: '' category: 'TruffleSqueak-Tests'");
        evaluate("Object subclass: #TsFullFlushFallbackSource instanceVariableNames: '' classVariableNames: '' poolDictionaries: '' category: 'TruffleSqueak-Tests'");
        patchMethod("TsFullFlushFallbackSource", "doesNotUnderstand:", "doesNotUnderstand: aMessage ^ aMessage selector");
        patchMethod("Object", "tsFullFlushFallbackCaller:", "tsFullFlushFallbackCaller: obj ^ [obj tsFullFlushNotUnderstood] on: MessageNotUnderstood do: [:e | e return: #dnu]");
        assertTrue((boolean) evaluate(String.join(" ",
                        "| results probe |",
                        "results := OrderedCollection new.",
                        "probe := TsFullFlushFallbackProbe new.",
                        "2 timesRepeat: [results add: (nil tsFullFlushFallbackCaller: probe)].",
                        "TsFullFlushFallbackProbe methodDict at: #doesNotUnderstand: put: (TsFullFlushFallbackSource >> #doesNotUnderstand:) copy.",
                        "Object flushCache.",
                        "2 timesRepeat: [results add: (nil tsFullFlushFallbackCaller: probe)].",
                        "results asArray = #(#dnu #dnu #tsFullFlushNotUnderstood #tsFullFlushNotUnderstood)")));
    }

    /**
     * A cached {@code doesNotUnderstand:} method is called directly, so the cache must notice when
     * its call target is replaced without the selector being flushed (here: a changed bytecode).
     */
    @Test
    public void testFallbackMethodChange() {
        evaluate("Object subclass: #TsFallbackProbe instanceVariableNames: '' classVariableNames: '' poolDictionaries: '' category: 'TruffleSqueak-Tests'");
        patchMethod("TsFallbackProbe", "doesNotUnderstand:", "doesNotUnderstand: aMessage aMessage == nil ifTrue: [^ 3 squared]. ^ 3 negated");
        defineSender("tsSendToFallback", "tsNotUnderstood");
        assertTrue((boolean) evaluate("(Object new tsSendToFallback: TsFallbackProbe new) = -3"));
        assertTrue((boolean) evaluate(String.join(" ",
                        "| m sendNegated sendSquared positions |",
                        "m := TsFallbackProbe >> #doesNotUnderstand:.",
                        "sendNegated := 16r80 + (m literals indexOf: #negated) - 1.",
                        "sendSquared := 16r80 + (m literals indexOf: #squared) - 1.",
                        "positions := (m initialPC to: m size) select: [:i | (m at: i) = sendNegated].",
                        "m at: positions first put: sendSquared.",
                        "positions size = 1")));
        assertTrue((boolean) evaluate("(Object new tsSendToFallback: TsFallbackProbe new) = 9"));
    }

    @Test
    public void testSuperclassChange() {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| a b c results |",
                        "a := Object newSubclass. b := Object newSubclass. c := a newSubclass.",
                        "a compileSilently: 'tsWho ^ 1'. b compileSilently: 'tsWho ^ 2'.",
                        "results := OrderedCollection new.",
                        "2 timesRepeat: [results add: c new tsWho].",
                        "c superclass: b.",
                        "2 timesRepeat: [results add: c new tsWho].",
                        "results asArray = #(1 1 2 2)")));
    }

    /**
     * The {@code run:with:in:} method of an object used as method is looked up in the class of
     * that object, so the cache must follow changes to the superclass chain of that class.
     */
    @Test
    public void testObjectAsMethodSuperclassChange() {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| p1 p2 objectClass holder results |",
                        "p1 := Object newSubclass. p1 compileSilently: 'run: aSelector with: arguments in: aReceiver ^ 1'.",
                        "p2 := Object newSubclass. p2 compileSilently: 'run: aSelector with: arguments in: aReceiver ^ 2'.",
                        "objectClass := p1 newSubclass.",
                        "holder := Object newSubclass.",
                        "holder methodDict at: #tsObjectAsMethod put: objectClass new.",
                        "#tsObjectAsMethod flushCache.",
                        "results := OrderedCollection new.",
                        "1 to: 4 do: [:i | i = 3 ifTrue: [objectClass superclass: p2]. results add: holder new tsObjectAsMethod].",
                        "results asArray = #(1 1 2 2)")));
    }

    @Test
    public void testPrimitiveFailureFallback() {
        patchMethod("Object", "tsSendAt:", "tsSendAt: x ^ [x basicAt: 1] on: Error do: [:e | e return: #failed]");
        for (int i = 0; i < 3; i++) {
            assertTrue((boolean) evaluate("({#(7). Object new. 'a'. Array new. 3} collect: [:x | Object new tsSendAt: x]) = {7. #failed. 97. #failed. #failed}"));
        }
    }

    @Test
    public void testPerform() {
        patchMethod("Object", "tsPerformed", "tsPerformed ^ 1");
        patchMethod("String", "tsPerformed", "tsPerformed ^ 2");
        patchMethod("Object", "tsPerform:", "tsPerform: x ^ x perform: #tsPerformed");
        for (int i = 0; i < 3; i++) {
            assertTrue(sendToAll("tsPerform", "#(1 2 2 1 1 1 1 1 1 1 1 1)"));
        }
        /* A wrong number of arguments fails the primitive. */
        patchMethod("Object", "tsPerformBad:", "tsPerformBad: x ^ [x perform: #tsPerformed with: 1] on: Error do: [:e | e return: #failed]");
        for (int i = 0; i < 3; i++) {
            assertTrue((boolean) evaluate("(" + RECEIVERS + " collect: [:x | Object new tsPerformBad: x]) asSet asArray = #(#failed)"));
        }
    }

    /**
     * Extended sends pass up to five arguments directly and more arguments in an array. The
     * literals of the padding move the selectors out of the range of the short send bytecodes.
     */
    private static void assertExtendedSends(final String encoderClass) {
        assertTrue((boolean) evaluate(String.join(" ",
                        "| c |",
                        "c := Object newSubclass.",
                        "[CompiledMethod preferredBytecodeSetEncoderClass: " + encoderClass + ".",
                        "    c compileSilently: 'tsArgs0 ^ 0'.",
                        "    c compileSilently: 'tsArgs: a ^ a'.",
                        "    c compileSilently: 'tsArgs: a b: b ^ a + b'.",
                        "    c compileSilently: 'tsArgs: a b: b c: c ^ a + b + c'.",
                        "    c compileSilently: 'tsArgs: a b: b c: c d: d ^ a + b + c + d'.",
                        "    c compileSilently: 'tsArgs: a b: b c: c d: d e: e ^ a + b + c + d + e'.",
                        "    c compileSilently: 'tsArgs: a b: b c: c d: d e: e f: f ^ a + b + c + d + e + f'.",
                        "    c compileSilently: 'tsArgs: a b: b c: c d: d e: e f: f g: g ^ a + b + c + d + e + f + g'.",
                        "    c compileSilently: 'tsValue: aBlock b: b c: c ^ aBlock value: b + c'.",
                        "    c compileSilently: 'tsSendAll | padding |",
                        "        padding := {#p1. #p2. #p3. #p4. #p5. #p6. #p7. #p8}, {#p9. #p10. #p11. #p12. #p13. #p14. #p15. #p16}.",
                        "        ^ {self tsArgs0. self tsArgs: 1. self tsArgs: 1 b: 2. self tsArgs: 1 b: 2 c: 3. self tsArgs: 1 b: 2 c: 3 d: 4.",
                        "            self tsArgs: 1 b: 2 c: 3 d: 4 e: 5. self tsArgs: 1 b: 2 c: 3 d: 4 e: 5 f: 6. self tsArgs: 1 b: 2 c: 3 d: 4 e: 5 f: 6 g: 7}'.",
                        "    c compileSilently: 'tsSendAllWide | padding |",
                        "        padding := {#p1. #p2. #p3. #p4. #p5. #p6. #p7. #p8}, {#p9. #p10. #p11. #p12. #p13. #p14. #p15. #p16},",
                        "            {#p17. #p18. #p19. #p20. #p21. #p22. #p23. #p24}, {#p25. #p26. #p27. #p28. #p29. #p30. #p31. #p32}, {#p33. #p34. #p35. #p36}.",
                        "        ^ {self tsArgs0. self tsArgs: 1. self tsArgs: 1 b: 2. self tsArgs: 1 b: 2 c: 3. self tsArgs: 1 b: 2 c: 3 d: 4.",
                        "            self tsArgs: 1 b: 2 c: 3 d: 4 e: 5. self tsArgs: 1 b: 2 c: 3 d: 4 e: 5 f: 6. self tsArgs: 1 b: 2 c: 3 d: 4 e: 5 f: 6 g: 7}'.",
                        "    c compileSilently: 'tsNonLocalReturn self tsValue: [:x | ^ x] b: 2 c: 3. ^ 0'.",
                        "    c compileSilently: 'doesNotUnderstand: aMessage ^ aMessage arguments'.",
                        "    c compileSilently: 'tsNotUnderstood ^ self tsMissing: 1 b: 2 c: 3']",
                        "    ensure: [CompiledMethod preferredBytecodeSetEncoderClass: EncoderForSistaV1].",
                        "((c >> #tsSendAll) encoderClass == " + encoderClass + ") and: [(1 to: 3) allSatisfy: [:i |",
                        "    c new tsSendAll = #(0 1 3 6 10 15 21 28) and: [c new tsSendAllWide = #(0 1 3 6 10 15 21 28)",
                        "        and: [c new tsNonLocalReturn = 5 and: [c new tsNotUnderstood = #(1 2 3)]]]]]")));
    }

    @Test
    public void testExtendedSendsSistaV1() {
        assertExtendedSends("EncoderForSistaV1");
    }

    @Test
    public void testExtendedSendsV3PlusClosures() {
        assertExtendedSends("EncoderForV3PlusClosures");
    }
}
