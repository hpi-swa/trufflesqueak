/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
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
import org.graalvm.collections.MapCursor;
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
    private static final int USABLE_THREAD_COUNT = Math.min(Runtime.getRuntime().availableProcessors(), 4);
    /* Daemon threads: the idle pool must not keep the JVM of an embedder alive. */
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(USABLE_THREAD_COUNT, r -> {
        final Thread thread = new Thread(r, "TruffleSqueakObjectGraphUtils");
        thread.setDaemon(true);
        return thread;
    });

    private final SqueakImageContext image;
    private final boolean trackOperations;

    private final EconomicMap<Object, Object> becomeMap = EconomicMap.create(Equivalence.IDENTITY);

    public ObjectGraphUtils(final SqueakImageContext image) {
        this.image = image;
        this.trackOperations = image.options.printResourceSummary() || LogUtils.OBJECT_GRAPH.isLoggable(Level.FINE);
    }

    public static int getLastSeenObjects() {
        return lastSeenObjects;
    }

    private record CollectGarbageTask(ObjectTracer roots, ArrayDeque<WeakVariablePointersObject> weakObjects,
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
                    if (currentObject instanceof final WeakVariablePointersObject weakObject) {
                        weakObjects.add(weakObject);
                    }
                    tracer.tracePointers(currentObject);
                } while ((currentObject = tracer.getNext()) != null);
            }
        }
    }

    /**
     * Triggered by a Smalltalk garbage collection request. Traces all objects reachable from the
     * roots, which removes forwarding pointers (if an unfollow is needed) and spurious references
     * from the stacks of dead frames (FrameHandling.SCRUB). The trace does not follow weak
     * references, so afterward, a weak slot whose referent is unmarked refers to an object that is
     * not strongly reachable from the Smalltalk roots. Like the OpenSmalltalk VM, such slots are
     * cleared (set to nil) right away, without waiting for the Java GC.
     *
     * @return the number of weak slots that were cleared
     */
    @TruffleBoundary
    public int collectGarbage(final Iterable<? extends AbstractSqueakObjectWithHash> additionalRoots) {
        final long startTime = System.nanoTime();

        final ObjectTracer roots = ObjectTracer.fromRoots(image, true, FrameHandling.SCRUB);
        for (final AbstractSqueakObjectWithHash additionalRoot : additionalRoots) {
            roots.addIfUnmarked(additionalRoot);
        }

        final Runnable[] tasks = new Runnable[USABLE_THREAD_COUNT];
        final List<ArrayDeque<WeakVariablePointersObject>> weakObjectsList = new ArrayList<>(USABLE_THREAD_COUNT);
        for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
            final ArrayDeque<WeakVariablePointersObject> weakObjects = new ArrayDeque<>();
            weakObjectsList.add(weakObjects);
            tasks[i] = new CollectGarbageTask(roots, weakObjects, becomeMap);
        }
        runTasks(tasks);
        postProcessBecomeMap(null);

        int numCleared = 0;
        for (final ArrayDeque<WeakVariablePointersObject> weakObjects : weakObjectsList) {
            for (final WeakVariablePointersObject weakObject : weakObjects) {
                numCleared += weakObject.clearUnmarkedReferents(roots);
            }
        }

        if (trackOperations) {
            ObjectGraphOperations.COLLECT_GARBAGE.addNanos(System.nanoTime() - startTime);
        }
        return numCleared;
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

        final Runnable[] tasks = new Runnable[USABLE_THREAD_COUNT];
        final List<ArrayDeque<AbstractSqueakObjectWithHash>> objectsList = new ArrayList<>(USABLE_THREAD_COUNT);
        final int initialSize = (lastSeenObjects + ADDITIONAL_SPACE) / USABLE_THREAD_COUNT;
        for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
            final ArrayDeque<AbstractSqueakObjectWithHash> objects = new ArrayDeque<>(initialSize);
            objectsList.add(objects);
            tasks[i] = new AllInstancesTask(roots, objects, becomeMap);
        }
        runTasks(tasks);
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

        final Runnable[] tasks = new Runnable[USABLE_THREAD_COUNT];
        final List<ArrayDeque<AbstractSqueakObjectWithHash>> objectsList = new ArrayList<>(USABLE_THREAD_COUNT);
        for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
            final ArrayDeque<AbstractSqueakObjectWithHash> objects = new ArrayDeque<>();
            objectsList.add(objects);
            tasks[i] = new AllInstancesOfTask(targetClass, roots, objects, becomeMap);
        }
        runTasks(tasks);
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
            Object next;
            while ((next = becomeMap.get(to)) != null) {
                to = next; // Appeared earlier in fromPointers, use its target instead.
            }
            if (from != to) {
                /* `from` is not a key and `to` has no successor, so becomeMap stays acyclic. */
                becomeMap.put(from, to);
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
            flattenForwardPointers();
            if (result != null) {
                result = becomeMap.get(result, result);
            }
            /*
             * Also needed on the eager path: forwardTo invalidates assumptions that caches (e.g., of
             * a replaced method) depend on, and the heap traversal does not reach those caches.
             */
            final MapCursor<Object, Object> cursor = becomeMap.getEntries();
            while (cursor.advance()) {
                /* Entries from earlier lazy calls may already forward to `to`; avoid redundant invalidations. */
                if (cursor.getKey() instanceof final AbstractSqueakObjectWithClassAndHash from && cursor.getValue() instanceof final AbstractSqueakObjectWithClassAndHash to &&
                                (from.isNotForwarded() || from.getForwardingPointer() != to)) {
                    from.forwardTo(to);
                }
            }
            if (useForwardingPointers) {
                pointersBecomeOneWayFrames(_ -> {
                }, becomeMap);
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
     * Collapses multi-hop chains ({@code A -> B -> C}) in {@link #becomeMap} so every entry points
     * directly to its terminal target. Chains can arise within a single bulk batch or across
     * consecutive lazy calls before {@link #becomeMap} is cleared by a full heap traversal. Terminates
     * because {@link #pointersBecomeOneWay} keeps {@link #becomeMap} acyclic.
     */
    private void flattenForwardPointers() {
        final MapCursor<Object, Object> cursor = becomeMap.getEntries();
        while (cursor.advance()) {
            Object target = cursor.getValue();
            Object next;
            while ((next = becomeMap.get(target)) != null) {
                target = next;
            }
            cursor.setValue(target);
        }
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
        final Runnable[] tasks = new Runnable[USABLE_THREAD_COUNT];
        for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
            tasks[i] = new BecomeOneWayManyPairsTask(roots, becomeMap);
        }
        runTasks(tasks); // TODO: run these tasks async?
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

    @TruffleBoundary
    private static void pointersBecomeOneWayFrames(final Consumer<Object> tracer, final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        Truffle.getRuntime().iterateFrames((frameInstance) -> {
            final Frame current = frameInstance.getFrame(FrameInstance.FrameAccess.READ_WRITE);
            if (!FrameAccess.isTruffleSqueakFrame(current)) {
                return null; // skip
            }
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
        final Runnable[] tasks = new Runnable[USABLE_THREAD_COUNT];
        final ArrayDeque<EphemeronObject> ephemeronsToBeTraced = new ArrayDeque<>();
        for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
            tasks[i] = new EphemeronsTask(roots, ephemeronsToBeTraced);
        }
        runTasks(tasks);

        // Now, trace the ephemerons until there are only ephemerons whose keys are reachable
        // through ephemerons.
        traceRemainingEphemerons(ephemeronsToBeTraced, roots);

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
        try {
            final Future<?>[] futures = new Future<?>[USABLE_THREAD_COUNT];
            for (int i = 0; i < USABLE_THREAD_COUNT; i++) {
                futures[i] = EXECUTOR.submit(tasks[i]);
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (final ExecutionException | InterruptedException e) {
            throw CompilerDirectives.shouldNotReachHere("runTasks was interrupted", e);
        }
    }

    private void postProcessBecomeMap(final ClassObject classObjectOrNull) {
        image.purgeDuplicateAndUnreachableClassTableEntriesFor(classObjectOrNull, becomeMap);
        becomeMap.clear();
    }

    public static final class ObjectTracer {
        /* Using a stack for DFS traversal when walking Smalltalk objects. */
        private final ArrayDeque<AbstractSqueakObjectWithHash> workStack = new ArrayDeque<>();
        public final SqueakImageContext image;
        private final boolean currentMarkingFlag;
        public final FrameHandling frameHandling;

        private ObjectTracer(final SqueakImageContext image, final boolean markingFlag, final FrameHandling frameHandling) {
            this.image = image;
            this.currentMarkingFlag = markingFlag;
            this.frameHandling = frameHandling;
        }

        /** Return an empty traversal based on this root traversal. */
        public ObjectTracer copyEmpty() {
            return new ObjectTracer(image, currentMarkingFlag, frameHandling);
        }

        /**
         * Return an ObjectTracer initialized with the roots and optionally including objects in the
         * Truffle frames. Flips the global marking flag.
         */
        private static ObjectTracer fromRoots(final SqueakImageContext image, final boolean includeActiveFrames, final FrameHandling frameHandling) {
            final ObjectTracer tracer = new ObjectTracer(image, image.toggleCurrentMarkingFlag(), frameHandling);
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
        CHECK_EPHEMERONS("checkEphemerons"),
        COLLECT_GARBAGE("collectGarbage");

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
}
