/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;
import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.ContextObject.FrameHandling;
import de.hpi.swa.trufflesqueak.model.EphemeronObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.WeakVariablePointersObject;

public final class ObjectGraphUtils {
    private static final int ADDITIONAL_SPACE = 10_000;
    private static int lastSeenObjects = 500_000;

    private final SqueakImageContext image;
    private final boolean trackOperations;

    private final EconomicMap<Object, Object> becomeMap = EconomicMap.create(Equivalence.IDENTITY);
    /*
     * Reverse index of becomeMap (target -> sources), so that a lazy become only needs to update the
     * entries it adds or redirects. becomeMap is only cleared by the next full heap traversal, so
     * processing all of its entries on every call made a series of lazy becomes quadratic.
     */
    private final EconomicMap<Object, ArrayList<Object>> becomeSources = EconomicMap.create(Equivalence.IDENTITY);

    public ObjectGraphUtils(final SqueakImageContext image) {
        this.image = image;
        this.trackOperations = image.options.printResourceSummary() || LogUtils.OBJECT_GRAPH.isLoggable(Level.FINE);
    }

    public static int getLastSeenObjects() {
        return lastSeenObjects;
    }

    /** Updates the estimate for the number of objects, which is used to size data structures. */
    public static void setLastSeenObjects(final int numObjects) {
        lastSeenObjects = numObjects;
    }

    /**
     * Triggered by a Smalltalk garbage collection request. We need to do two things: remove
     * forwarding pointers, and remove spurious references from the stacks of dead frames. Any
     * tracing of the object graph with FrameHandling.SCRUB will remove the spurious references, so
     * if an unfollow is needed to remove the forwarding pointers, we're done. Otherwise, we ask for
     * all instances of a null class to force a full trace.
     */
    @TruffleBoundary
    public void flushDeadReferences() {
        if (isUnfollowNeeded()) {
            unfollow();
        } else {
            allInstancesOf(null);
        }
    }

    /**
     * Removes spurious references from the unused stack slots of the active frames without
     * tracing the object graph. Used for incremental collections.
     */
    @TruffleBoundary
    public static void scrubActiveFrames() {
        Truffle.getRuntime().iterateFrames(frameInstance -> {
            if (FrameAccess.isTruffleSqueakFrame(frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY))) {
                FrameAccess.iterateStackObjects(frameInstance.getFrame(FrameInstance.FrameAccess.READ_WRITE), FrameHandling.SCRUB, null);
            }
            return null; // continue
        });
    }

    private record AllInstancesTask(ObjectTracer roots, ArrayDeque<AbstractSqueakObjectWithHash> objects,
                    UnmodifiableEconomicMap<Object, Object> fromToMap) implements Runnable {
        public void run() {
            final ObjectTracer tracer = roots.copyEmpty();
            final boolean needsBecome = !fromToMap.isEmpty();
            AbstractSqueakObjectWithHash root;
            while ((root = roots.getNextWithLock()) != null) {
                AbstractSqueakObjectWithHash currentObject = root;
                do {
                    if (needsBecome) {
                        currentObject.pointersBecomeOneWay(fromToMap);
                    }
                    objects.add(currentObject);
                    tracer.tracePointers(currentObject);
                } while ((currentObject = tracer.getNext()) != null);
            }
        }
    }

    @TruffleBoundary
    public Object[] allInstances() {
        final long startTime = System.nanoTime();

        final ObjectTracer roots = ObjectTracer.fromRoots(image, true, FrameHandling.SCAN);

        final Runnable[] tasks = new Runnable[Workers.COUNT];
        final List<ArrayDeque<AbstractSqueakObjectWithHash>> objectsList = new ArrayList<>(Workers.COUNT);
        final int initialSize = (lastSeenObjects + ADDITIONAL_SPACE) / Workers.COUNT;
        for (int i = 0; i < Workers.COUNT; i++) {
            final ArrayDeque<AbstractSqueakObjectWithHash> objects = new ArrayDeque<>(initialSize);
            objectsList.add(objects);
            tasks[i] = new AllInstancesTask(roots, objects, becomeMap);
        }
        runTasks(tasks);
        roots.markWeaklyReachableObjects(becomeMap);
        postProcessBecomeMap(null);

        int totalSize = 0;
        for (ArrayDeque<AbstractSqueakObjectWithHash> deque : objectsList) {
            totalSize += deque.size();
        }
        lastSeenObjects = totalSize;

        final AbstractSqueakObjectWithHash[] result = new AbstractSqueakObjectWithHash[totalSize];
        int i = 0;
        for (final ArrayDeque<AbstractSqueakObjectWithHash> deque : objectsList) {
            for (final AbstractSqueakObjectWithHash value : deque) {
                result[i++] = value;
            }
        }

        if (trackOperations) {
            ObjectGraphOperations.ALL_INSTANCES.addNanos(System.nanoTime() - startTime);
        }
        return result;
    }

    private record AllInstancesOfTask(ClassObject targetClass, ObjectTracer roots,
                    ArrayDeque<AbstractSqueakObjectWithHash> objects,
                    UnmodifiableEconomicMap<Object, Object> fromToMap) implements Runnable {
        public void run() {
            final ObjectTracer tracer = roots.copyEmpty();
            final SqueakImageContext image = tracer.image;
            final boolean needsBecome = !fromToMap.isEmpty();
            AbstractSqueakObjectWithHash root;
            while ((root = roots.getNextWithLock()) != null) {
                AbstractSqueakObjectWithHash currentObject = root;
                do {
                    if (needsBecome) {
                        currentObject.pointersBecomeOneWay(fromToMap);
                    }
                    if (targetClass == currentObject.getSqueakClass(image)) {
                        objects.add(currentObject);
                    }
                    tracer.tracePointers(currentObject);
                } while ((currentObject = tracer.getNext()) != null);
            }
        }
    }

    @TruffleBoundary
    public Object[] allInstancesOf(final ClassObject targetClass) {
        final long startTime = System.nanoTime();

        // Scrub the stack frames if targetClass is null.
        final ObjectTracer roots = ObjectTracer.fromRoots(image, true, targetClass == null ? FrameHandling.SCRUB : FrameHandling.SCAN);

        final Runnable[] tasks = new Runnable[Workers.COUNT];
        final List<ArrayDeque<AbstractSqueakObjectWithHash>> objectsList = new ArrayList<>(Workers.COUNT);
        for (int i = 0; i < Workers.COUNT; i++) {
            final ArrayDeque<AbstractSqueakObjectWithHash> objects = new ArrayDeque<>();
            objectsList.add(objects);
            tasks[i] = new AllInstancesOfTask(targetClass, roots, objects, becomeMap);
        }
        runTasks(tasks);
        roots.markWeaklyReachableObjects(becomeMap);
        postProcessBecomeMap(targetClass);

        int totalSize = 0;
        for (ArrayDeque<AbstractSqueakObjectWithHash> deque : objectsList) {
            totalSize += deque.size();
        }

        final AbstractSqueakObjectWithHash[] result = new AbstractSqueakObjectWithHash[totalSize];
        int i = 0;
        for (final ArrayDeque<AbstractSqueakObjectWithHash> deque : objectsList) {
            for (final AbstractSqueakObjectWithHash value : deque) {
                result[i++] = value;
            }
        }

        if (trackOperations) {
            ObjectGraphOperations.ALL_INSTANCES_OF.addNanos(System.nanoTime() - startTime);
        }
        return result;
    }

    @TruffleBoundary
    public AbstractSqueakObject someInstanceOf(final ClassObject targetClass) {
        final long startTime = System.nanoTime();
        final ArrayDeque<AbstractSqueakObjectWithHash> marked = new ArrayDeque<>();
        final ObjectTracer tracer = ObjectTracer.fromRoots(image, true, FrameHandling.SCAN);
        AbstractSqueakObject result = NilObject.SINGLETON;
        AbstractSqueakObjectWithHash currentObject;
        while ((currentObject = tracer.getNext()) != null) {
            marked.add(currentObject);
            if (targetClass == currentObject.getSqueakClass(tracer.image)) {
                result = currentObject;
                // Unmark marked objects
                tracer.unmarkAll(marked);
                // Restore marking flag
                image.toggleCurrentMarkingFlag();
                break;
            } else {
                tracer.tracePointers(currentObject);
            }
        }
        if (result == NilObject.SINGLETON) {
            /* The traversal was completed and the marks are kept. */
            tracer.markWeaklyReachableObjects(EconomicMap.emptyMap());
        }
        if (trackOperations) {
            ObjectGraphOperations.SOME_INSTANCE_OF.addNanos(System.nanoTime() - startTime);
        }
        return result;
    }

    @TruffleBoundary
    public AbstractSqueakObject nextObject(final AbstractSqueakObjectWithHash targetObject) {
        // Should not be parallelized since Smalltalk is assuming a fixed order enumeration
        // of all live objects and a parallel search is likely to produce a different result
        // each time it is called.
        final long startTime = System.nanoTime();
        final ArrayDeque<AbstractSqueakObjectWithHash> marked = new ArrayDeque<>();
        final ObjectTracer tracer = ObjectTracer.fromRoots(image, true, FrameHandling.SCAN);
        AbstractSqueakObjectWithHash currentObject = tracer.getNext();
        AbstractSqueakObject result = currentObject; // first object
        boolean foundObject = false;
        while (currentObject != null) {
            marked.add(currentObject);
            if (foundObject) {
                result = currentObject;
                // Unmark marked objects
                tracer.unmarkAll(marked);
                // Restore marking flag
                image.toggleCurrentMarkingFlag();
                break;
            }
            if (currentObject == targetObject) {
                foundObject = true;
            }
            tracer.tracePointers(currentObject);
            currentObject = tracer.getNext();
        }
        if (currentObject == null) {
            /* The traversal was completed and the marks are kept. */
            tracer.markWeaklyReachableObjects(EconomicMap.emptyMap());
        }
        if (trackOperations) {
            ObjectGraphOperations.NEXT_OBJECT.addNanos(System.nanoTime() - startTime);
        }
        return result;
    }

    /**
     * Convenience overload of {@link #pointersBecomeOneWay(Object, Object[], Object[], boolean)}
     * for callers that do not need a tracked receiver object resolved.
     */
    @TruffleBoundary
    public void pointersBecomeOneWay(final Object[] fromPointers, final Object[] toPointers, final boolean copyHash) {
        pointersBecomeOneWay(null, fromPointers, toPointers, copyHash);
    }

    /**
     * Replaces all references to each object in {@code fromPointers} with the corresponding object
     * in {@code toPointers} (Squeak's {@code #elementsForwardIdentityTo:} primitive).
     *
     * <p>When every {@code from} and {@code to} is an {@link AbstractSqueakObjectWithClassAndHash},
     * forwarding pointers are installed lazily in each object's class slot ({@link
     * AbstractSqueakObjectWithClassAndHash#forwardTo}) and only active Truffle stack frames are
     * rewritten immediately; heap references and {@link #becomeMap} are cleaned up on the next full
     * heap traversal. Otherwise, the entire object graph is rewritten eagerly.
     *
     * <p>Like the OpenSmalltalk VM, this first follows elements of both arrays that were forwarded
     * by an earlier call, and then processes the pairs in order: a {@code from} that already
     * appeared earlier in {@code fromPointers} is skipped, and a {@code to} that already appeared
     * as a {@code from} is replaced by its target. Consequently, {@link #becomeMap} never contains
     * a cycle, not even for requests such as {@code [A, B] -> [B, A]}.
     *
     * @param receiver optional object (such as the primitive's {@code fromArray} receiver) whose
     *            post-become identity should be returned, or {@code null}
     * @param fromPointers source objects whose identity is being forwarded
     * @param toPointers target objects receiving the forwarded references
     * @param copyHash {@code true} if each target heap object should adopt its source's Squeak hash
     * @return the resolved target of {@code receiver} if it was forwarded or replaced, {@code null}
     *         if {@code receiver} was {@code null}, or {@code receiver} unchanged otherwise
     */
    @TruffleBoundary
    public Object pointersBecomeOneWay(final Object receiver, final Object[] fromPointers, final Object[] toPointers, final boolean copyHash) {
        final long startTime = System.nanoTime();
        boolean useForwardingPointers = true;
        final ArrayList<Object> changedSources = new ArrayList<>(fromPointers.length);
        for (int i = 0; i < fromPointers.length; i++) {
            /*
             * Heap slots are only updated lazily, so both arrays may still contain objects that
             * were forwarded by an earlier call. Follow them, so that keys of becomeMap are never
             * used as `from` or `to` again.
             */
            final Object from = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(fromPointers[i]);
            if (becomeMap.containsKey(from)) {
                continue; // Appeared earlier in fromPointers, the first occurrence wins.
            }
            Object to = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(toPointers[i]);
            /* Appeared earlier in fromPointers, use its target instead (becomeMap is always flat). */
            to = becomeMap.get(to, to);
            if (from != to) {
                /* `from` is not a key and `to` has no successor, so becomeMap stays acyclic. */
                putBecomeEntry(from, to, changedSources);
                if (from instanceof final AbstractSqueakObjectWithClassAndHash f && to instanceof final AbstractSqueakObjectWithClassAndHash t) {
                    if (copyHash) {
                        t.setSqueakHash(MiscUtils.toIntExact(f.getOrCreateSqueakHash()));
                    }
                } else {
                    useForwardingPointers = false;
                }
            }
        }
        Object result = AbstractSqueakObjectWithClassAndHash.resolveForwardingPointer(receiver);
        if (!becomeMap.isEmpty()) {
            if (result != null) {
                result = becomeMap.get(result, result);
            }
            /*
             * Also needed on the eager path: forwardTo invalidates assumptions that caches (e.g., of
             * a replaced method) depend on, and the heap traversal does not reach those caches.
             * Entries from earlier lazy calls that were not redirected already forward to their
             * target.
             */
            for (final Object source : changedSources) {
                /* A redirected entry may already forward to its target; avoid redundant invalidations. */
                if (source instanceof final AbstractSqueakObjectWithClassAndHash from && becomeMap.get(from) instanceof final AbstractSqueakObjectWithClassAndHash to &&
                                (from.isNotForwarded() || from.getForwardingPointer() != to)) {
                    from.forwardTo(to);
                }
            }
            if (useForwardingPointers) {
                pointersBecomeOneWayFrames(null, becomeMap);
            } else {
                final ObjectTracer roots = ObjectTracer.fromRoots(image, false, FrameHandling.SCAN);
                pointersBecomeOneWayFrames(roots::addIfUnmarked, becomeMap);
                roots.addIfUnmarked(result);
                becomeOneWayManyPairs(roots);
            }
        }
        if (trackOperations) {
            ObjectGraphOperations.POINTERS_BECOME_ONE_WAY.addNanos(System.nanoTime() - startTime);
        }
        return result;
    }

    /**
     * Adds {@code from -> to} to {@link #becomeMap} and redirects all entries that pointed to
     * {@code from} (e.g., {@code A -> B} followed by {@code B -> C}) directly to {@code to}, so that
     * every entry points to its terminal target. Chains can arise within a single bulk batch or
     * across consecutive lazy calls before {@link #becomeMap} is cleared by a full heap traversal.
     */
    private void putBecomeEntry(final Object from, final Object to, final ArrayList<Object> changedSources) {
        assert !becomeMap.containsKey(from) && !becomeMap.containsKey(to) && from != to;
        becomeMap.put(from, to);
        changedSources.add(from);
        final ArrayList<Object> sourcesOfFrom = becomeSources.removeKey(from);
        if (sourcesOfFrom != null) {
            for (final Object source : sourcesOfFrom) {
                becomeMap.put(source, to);
                changedSources.add(source);
            }
        }
        ArrayList<Object> sourcesOfTo = becomeSources.get(to);
        if (sourcesOfTo == null) {
            /* Common case of a single chain (A -> B, then B -> C): reuse the list of `from`. */
            sourcesOfTo = sourcesOfFrom != null ? sourcesOfFrom : new ArrayList<>(1);
            becomeSources.put(to, sourcesOfTo);
        } else if (sourcesOfFrom != null) {
            sourcesOfTo.addAll(sourcesOfFrom);
        }
        sourcesOfTo.add(from);
    }

    public boolean isUnfollowNeeded() {
        return !becomeMap.isEmpty();
    }

    @TruffleBoundary
    public void unfollow() {
        if (becomeMap.isEmpty()) {
            return; // nothing to do
        }
        final long startTime = System.nanoTime();
        becomeOneWayManyPairs(ObjectTracer.fromRoots(image, true, FrameHandling.SCRUB));
        if (trackOperations) {
            ObjectGraphOperations.UNFOLLOW.addNanos(System.nanoTime() - startTime);
        }
    }

    private void becomeOneWayManyPairs(final ObjectTracer roots) {
        final Runnable[] tasks = new Runnable[Workers.COUNT];
        for (int i = 0; i < Workers.COUNT; i++) {
            tasks[i] = new BecomeOneWayManyPairsTask(roots, becomeMap);
        }
        runTasks(tasks); // TODO: run these tasks async?
        roots.markWeaklyReachableObjects(becomeMap);
        postProcessBecomeMap(null);
    }

    private record BecomeOneWayManyPairsTask(ObjectTracer roots,
                    UnmodifiableEconomicMap<Object, Object> fromToMap) implements Runnable {
        public void run() {
            final ObjectTracer tracer = roots.copyEmpty();
            AbstractSqueakObjectWithHash root;
            while ((root = roots.getNextWithLock()) != null) {
                AbstractSqueakObjectWithHash currentObject = root;
                do {
                    currentObject.pointersBecomeOneWay(fromToMap);
                    tracer.tracePointers(currentObject);
                } while ((currentObject = tracer.getNext()) != null);
            }
        }
    }

    private static boolean referencesAnyOf(final Object object, final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        return object != null && (fromToMap.containsKey(object) || object instanceof final BlockClosureObject closure && closure.referencesAnyOf(fromToMap));
    }

    private static boolean referencesAnyOf(final Frame frame, final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        for (final Object argument : frame.getArguments()) {
            if (referencesAnyOf(argument, fromToMap)) {
                return true;
            }
        }
        final ContextObject context = FrameAccess.getContext(frame);
        if (context != null && fromToMap.containsKey(context)) {
            return true;
        }
        final boolean[] found = {false};
        FrameAccess.iterateStackObjects(frame, FrameHandling.SCAN, stackObject -> {
            if (!found[0] && referencesAnyOf(stackObject, fromToMap)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    @TruffleBoundary
    private static void pointersBecomeOneWayFrames(final Consumer<Object> tracerOrNull, final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        Truffle.getRuntime().iterateFrames((frameInstance) -> {
            final Frame current;
            if (tracerOrNull == null) {
                /*
                 * Requesting a frame for writing deoptimizes it. Most frames do not reference any
                 * of the objects that are being forwarded, so look at them read-only first and
                 * leave their compiled code alone.
                 */
                final Frame readOnly = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
                if (!FrameAccess.isTruffleSqueakFrame(readOnly)) {
                    return null; // skip
                }
                if (!referencesAnyOf(readOnly, fromToMap)) {
                    return null; // nothing to patch, continue
                }
                current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_WRITE);
            } else {
                current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_WRITE);
                if (!FrameAccess.isTruffleSqueakFrame(current)) {
                    return null; // skip
                }
            }
            final Consumer<Object> tracer = tracerOrNull == null ? _ -> {
            } : tracerOrNull;
            final Object[] arguments = current.getArguments();
            for (int i = 0; i < arguments.length; i++) {
                final Object argument = arguments[i];
                if (argument != null) {
                    final Object migratedValue = fromToMap.get(argument);
                    if (migratedValue != null) {
                        arguments[i] = migratedValue;
                    }
                    patchClosure(arguments[i], fromToMap);
                }
                tracer.accept(arguments[i]);
            }

            final ContextObject context = FrameAccess.getContext(current);
            if (context != null) {
                final Object toContext = fromToMap.get(context);
                if (toContext instanceof final ContextObject o) {
                    FrameAccess.setContext(current, o);
                }
                tracer.accept(FrameAccess.getContext(current));
            }

            FrameAccess.iterateStackObjectsWithReplacement(current, false, stackObject -> {
                if (stackObject != null) {
                    final Object migratedObject = fromToMap.get(stackObject);
                    final Object currentObject = Objects.requireNonNullElse(migratedObject, stackObject);
                    patchClosure(currentObject, fromToMap);
                    tracer.accept(currentObject);
                    return migratedObject;
                } else {
                    return null;
                }
            });
            return null; // continue
        });
    }

    /**
     * Closures referenced from active frames (e.g., the block of a running loop) keep their receiver
     * and copied values for all subsequent activations. Patch them eagerly, otherwise each
     * activation reads a forwarded object and deoptimizes when resolving the forwarding pointer.
     */
    private static void patchClosure(final Object object, final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        if (object instanceof final BlockClosureObject closure) {
            closure.pointersBecomeOneWay(fromToMap);
        }
    }

    private record EphemeronsTask(ObjectTracer roots, ArrayDeque<EphemeronObject> ephemeronsToBeTraced) implements Runnable {
        public void run() {
            final ObjectTracer tracer = roots.copyEmpty();
            AbstractSqueakObjectWithHash root;
            while ((root = roots.getNextWithLock()) != null) {
                AbstractSqueakObjectWithHash currentObject = root;
                do {
                    // Ephemerons are traced in a special way.
                    if (currentObject instanceof final EphemeronObject ephemeronObject) {
                        // Defer all ephemerons to be traced safely in the sequential phase.
                        synchronized (ephemeronsToBeTraced) {
                            ephemeronsToBeTraced.add(ephemeronObject);
                        }
                    } else {
                        // Normal object
                        tracer.tracePointers(currentObject);
                    }
                } while ((currentObject = tracer.getNext()) != null);
            }
        }
    }

    @TruffleBoundary
    public boolean checkEphemerons() {
        assert !isUnfollowNeeded();

        final long startTime = System.nanoTime();

        final ObjectTracer roots = ObjectTracer.fromRoots(image, true, FrameHandling.SCAN);

        // Mark and trace all non-ephemeron objects. Mark and trace ephemerons that have
        // been signaled or whose keys have been marked. Save all other ephemerons for later.
        final Runnable[] tasks = new Runnable[Workers.COUNT];
        final ArrayDeque<EphemeronObject> ephemeronsToBeTraced = new ArrayDeque<>();
        for (int i = 0; i < Workers.COUNT; i++) {
            tasks[i] = new EphemeronsTask(roots, ephemeronsToBeTraced);
        }
        runTasks(tasks);

        // Now, trace the ephemerons until there are only ephemerons whose keys are reachable
        // through ephemerons.
        traceRemainingEphemerons(ephemeronsToBeTraced, roots);

        // Only now, so that weakly reachable keys do not keep their ephemerons from firing.
        roots.markWeaklyReachableObjects(EconomicMap.emptyMap());

        // Make sure that they do not signal more than once.
        image.ephemeronsQueue.addAll(ephemeronsToBeTraced);
        for (EphemeronObject ephemeronObject : ephemeronsToBeTraced) {
            ephemeronObject.setHasBeenSignaled();
        }
        if (trackOperations) {
            ObjectGraphOperations.CHECK_EPHEMERONS.addNanos(System.nanoTime() - startTime);
        }

        return !image.ephemeronsQueue.isEmpty();
    }

    private static void traceRemainingEphemerons(final ArrayDeque<EphemeronObject> ephemeronsToBeMarked, final ObjectTracer tracer) {
        // Trace the ephemerons that have marked keys until there are only ephemerons with unmarked
        // keys left.
        while (true) {
            boolean finished = true;
            final Iterator<EphemeronObject> iterator = ephemeronsToBeMarked.iterator();
            while (iterator.hasNext()) {
                final EphemeronObject ephemeronObject = iterator.next();
                // An Ephemeron is traced normally if it has been signaled or its key has
                // been marked already. Otherwise, they are traced after all other objects.
                if (ephemeronObject.hasBeenSignaled() || ephemeronObject.keyHasBeenMarked(tracer)) {
                    tracer.tracePointers(ephemeronObject);
                    iterator.remove();
                    finished = false;
                }
            }
            if (finished) {
                break;
            }
            finishPendingMarking(tracer);
        }

        if (ephemeronsToBeMarked.isEmpty()) {
            return;
        }

        // Now, we have ephemerons whose keys are reachable only through ephemerons.
        // Mark them to keep consistent marking flags.
        for (EphemeronObject ephemeronObject : ephemeronsToBeMarked) {
            tracer.tracePointers(ephemeronObject);
        }
        finishPendingMarking(tracer);
    }

    private static void finishPendingMarking(final ObjectTracer tracer) {
        AbstractSqueakObjectWithHash currentObject;
        while ((currentObject = tracer.getNext()) != null) {
            tracer.tracePointers(currentObject);
        }
    }

    private static void runTasks(final Runnable[] tasks) {
        assert tasks.length == Workers.COUNT;
        try {
            runInParallel(tasks);
        } catch (final RuntimeException e) {
            throw CompilerDirectives.shouldNotReachHere("runTasks failed", e);
        }
    }

    public static int getNumWorkers() {
        return Workers.COUNT;
    }

    /**
     * Runs the tasks on the worker threads (at most {@link #getNumWorkers()} at a time) and waits
     * until all are done. The workers have not entered the context, so tasks must not use
     * {@link SqueakImageContext#get}. Rethrows the first exception of a task.
     */
    @TruffleBoundary
    public static void runInParallel(final Runnable[] tasks) {
        if (tasks.length == 1) {
            tasks[0].run();
        } else {
            awaitWorkers(submitToWorkers(tasks));
        }
    }

    /** Like {@link #runInParallel}, but does not wait. Must be followed by {@link #awaitWorkers}. */
    @TruffleBoundary
    public static Future<?>[] submitToWorkers(final Runnable[] tasks) {
        final Future<?>[] futures = new Future<?>[tasks.length];
        for (int i = 0; i < tasks.length; i++) {
            futures[i] = Workers.EXECUTOR.submit(tasks[i]);
        }
        return futures;
    }

    /** Waits until all tasks are done and rethrows the first exception of a task. */
    @TruffleBoundary
    public static void awaitWorkers(final Future<?>[] futures) {
        Throwable failure = null;
        boolean interrupted = false;
        for (final Future<?> future : futures) {
            while (true) {
                try {
                    future.get();
                    break;
                } catch (final InterruptedException e) {
                    interrupted = true; /* Still wait: the tasks must not outlive their caller. */
                } catch (final ExecutionException e) {
                    if (failure == null) {
                        failure = e.getCause();
                    }
                    break;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (failure instanceof final RuntimeException e) {
            throw e;
        } else if (failure instanceof final Error e) {
            throw e;
        } else if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    private void postProcessBecomeMap(final ClassObject classObjectOrNull) {
        image.purgeDuplicateAndUnreachableClassTableEntriesFor(classObjectOrNull, becomeMap);
        becomeMap.clear();
        becomeSources.clear();
    }

    public static final class ObjectTracer {
        /* Using a stack for DFS traversal when walking Smalltalk objects. */
        private final ArrayDeque<AbstractSqueakObjectWithHash> workStack = new ArrayDeque<>();
        public final SqueakImageContext image;
        private final boolean currentMarkingFlag;
        public final FrameHandling frameHandling;
        /** The traced objects with weak pointers, shared by all tracers of a traversal. */
        private final ArrayDeque<WeakVariablePointersObject> weakObjects;

        private ObjectTracer(final SqueakImageContext image, final boolean markingFlag, final FrameHandling frameHandling, final ArrayDeque<WeakVariablePointersObject> weakObjects) {
            this.image = image;
            this.currentMarkingFlag = markingFlag;
            this.frameHandling = frameHandling;
            this.weakObjects = weakObjects;
        }

        /** Return an empty traversal based on this root traversal. */
        public ObjectTracer copyEmpty() {
            return new ObjectTracer(image, currentMarkingFlag, frameHandling, weakObjects);
        }

        /** Weak pointers are not traced, but see {@link #markWeaklyReachableObjects}. */
        public void addWeakObject(final WeakVariablePointersObject object) {
            synchronized (weakObjects) {
                weakObjects.add(object);
            }
        }

        /**
         * Marks the objects that are reachable through weak pointers only. Must be called on the
         * root tracer when a traversal has marked all other objects and keeps its marks.
         *
         * <p>
         * An object counts as marked if its mark bit has the value of the traversal's marking
         * flag, which alternates between two values. Each complete traversal must thus mark every
         * object that may be part of a later traversal: an object that is not marked keeps the
         * value of the traversal before, which is the value of the next one, and that traversal
         * would neither visit the object nor trace its pointers. Weakly reachable objects are such
         * objects: they become part of later traversals when the image reads them from their weak
         * container and stores them elsewhere (e.g., a symbol that is only in the symbol table and
         * then interned again). They are not added to the results of a traversal, but pending
         * forwarding pointers are resolved in them like in all other objects.
         */
        private void markWeaklyReachableObjects(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
            assert workStack.isEmpty() : "All strongly reachable objects must have been traced";
            final boolean needsBecome = !fromToMap.isEmpty();
            WeakVariablePointersObject weakObject;
            /* Tracing a weakly reachable object may add further objects with weak pointers. */
            while ((weakObject = weakObjects.pollFirst()) != null) {
                weakObject.traceWeakPointers(this);
                AbstractSqueakObjectWithHash currentObject;
                while ((currentObject = getNext()) != null) {
                    if (needsBecome) {
                        currentObject.pointersBecomeOneWay(fromToMap);
                    }
                    tracePointers(currentObject);
                }
            }
        }

        /**
         * Return an ObjectTracer initialized with the roots and optionally including objects in the
         * Truffle frames. Flips the global marking flag.
         */
        private static ObjectTracer fromRoots(final SqueakImageContext image, final boolean includeActiveFrames, final FrameHandling frameHandling) {
            final ObjectTracer tracer = new ObjectTracer(image, image.toggleCurrentMarkingFlag(), frameHandling, new ArrayDeque<>());
            tracer.addRoots(includeActiveFrames);
            return tracer;
        }

        private void addRoots(final boolean includeActiveFrames) {
            /* Add roots, in reversed order because workStack is LIFO. */
            if (includeActiveFrames) {
                addObjectsFromFrames();
            }

            /*
             * Unreachable ephemerons in the queue must be kept visible to the rest of the image.
             * These are technically "dead" and do not need to be saved when the image is stored on
             * disk, but by tracing them we avoid an expensive reachability test in the
             * fetch-next-mourner primitive.
             */
            for (final AbstractSqueakObjectWithHash object : image.ephemeronsQueue) {
                addIfUnmarked(object);
            }

            /* Trace the special objects to give separate roots to the threads. */
            addIfUnmarked(image.specialObjectsArray);
            tracePointers(image.specialObjectsArray.resolveForwardingPointer());
        }

        private void addObjectsFromFrames() {
            CompilerAsserts.neverPartOfCompilation();
            final boolean shouldScrub = frameHandling == FrameHandling.SCRUB;

            Truffle.getRuntime().iterateFrames(frameInstance -> {
                final Frame readOnlyFrame = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);

                if (FrameAccess.isTruffleSqueakFrame(readOnlyFrame)) {
                    final Frame current = shouldScrub ? frameInstance.getFrame(FrameInstance.FrameAccess.READ_WRITE) : readOnlyFrame;
                    addAllIfUnmarked(current.getArguments());
                    addIfUnmarked(FrameAccess.getContext(current));
                    FrameAccess.iterateStackObjects(current, frameHandling, this::addIfUnmarked);
                }
                return null; // continue
            });
        }

        private AbstractSqueakObjectWithHash getNext() {
            return workStack.pollFirst();
        }

        private synchronized AbstractSqueakObjectWithHash getNextWithLock() {
            return workStack.pollFirst();
        }

        public boolean isMarked(final AbstractSqueakObjectWithHash object) {
            return object.isMarkedWith(currentMarkingFlag);
        }

        public void addIfUnmarked(final AbstractSqueakObjectWithHash object) {
            if (object != null) {
                addNonNullIfUnmarked(object);
            }
        }

        public void addIfUnmarked(final Object object) {
            if (object instanceof final AbstractSqueakObjectWithHash o) {
                addNonNullIfUnmarked(o);
            }
        }

        private void addNonNullIfUnmarked(final AbstractSqueakObjectWithHash object) {
            final AbstractSqueakObjectWithHash o = object.resolveForwardingPointer();
            if (o.tryToMarkWith(currentMarkingFlag)) {
                workStack.addFirst(o);
            }
        }

        public void addAllIfUnmarked(final Object[] objects) {
            for (final Object object : objects) {
                addIfUnmarked(object);
            }
        }

        private void tracePointers(final AbstractSqueakObjectWithHash object) {
            object.tracePointers(this);
        }

        /**
         * Unmark all objects remaining in the object graph traversal AND in the argument.
         */
        private void unmarkAll(final ArrayDeque<AbstractSqueakObjectWithHash> objects) {
            for (final AbstractSqueakObjectWithHash object : workStack) {
                object.unmarkWith(currentMarkingFlag);
            }
            for (final AbstractSqueakObjectWithHash object : objects) {
                object.unmarkWith(currentMarkingFlag);
            }
        }
    }

    public enum ObjectGraphOperations {
        ALL_INSTANCES("allInstances"),
        ALL_INSTANCES_OF("allInstancesOf"),
        SOME_INSTANCE_OF("someInstanceOf"),
        NEXT_OBJECT("nextObject"),
        POINTERS_BECOME_ONE_WAY("pointersBecomeOneWay"),
        UNFOLLOW("unfollow"),
        CHECK_EPHEMERONS("checkEphemerons");

        private static final int[] COUNTS = new int[ObjectGraphOperations.values().length];
        private static final long[] MILLIS = new long[ObjectGraphOperations.values().length];

        private final String name;

        ObjectGraphOperations(final String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public void addNanos(final long nanos) {
            final long millis = nanos / 1_000_000;
            MILLIS[ordinal()] += millis;
            COUNTS[ordinal()]++;
            if (LogUtils.OBJECT_GRAPH.isLoggable(Level.FINE)) {
                LogUtils.OBJECT_GRAPH.log(Level.FINE, getName() + " took " + millis + "ms");
            }
        }

        public int getCount() {
            return COUNTS[ordinal()];
        }

        public long getMillis() {
            return MILLIS[ordinal()];
        }
    }

    /**
     * Initialized at run time (see TruffleSqueakFeature), so that a native image uses the number
     * of processors of the machine it runs on, not of the machine it was built on.
     */
    public static final class Workers {
        private static final int COUNT = Math.min(Runtime.getRuntime().availableProcessors(), 4);
        /* Daemon threads: the idle pool must not keep the JVM of an embedder alive. */
        private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(COUNT, r -> {
            final Thread thread = new Thread(r, "TruffleSqueakObjectGraphUtils");
            thread.setDaemon(true);
            return thread;
        });
    }
}
