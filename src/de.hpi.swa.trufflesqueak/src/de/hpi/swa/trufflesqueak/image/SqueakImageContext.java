/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.image;

import java.lang.foreign.SymbolLookup;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleLanguage.ContextReference;
import com.oracle.truffle.api.TruffleLanguage.ParsingRequest;
import com.oracle.truffle.api.dsl.Bind.DefaultExpression;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.library.Message;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.utilities.CyclicAssumption;

import de.hpi.swa.trufflesqueak.SqueakImage;
import de.hpi.swa.trufflesqueak.SqueakLanguage;
import de.hpi.swa.trufflesqueak.SqueakOptions.SqueakContextOptions;
import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakSyntaxError;
import de.hpi.swa.trufflesqueak.io.SqueakDisplay;
import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithClassAndHash;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject.CompiledCodeHeaderUtils;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.EphemeronObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.ASSOCIATION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.FRACTION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.MESSAGE;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.POINT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.PROCESS_SCHEDULER;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SPECIAL_OBJECT;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation;
import de.hpi.swa.trufflesqueak.nodes.DoItRootNode;
import de.hpi.swa.trufflesqueak.nodes.ExecuteTopLevelContextNode;
import de.hpi.swa.trufflesqueak.nodes.SqueakGuards;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectClassNode;
import de.hpi.swa.trufflesqueak.nodes.interpreter.AbstractInterpreterNode;
import de.hpi.swa.trufflesqueak.nodes.interrupts.CheckForInterruptsState;
import de.hpi.swa.trufflesqueak.nodes.plugins.B2D;
import de.hpi.swa.trufflesqueak.nodes.plugins.BitBlt;
import de.hpi.swa.trufflesqueak.nodes.plugins.FilePlugin;
import de.hpi.swa.trufflesqueak.nodes.plugins.JPEGReader;
import de.hpi.swa.trufflesqueak.nodes.plugins.Zip;
import de.hpi.swa.trufflesqueak.nodes.plugins.network.SqueakSocketContext;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.nodes.process.SignalSemaphoreNodeGen;
import de.hpi.swa.trufflesqueak.shared.SqueakImageLocator;
import de.hpi.swa.trufflesqueak.tools.SqueakMessageInterceptor;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.DebugUtils;
import de.hpi.swa.trufflesqueak.util.DependentAssumptions;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.MethodCacheEntry;
import de.hpi.swa.trufflesqueak.util.MiscUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils;

@DefaultExpression("get($node)")
public final class SqueakImageContext {
    private static final ContextReference<SqueakImageContext> REFERENCE = ContextReference.create(SqueakLanguage.class);
    private static final int SUSPENDED_CONTEXT_STACK_DEPTH = Integer.MIN_VALUE / 2;

    /*
     * Encapsulates the state needed to safely execute without interrupts and stack limits.
     * Note: Use a standard try/finally block in partially evaluated Truffle code to avoid
     * AOT compilation failures caused by try-with-resources desugaring.
     */
    public record SavedExecutionState(SqueakImageContext context, PointersObject activeProcess, boolean interruptsWereActive, int savedContextDepth) implements AutoCloseable {
        @Override
        public void close() {
            context.resumeNormalExecution(this);
        }
    }

    /* Special objects */
    public final ClassObject falseClass = new ClassObject(this);
    public final ClassObject trueClass = new ClassObject(this);
    public final PointersObject schedulerAssociation = new PointersObject();
    public final ClassObject bitmapClass = new ClassObject(this);
    public final ClassObject smallIntegerClass = new ClassObject(this);
    public final ClassObject byteStringClass = new ClassObject(this);
    public final ClassObject arrayClass = new ClassObject(this);
    public final PointersObject smalltalk = new PointersObject();
    public final ClassObject floatClass = new ClassObject(this);
    public final ClassObject methodContextClass = new ClassObject(this);
    @CompilationFinal private ClassObject wideStringClass;
    public final ClassObject pointClass = new ClassObject(this);
    public final ClassObject largePositiveIntegerClass = new ClassObject(this);
    public final ClassObject messageClass = new ClassObject(this);
    public final ClassObject compiledMethodClass = new ClassObject(this);
    public final ClassObject semaphoreClass = new ClassObject(this);
    public final ClassObject characterClass = new ClassObject(this);
    public final NativeObject doesNotUnderstand = new NativeObject();
    public final NativeObject cannotReturn = new NativeObject();
    public final ArrayObject specialSelectors = new ArrayObject();
    public final NativeObject mustBeBooleanSelector = new NativeObject();
    public final ClassObject byteArrayClass = new ClassObject(this);
    public final ClassObject processClass = new ClassObject(this);
    @CompilationFinal private ClassObject doubleByteArrayClass;
    @CompilationFinal private ClassObject wordArrayClass;
    @CompilationFinal private ClassObject doubleWordArrayClass;
    public final NativeObject cannotInterpretSelector = new NativeObject();
    public final ClassObject blockClosureClass = new ClassObject(this);
    @CompilationFinal private ClassObject fullBlockClosureClass;
    public final ClassObject largeNegativeIntegerClass = new ClassObject(this);
    @CompilationFinal private ClassObject externalAddressClass;
    @CompilationFinal private ClassObject externalStructureClass;
    @CompilationFinal private ClassObject externalDataClass;
    @CompilationFinal private ClassObject externalFunctionClass;
    @CompilationFinal private ClassObject externalLibraryClass;
    public final NativeObject aboutToReturnSelector = new NativeObject();
    public final NativeObject runWithInSelector = new NativeObject();
    public final ArrayObject primitiveErrorTable = new ArrayObject();
    @CompilationFinal private ClassObject alienClass;
    @CompilationFinal private ClassObject unsafeAlienClass;

    @CompilationFinal public ClassObject smallFloatClass;
    @CompilationFinal private ClassObject byteSymbolClass;
    @CompilationFinal private ClassObject foreignObjectClass;
    private final CyclicAssumption foreignObjectClassStable = new CyclicAssumption("ForeignObjectClassStable assumption");
    @CompilationFinal private ClassObject linkedListClass;

    public final ArrayObject specialObjectsArray = new ArrayObject();
    public final ClassObject metaClass = new ClassObject(this);
    public final ClassObject nilClass = new ClassObject(this);

    public final CompiledCodeObject dummyMethod = new CompiledCodeObject(
                    /* Object>>#yourself with large frame and without literals */
                    new byte[]{(byte) 139, 0, 1, (byte) 192, (byte) 169, (byte) 142, (byte) 254},
                    CompiledCodeHeaderUtils.makeHeaderWord(true, 0, 0, 0, true, true),
                    ArrayUtils.EMPTY_ARRAY, compiledMethodClass);
    public final VirtualFrame externalSenderFrame = Truffle.getRuntime().createVirtualFrame(FrameAccess.newWith(NilObject.SINGLETON, null, NilObject.SINGLETON), dummyMethod.getFrameDescriptor());

    /* The maximum message arity that supports DNU shortcuts. */
    public static final int MAX_DNU_SHORTCUT_ARITY = 3;

    private Assumption dnuShortcutsAbsent = Truffle.getRuntime().createAssumption("DNU shortcuts");
    private NativeObject[] dnuShortcutSelectors;
    private volatile boolean hasRejectedDNUShortcutMethods;
    private Map<CompiledCodeObject, Boolean> rejectedDNUShortcutMethods;

    /* Method Cache */
    private static final int METHOD_CACHE_SIZE = 2 << 12;
    private static final int METHOD_CACHE_MASK = METHOD_CACHE_SIZE - 1;
    private static final int METHOD_CACHE_REPROBES = 4;
    private int methodCacheRandomish;
    @CompilationFinal(dimensions = 1) private final MethodCacheEntry[] methodCache = new MethodCacheEntry[METHOD_CACHE_SIZE];
    /* Methods with a named primitive, which is looked up again after primitive 89. */
    private final Map<CompiledCodeObject, Boolean> namedPrimitiveMethods = new WeakHashMap<>();
    /* Per selector: the lookup assumption of each class in which the selector was looked up. */
    private final Map<NativeObject, Map<ClassObject, LookupAssumption>> lookupAssumptions = new WeakHashMap<>();
    /* Lookup assumptions for lookups that ended in doesNotUnderstand:, cannotInterpret:, or a DNU shortcut. */
    private final DependentAssumptions fallbackLookupAssumptions = new DependentAssumptions(64);
    private final CyclicAssumption anySelectorLookupStable = new CyclicAssumption("Any selector lookup stable");

    /* Interpreter state */
    private int primFailCode = 0;

    /* System Information */
    public final SqueakImageFlags flags = new SqueakImageFlags();
    private String imagePath;
    public int imageFormat;
    private final TruffleFile homePath;
    @CompilationFinal(dimensions = 1) private byte[] resourcesDirectoryBytes;
    @CompilationFinal(dimensions = 1) private byte[] resourcesPathBytes;
    private final boolean isHeadless;
    public final SqueakContextOptions options;
    private final SqueakSystemAttributes systemAttributes = new SqueakSystemAttributes(this);

    /* System */
    public NativeObject clipboardTextHeadless = asByteString("");
    private boolean currentMarkingFlag;
    public final ObjectGraphUtils objectGraphUtils;
    private ArrayObject hiddenRoots;
    private int numClassTablePages = SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS;
    // first page of classTable is special
    public int classTableIndex = SqueakImageConstants.CLASS_TABLE_PAGE_SIZE;
    @CompilationFinal private SqueakDisplay display;
    public final CheckForInterruptsState interrupt;
    public final long startUpMillis = System.currentTimeMillis();
    public final ReferenceQueue<AbstractSqueakObject> weakPointersQueue = new ReferenceQueue<>();

    /* Truffle */
    @CompilationFinal public SqueakLanguage.Env env;
    private final SqueakLanguage language;
    private final HashMap<Message, NativeObject> interopMessageToSelectorMap = new HashMap<>();

    @CompilationFinal private SqueakImage squeakImage;

    /* Low space handling */
    private static final int LOW_SPACE_NUM_SKIPPED_SENDS = 4;
    private int lowSpaceSkippedSendsCount;

    /* Ephemeron support */
    public boolean containsEphemerons;
    public final ArrayDeque<EphemeronObject> ephemeronsQueue = new ArrayDeque<>();

    /* Context stack depth */
    @CompilationFinal private final int maxContextStackDepth;
    private int currentContextStackDepth;

    @CompilationFinal private ClassObject fractionClass;
    private PointersObject parserSharedInstance;
    private AbstractSqueakObject requestorSharedInstanceOrNil;
    @CompilationFinal private PointersObject scheduler;
    @CompilationFinal private Object smalltalkScope;

    /* Plugins (fields sorted alphabetically) */
    public final B2D b2d = new B2D(this);
    public final BitBlt bitblt = new BitBlt(this);
    public final FilePlugin.DirectoryListing directoryListing = new FilePlugin.DirectoryListing();
    public String[] dropPluginFileList = ArrayUtils.EMPTY_STRINGS_ARRAY;
    public final ArrayList<Object> interpreterProxyObjects = new ArrayList<>();
    public final JPEGReader jpegReader = new JPEGReader();
    public final Map<String, SymbolLookup> loadedLibraries = new HashMap<>();
    @CompilationFinal(dimensions = 1) private final byte[] sessionId = new byte[4];
    public final SqueakSocketContext squeakSocketContext = new SqueakSocketContext();
    public boolean stdinAtEnd;
    public final Zip zip = new Zip();

    public SqueakImageContext(final SqueakLanguage squeakLanguage, final SqueakLanguage.Env environment) {
        language = squeakLanguage;
        options = SqueakContextOptions.create(environment.getOptions());
        isHeadless = options.isHeadless();
        maxContextStackDepth = options.maxContextStackDepth();
        patch(environment);
        interrupt = new CheckForInterruptsState(this);
        objectGraphUtils = new ObjectGraphUtils(this);
        SqueakMessageInterceptor.enableIfRequested(environment);
        final String truffleLanguageHome = language.getTruffleLanguageHome();
        if (truffleLanguageHome != null) {
            homePath = env.getInternalTruffleFile(truffleLanguageHome);
        } else { /* Fall back to image directory if language home is not set. */
            homePath = env.getInternalTruffleFile(options.imagePath()).getParent();
        }
        assert homePath != null && homePath.exists() : "Home directory does not exist: " + homePath;
        initializeMethodCache();

        ArrayUtils.fillRandomly(sessionId);
        DebugUtils.registerContext(this);
    }

    public static SqueakImageContext get(final Node node) {
        return REFERENCE.get(node);
    }

    public static SqueakImageContext getSlow() {
        CompilerAsserts.neverPartOfCompilation();
        return get(null);
    }

    public void ensureLoaded() {
        if (squeakImage == null) {
            // Load image.
            SqueakImageReader.load(this);
            if (options.disableStartup()) {
                LogUtils.IMAGE.info("Skipping startup routine...");
                return;
            }

            final String prepareHeadlessImageScript = """
                            "Remove active context."
                            Processor activeProcess instVarNamed: #suspendedContext put: nil.

                            "Avoid interactive windows and instead exit on errors."
                            %s ifFalse: [ ToolSet default: CommandLineToolSet ].

                            "Start up image (see SmalltalkImage>>#snapshot:andQuit:withExitCode:embedded:)."
                            Smalltalk
                                clearExternalObjects;
                                processStartUpList: true;
                                setPlatformPreferences;
                                recordStartupStamp.

                            "Set author information."
                            Utilities
                                authorName: 'TruffleSqueak';
                                setAuthorInitials: 'TS'.
                            """.formatted(Boolean.toString(options.isTesting()));
            try {
                evaluate(prepareHeadlessImageScript);
            } catch (final Exception e) {
                LogUtils.IMAGE.log(Level.WARNING, "startUpList failed", e);
            } finally {
                interrupt.clear();
            }
        }
    }

    public SqueakImage getSqueakImage() {
        if (squeakImage == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            squeakImage = new SqueakImage(this);
        }
        return squeakImage;
    }

    /**
     * Suspends normal execution constraints by deactivating the interrupt handler
     * and bypassing context stack depth limits.
     *
     * This method prepares the environment for safe execution of internal VM routines
     * or external Interop calls. In these scenarios, normal Smalltalk semantics
     * (such as process switching or flushing the Truffle execution stack) must be suppressed
     * to prevent disrupting the host execution flow.
     *
     * @return a {@link SavedExecutionState} that must be closed to restore the original state.
     * <p>
     * <b>Usage Note:</b> While this implements {@link AutoCloseable}, it must be used
     * with a traditional {@code try/finally} block inside Truffle compiled code paths.
     * Using {@code try-with-resources} generates {@code Throwable.addSuppressed()}
     * bytecode, which violates GraalVM Native Image compilation blocklists during
     * partial evaluation. In standard Java code or behind a {@code @TruffleBoundary},
     * {@code try-with-resources} is safe to use.
     */
    public SavedExecutionState suspendNormalExecution() {
        final PointersObject activeProcess = getActiveProcessSlow();
        final boolean wasActive = interrupt.deactivate();
        final int savedDepth = currentContextStackDepth;
        currentContextStackDepth = SUSPENDED_CONTEXT_STACK_DEPTH;
        return new SavedExecutionState(this, activeProcess, wasActive, savedDepth);
    }

    private void resumeNormalExecution(final SavedExecutionState state) {
        setActiveProcessSlow(state.activeProcess());
        currentContextStackDepth = state.savedContextDepth();
        interrupt.reactivate(state.interruptsWereActive());
    }

    @TruffleBoundary
    public Object evaluate(final String sourceCode) {
        return getDoItContextNode(sourceCode).getCallTarget().call();
    }

    @TruffleBoundary
    public Object evaluateUninterruptably(final String sourceCode) {
        final var state = suspendNormalExecution();
        try {
            return evaluate(sourceCode);
        } finally {
            state.close();
        }
    }

    @TruffleBoundary
    public Object lookup(final String member) {
        return smalltalk.send(this, "at:ifAbsent:", asByteSymbol(member), NilObject.SINGLETON);
    }

    public boolean patch(final SqueakLanguage.Env newEnv) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        env = newEnv;
        stdinAtEnd = false; // the new environment has its own input stream
        return true;
    }

    @TruffleBoundary
    public ExecuteTopLevelContextNode getActiveContextNode() {
        final PointersObject activeProcess = getActiveProcessSlow();
        final ContextObject activeContext = (ContextObject) activeProcess.instVarAt0Slow(PROCESS.SUSPENDED_CONTEXT);
        activeProcess.instVarAtPut0Slow(PROCESS.SUSPENDED_CONTEXT, NilObject.SINGLETON);
        return ExecuteTopLevelContextNode.create(this, getLanguage(), activeContext, true);
    }

    @TruffleBoundary
    public DoItRootNode getDoItContextNode(final ParsingRequest request) {
        final Source source = request.getSource();

        final String argsPrefix;
        if (request.getArgumentNames().isEmpty()) {
            argsPrefix = "";
        } else {
            argsPrefix = " :" + String.join(" :", request.getArgumentNames()) + " |";
        }

        final String blockBody;
        if (isFileInFormat(source)) {
            blockBody = "(FileStream readOnlyFileNamed: '" + source.getPath() + "') fileIn. true";
        } else {
            blockBody = source.getCharacters().toString();
        }

        final String sourceCode = "[" + argsPrefix + " [ " + blockBody + " ] on: Error do: [ :e | Interop throwException: e ]]";
        return DoItRootNode.create(this, language, (BlockClosureObject) evaluateUninterruptably(sourceCode));
    }

    private static boolean isFileInFormat(final Source source) {
        final CharSequence firstLine = source.getCharacters(1);
        /* First line must end with an `!`. */
        return !firstLine.isEmpty() && firstLine.charAt(firstLine.length() - 1) == '!';
    }

    @TruffleBoundary
    private ExecuteTopLevelContextNode getDoItContextNode(final String source) {
        /*
         * (Parser new parse: '1 + 2 * 3' class: UndefinedObject noPattern: true notifying: nil
         * ifFail: [^nil]) generate
         */

        if (parserSharedInstance == null) {
            parserSharedInstance = (PointersObject) ((ClassObject) lookup("Parser")).send(this, "new");
            final Object polyglotRequestorClassOrNil = lookup("PolyglotRequestor");
            if (polyglotRequestorClassOrNil instanceof final ClassObject polyglotRequestorClass) {
                requestorSharedInstanceOrNil = (AbstractSqueakObject) polyglotRequestorClass.send(this, "default");
            } else {
                requestorSharedInstanceOrNil = NilObject.SINGLETON;
            }
        }

        // Parser input uses character codes, not UTF-8 bytes.
        final NativeObject smalltalkSource = NativeObject.needsWideString(source) ? asWideString(source) : asByteString(source.getBytes(StandardCharsets.ISO_8859_1));
        if (requestorSharedInstanceOrNil != NilObject.SINGLETON) {
            ((AbstractSqueakObjectWithClassAndHash) requestorSharedInstanceOrNil).send(this, "currentSource:", smalltalkSource);
        }
        final PointersObject methodNode;
        try {
            methodNode = (PointersObject) parserSharedInstance.send(this, "parse:class:noPattern:notifying:ifFail:",
                            smalltalkSource, nilClass, BooleanObject.TRUE, requestorSharedInstanceOrNil, new BlockClosureObject(true, 0));
        } catch (final ProcessSwitch e) {
            /*
             * A ProcessSwitch exception is thrown in case of a syntax error to open the
             * corresponding window (images without a PolyglotRequestor report syntax errors this
             * way). Report it as a guest parse error, so that it is clear why code execution failed
             * (e.g. when requested through the Polyglot API).
             */
            throw new SqueakSyntaxError("Syntax error (details are not available without a PolyglotRequestor)", 1, source);
        }
        final CompiledCodeObject doItMethod = (CompiledCodeObject) methodNode.send(this, "generate");

        final ContextObject doItContext = new ContextObject(doItMethod.getSqueakContextSize());
        // Code object must be set before any other field in a new Context to ensure the Truffle frame
        // descriptor and initial frame state are allocated.
        doItContext.setCodeObject(doItMethod);
        doItContext.setReceiver(NilObject.SINGLETON);
        doItContext.setInstructionPointer(0);
        doItContext.setStackPointer(doItMethod.getNumTemps());
        doItContext.setSenderUnsafe(NilObject.SINGLETON);
        return ExecuteTopLevelContextNode.create(this, getLanguage(), doItContext, false);
    }

    /*
     * CONTEXT STACK DEPTH MANAGEMENT
     */

    public boolean enteringContextExceedsDepth() {
        return ++currentContextStackDepth > maxContextStackDepth;
    }

    public void exitingContext() {
        --currentContextStackDepth;
    }

    public void resetContextStackDepth() {
        currentContextStackDepth = 0;
    }

    /*
     * ACCESSING
     */

    public SqueakLanguage getLanguage() {
        return language;
    }

    public boolean toggleCurrentMarkingFlag() {
        return currentMarkingFlag = !currentMarkingFlag;
    }

    /* SpurMemoryManager>>#setHiddenRootsObj: */
    public void setHiddenRoots(final ArrayObject theHiddenRoots) {
        assert theHiddenRoots.isObjectType();
        hiddenRoots = theHiddenRoots;
        // This assertion is checked with the initial value of numClassTablePages.
        assert isTesting() || validClassTableRootPages();

        // Set numClassTablePages to the number of used pages.
        // Set classTableIndex to the first unused slot in the class table after the first page.
        classTableIndex = 0;
        for (int i = 1; i < SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS; i++) {
            if (hiddenRoots.getObject(i) instanceof final ArrayObject page) {
                // Search for the first unused slot if we have not yet found one.
                if (classTableIndex == 0) {
                    for (int j = 0; j < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; j++) {
                        final Object entry = page.getObject(j);
                        if (entry == NilObject.SINGLETON) {
                            classTableIndex = SqueakImageConstants.classTableIndexFor(i, j);
                            break;
                        }
                    }
                }
            } else {
                // Found nil page -- end of table.
                assert hiddenRoots.getObject(i) == NilObject.SINGLETON;
                if (classTableIndex == 0) {
                    // SpurMemoryManager>>#setHiddenRootsObj: sets this to first entry of previous
                    // page and then asserts that that entry must be nil, which is will always fail.
                    // Here, we set it to the first entry of the first unallocated page.
                    classTableIndex = SqueakImageConstants.classTableIndexFor(i, 0);
                }
                numClassTablePages = i;
                assert lookupClassIndex(classTableIndex) == NilObject.SINGLETON;
                return;
            }
        }

        // We get here when all pages of the class table are allocated.
        if (classTableIndex == 0) {
            // No unused slots; set it to the start of the second page.
            // Assertion below will always fail in this case.
            classTableIndex = SqueakImageConstants.classTableIndexFor(1, 0);
        }
        assert lookupClassIndex(classTableIndex) == NilObject.SINGLETON;
    }

    /* SpurMemoryManager>>#validClassTableRootPages */
    public boolean validClassTableRootPages() {
        final Object[] hiddenRootsObjects = hiddenRoots.getObjectStorage();
        if (hiddenRootsObjects.length != SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS + SqueakImageConstants.HIDDEN_ROOT_SLOTS) {
            LogUtils.DEBUG.warning(
                            "hiddenRootsObjects size out of bounds: " + hiddenRootsObjects.length + " != " + (SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS + SqueakImageConstants.HIDDEN_ROOT_SLOTS));
            return false;
        }
        // "is it in range?"
        if (!(numClassTablePages > 1 && numClassTablePages <= SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS)) {
            LogUtils.DEBUG.warning("numClassTablePages out of bounds: " + numClassTablePages + " not within 2 to " + SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS);
            return false;
        }
        // "are all pages the right size?"
        for (int i = 0; i < numClassTablePages; i++) {
            final Object classPageOrNil = hiddenRootsObjects[i];
            if (classPageOrNil instanceof final ArrayObject classPage) {
                final int numSlots = classPage.isEmptyType() ? classPage.getEmptyLength() : classPage.getObjectLength();
                if (numSlots != SqueakImageConstants.CLASS_TABLE_PAGE_SIZE) {
                    LogUtils.DEBUG.warning("numSlots wrong size: " + numSlots + " != " + SqueakImageConstants.CLASS_TABLE_PAGE_SIZE);
                    return false;
                }
            } else if (classPageOrNil != NilObject.SINGLETON) {
                // We are expecting either an Array or nil as page entries.
                LogUtils.DEBUG.warning("internal classPageOrNil not nil: " + classPageOrNil);
                return false;
            }
        }
        // are all entries beyond numClassTablePages nil?
        for (int i = numClassTablePages; i < SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS; i++) {
            final Object classPageOrNil = hiddenRootsObjects[i];
            if (classPageOrNil != NilObject.SINGLETON) {
                LogUtils.DEBUG.warning("trailing classPageOrNil not nil: " + classPageOrNil);
                return false;
            }
        }
        return true;
    }

    public ArrayObject getHiddenRoots() {
        return hiddenRoots;
    }

    /* SpurMemoryManager>>#enterIntoClassTable: */
    @TruffleBoundary
    public void enterIntoClassTable(final ClassObject clazz) {
        assert clazz.assertNotForwarded();
        int majorIndex = SqueakImageConstants.majorClassIndexOf(classTableIndex);
        final int initialMajorIndex = majorIndex;
        assert initialMajorIndex > 0 : "classTableIndex should never index the first page; it's reserved for known classes";
        int minorIndex = SqueakImageConstants.minorClassIndexOf(classTableIndex);
        while (true) {
            // Allocate new page if necessary.
            if (hiddenRoots.getObject(majorIndex) == NilObject.SINGLETON) {
                hiddenRoots.setObject(majorIndex, newClassTablePage());
                ++numClassTablePages;
                minorIndex = 0;
            }
            final ArrayObject page = (ArrayObject) hiddenRoots.getObject(majorIndex);
            for (int i = minorIndex; i < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; i++) {
                final Object entry = page.getObject(i);
                if (entry == NilObject.SINGLETON) {
                    classTableIndex = SqueakImageConstants.classTableIndexFor(majorIndex, i);
                    assert classTableIndex >= 1 << SqueakImageConstants.CLASS_TABLE_MAJOR_INDEX_SHIFT : "classTableIndex must never index the first page, which is reserved for classes known to the VM";
                    page.setObject(i, clazz);
                    clazz.setSqueakHash(classTableIndex);
                    assert lookupClassIndex(classTableIndex) == clazz;
                    return;
                }
            }
            // OSVM wraps majorIndex incorrectly and will allocate pages beyond the number allowed.
            if (++majorIndex >= SqueakImageConstants.CLASS_TABLE_ROOT_SLOTS) {
                majorIndex = 1;
            }
            // OSVM is missing the following line and will miss free slots on subsequent pages.
            minorIndex = 0;
            assert majorIndex != initialMajorIndex : "wrapped; table full";
        }
    }

    private ArrayObject newClassTablePage() {
        return asArrayOfObjects(ArrayUtils.withAll(SqueakImageConstants.CLASS_TABLE_PAGE_SIZE, NilObject.SINGLETON));
    }

    private Object lookupClassIndex(final int classIndex) {
        final long majorIndex = SqueakImageConstants.majorClassIndexOf(classIndex);
        final Object classTablePageOrNil = hiddenRoots.getObject(majorIndex);
        if (classTablePageOrNil instanceof final ArrayObject classTablePage) {
            final long minorIndex = SqueakImageConstants.minorClassIndexOf(classIndex);
            return classTablePage.getObject(minorIndex);
        } else {
            assert classTablePageOrNil == NilObject.SINGLETON;
            return NilObject.SINGLETON;
        }
    }

    /* SpurMemoryManager>>#purgeDuplicateClassTableEntriesFor: */
    public void purgeDuplicateAndUnreachableClassTableEntriesFor(final ClassObject clazz, final UnmodifiableEconomicMap<Object, Object> becomeMap) {
        final int expectedIndex = clazz != null ? clazz.getSqueakHashInt() : -1;
        // Must search all pages, but classTableIndex cannot be in page zero.
        for (int majorIndex = 0; majorIndex < numClassTablePages; majorIndex++) {
            // Guaranteed to be non-nil.
            final ArrayObject page = (ArrayObject) hiddenRoots.getObject(majorIndex);
            if (page.isObjectType()) {
                for (int minorIndex = 0; minorIndex < SqueakImageConstants.CLASS_TABLE_PAGE_SIZE; minorIndex++) {
                    Object entry = page.getObject(minorIndex);
                    if (entry instanceof final ClassObject classObject && !classObject.isNotForwarded()) {
                        entry = classObject.getForwardingPointer();
                        page.setObject(minorIndex, entry);
                    }
                    final int currentClassTableIndex = SqueakImageConstants.classTableIndexFor(majorIndex, minorIndex);
                    final boolean isDuplicate = entry == clazz && currentClassTableIndex != expectedIndex && currentClassTableIndex > SqueakImageConstants.LAST_CLASS_INDEX_PUN;
                    if (isDuplicate || isUnreachable(entry)) {
                        page.setObject(minorIndex, NilObject.SINGLETON);
                        if (currentClassTableIndex < classTableIndex) {
                            // Guaranteed not in page 0 since classes there can't be deleted.
                            classTableIndex = currentClassTableIndex;
                        }
                    } else if (entry instanceof final ClassObject classObject && !becomeMap.isEmpty()) {
                        classObject.pointersBecomeOneWay(becomeMap);
                    }
                }
            } else {
                assert page.isEmptyType() && page.getEmptyLength() == SqueakImageConstants.CLASS_TABLE_PAGE_SIZE;
            }
        }
        assert classTableIndex >= SqueakImageConstants.CLASS_TABLE_PAGE_SIZE : "classTableIndex must never index the first page, which is reserved for classes known to the VM";
    }

    private boolean isUnreachable(final Object object) {
        if (object instanceof final ClassObject classObject) {
            /*
             * Class is unreachable if it was not yet marked with the current marking flag by the
             * last object graph traversal.
             */
            return classObject.tryToMarkWith(currentMarkingFlag);
        } else {
            assert object == NilObject.SINGLETON;
            return false;
        }
    }

    /**
     * A lookup assumption together with the lookup result (and, for failed lookups, called
     * methods) it stands for.
     */
    private abstract static class LookupAssumption {
        final Assumption assumption;

        LookupAssumption(final Assumption assumption) {
            this.assumption = assumption;
        }

        abstract boolean isFor(Object result);

        abstract Object getLookupResult();
    }

    private static final class PositiveLookupAssumption extends LookupAssumption {
        private final WeakReference<Object> lookupResult;

        PositiveLookupAssumption(final Assumption assumption, final Object lookupResult) {
            super(assumption);
            assert lookupResult != null;
            this.lookupResult = new WeakReference<>(lookupResult);
        }

        @Override
        boolean isFor(final Object result) {
            return result != null && lookupResult.get() == result;
        }

        @Override
        Object getLookupResult() {
            return lookupResult.get();
        }
    }

    private static final class NegativeLookupAssumption extends LookupAssumption {
        /** The Message fallback method called, or {@code null} if only lookups hold this so far. */
        private WeakReference<CompiledCodeObject> calledMethod;
        /** Per-arity (0..MAX_DNU_SHORTCUT_ARITY) DNU shortcut methods called, lazily allocated. */
        private WeakReference<CompiledCodeObject>[] shortcutMethods;

        NegativeLookupAssumption(final Assumption assumption, final CompiledCodeObject calledMethod, final boolean isShortcut) {
            super(assumption);
            if (calledMethod != null) {
                setMethod(calledMethod, isShortcut);
            }
        }

        @Override
        boolean isFor(final Object result) {
            return result == null;
        }

        @Override
        Object getLookupResult() {
            return null;
        }

        private static int shortcutArity(final CompiledCodeObject method) {
            final int arity = method.getNumArgs() - 1;
            assert 0 <= arity && arity <= MAX_DNU_SHORTCUT_ARITY : "Unexpected shortcut argument count: " + method.getNumArgs();
            return arity;
        }

        @SuppressWarnings("unchecked")
        private static WeakReference<CompiledCodeObject>[] createShortcutMethodsArray() {
            return (WeakReference<CompiledCodeObject>[]) new WeakReference<?>[MAX_DNU_SHORTCUT_ARITY + 1];
        }

        boolean hasMethod(final CompiledCodeObject method, final boolean isShortcut) {
            if (isShortcut) {
                return shortcutMethods != null && shortcutMethods[shortcutArity(method)] != null;
            } else {
                return calledMethod != null;
            }
        }

        boolean isMethod(final CompiledCodeObject method, final boolean isShortcut) {
            final WeakReference<CompiledCodeObject> ref;
            if (isShortcut) {
                ref = shortcutMethods != null ? shortcutMethods[shortcutArity(method)] : null;
            } else {
                ref = calledMethod;
            }
            return ref != null && ref.get() == method;
        }

        void setMethod(final CompiledCodeObject method, final boolean isShortcut) {
            assert !hasMethod(method, isShortcut);
            method.addDependentLookupAssumption(assumption);
            if (isShortcut) {
                if (shortcutMethods == null) {
                    shortcutMethods = createShortcutMethodsArray();
                }
                shortcutMethods[shortcutArity(method)] = new WeakReference<>(method);
            } else {
                calledMethod = new WeakReference<>(method);
            }
        }
    }

    /**
     * Returns the single assumption for the result of looking up {@code selector} in
     * {@code startClass}. It is invalidated when
     * <ul>
     * <li>the superclass or the method dictionary of a class changes that the lookup went
     * through,</li>
     * <li>the call target of the method changes that was found (or of {@code fallbackMethod}),
     * or</li>
     * <li>the image flushes its caches for the selector (primitive 119, which it does after
     * adding, replacing, or removing a method) and the lookup now has a different result.</li>
     * </ul>
     * Send sites check this one assumption instead of one per class and method, which matters in
     * the interpreter. A flush of a selector only affects the classes whose lookup result changed.
     *
     * @param lookupResult the result of the lookup ({@code null} if not found)
     * @param fallbackMethod the method that is called if the lookup did not find a method
     *            ({@code doesNotUnderstand:}, {@code cannotInterpret:}, or a DNU shortcut), or
     *            {@code null} if the caller only looks up or the lookup found an object used as
     *            method
     */
    @TruffleBoundary
    public Assumption getLookupAssumption(final ClassObject startClass, final NativeObject selector, final Object lookupResult, final CompiledCodeObject fallbackMethod) {
        return getLookupAssumption(startClass, selector, lookupResult, fallbackMethod, false);
    }

    @TruffleBoundary
    public Assumption getLookupAssumption(final ClassObject startClass, final NativeObject selector, final Object lookupResult, final CompiledCodeObject fallbackMethod,
                    final boolean isShortcut) {
        assert !isShortcut || (lookupResult == null && fallbackMethod != null);
        assert lookupResult == null || fallbackMethod == null;
        synchronized (lookupAssumptions) {
            final Map<ClassObject, LookupAssumption> assumptionsOfSelector = lookupAssumptions.computeIfAbsent(selector, _ -> new WeakHashMap<>());
            final LookupAssumption existing = assumptionsOfSelector.get(startClass);
            if (existing != null) {
                /*
                 * Reuse the assumption unless it stands for calling another method (for
                 * example, the class of an object used as method changed): send sites that
                 * hold it would keep calling that method.
                 */
                if (existing.assumption.isValid() && existing.isFor(lookupResult)) {
                    if (lookupResult != null || fallbackMethod == null) {
                        return existing.assumption;
                    }
                    final NegativeLookupAssumption neg = (NegativeLookupAssumption) existing;
                    if (neg.isMethod(fallbackMethod, isShortcut)) {
                        return existing.assumption;
                    } else if (!neg.hasMethod(fallbackMethod, isShortcut)) {
                        /*
                         * Either only lookups hold the assumption of this failed lookup so far,
                         * or it holds a Message fallback (e.g., super send) and per-arity DNU
                         * shortcuts in separate slots. Another fallback method in the same slot
                         * means that the first one is outdated, and the assumption is invalidated
                         * below.
                         */
                        neg.setMethod(fallbackMethod, isShortcut);
                        return existing.assumption;
                    }
                }
                existing.assumption.invalidate("outdated method lookup");
            }
            final Assumption assumption = Truffle.getRuntime().createAssumption("Method lookup stable");
            /* The lookup went through all classes up to the one that defines the method found. */
            registerWithClasses(assumption, startClass, lookupResult instanceof final CompiledCodeObject method ? method.getMethodClassSlow() : null);
            if (lookupResult instanceof final CompiledCodeObject method) {
                method.addDependentLookupAssumption(assumption);
                assumptionsOfSelector.put(startClass, new PositiveLookupAssumption(assumption, method));
            } else if (lookupResult == null) {
                /* Which fallback method is called depends on the lookups of the fallback selectors. */
                fallbackLookupAssumptions.add(assumption);
                assumptionsOfSelector.put(startClass, new NegativeLookupAssumption(assumption, fallbackMethod, isShortcut));
            } else {
                assumptionsOfSelector.put(startClass, new PositiveLookupAssumption(assumption, lookupResult));
            }
            return assumption;
        }
    }

    /**
     * Removing a method only flushes its selector (primitive 119), the method itself is not
     * flushed (primitive 116). If the method that a lookup used to find is no longer installed in
     * its class, release everything that is still bound to it: send sites can then replace its
     * target instead of keeping a target that no lookup returns anymore.
     */
    private static void releaseIfRemoved(final NativeObject selector, final Object oldLookupResult) {
        if (oldLookupResult instanceof final CompiledCodeObject oldMethod) {
            final ClassObject methodClass = oldMethod.getMethodClassOrNullSlow();
            if (methodClass == null || !methodClass.isNotForwarded() || methodClass.lookupInMethodDictSlow(selector) != oldMethod) {
                oldMethod.invalidateCallTargetStable("method removed");
            }
        }
    }

    /** Registers the assumption with the classes from {@code startClass} up to {@code lastClass}. */
    private static void registerWithClasses(final Assumption assumption, final ClassObject startClass, final ClassObject lastClass) {
        ClassObject currentClass = startClass;
        while (currentClass != null) {
            currentClass.addDependentLookupAssumption(assumption);
            if (currentClass == lastClass) {
                break;
            }
            currentClass = currentClass.getSuperclassOrNull();
        }
    }

    /** Returns the lookup assumption for a cache that only looks up and does not call. */
    public Assumption getLookupAssumption(final ClassObject startClass, final NativeObject selector, final Object lookupResult) {
        return getLookupAssumption(startClass, selector, lookupResult, null);
    }

    /**
     * Returns the assumption that no selector was flushed, for the few caches that do not know
     * their selector (see {@link #getLookupAssumption}).
     */
    public Assumption getAnySelectorLookupStable() {
        return anySelectorLookupStable.getAssumption();
    }

    /**
     * Flushes the caches for a selector (primitive 119). Only lookups with a different result are
     * invalidated, so that the many send sites of a selector whose classes are not affected by a
     * changed method keep their caches (and their compiled code).
     */
    @TruffleBoundary
    public void flushCachesForSelector(final NativeObject selector) {
        synchronized (lookupAssumptions) {
            final Map<ClassObject, LookupAssumption> assumptionsOfSelector = lookupAssumptions.get(selector);
            if (assumptionsOfSelector != null) {
                final Iterator<Map.Entry<ClassObject, LookupAssumption>> iterator = assumptionsOfSelector.entrySet().iterator();
                while (iterator.hasNext()) {
                    final Map.Entry<ClassObject, LookupAssumption> entry = iterator.next();
                    final ClassObject startClass = entry.getKey();
                    final LookupAssumption lookupAssumption = entry.getValue();
                    if (!lookupAssumption.assumption.isValid()) {
                        iterator.remove();
                    } else if (startClass == null || !startClass.isNotForwarded() || !lookupAssumption.isFor(startClass.lookupInMethodDictSlow(selector))) {
                        lookupAssumption.assumption.invalidate("primitive 119");
                        iterator.remove();
                        releaseIfRemoved(selector, lookupAssumption.getLookupResult());
                    }
                }
            }
            if (isFallbackSelector(selector)) {
                invalidateFallbackLookupAssumptions("primitive 119 for a fallback selector");
            }
        }
        anySelectorLookupStable.invalidate("primitive 119");
        flushMethodCacheForSelector(selector);
    }

    private boolean isFallbackSelector(final NativeObject selector) {
        return selector == doesNotUnderstand || selector == cannotInterpretSelector || isDNUShortcutSelector(selector);
    }

    /*
     * DNU SHORTCUTS
     */

    public NativeObject getDNUShortcutSelector(final int arity) {
        CompilerAsserts.neverPartOfCompilation();
        final NativeObject[] selectors = dnuShortcutSelectors;
        if (selectors != null && 0 <= arity && arity < selectors.length) {
            return selectors[arity];
        }
        return null;
    }

    public boolean hasDNUShortcuts() {
        CompilerAsserts.neverPartOfCompilation();
        assert (dnuShortcutSelectors == null) == dnuShortcutsAbsent.isValid() : "DNU shortcuts assumption out of sync";
        return dnuShortcutSelectors != null;
    }

    public Assumption getDNUShortcutsAbsent() {
        return dnuShortcutsAbsent;
    }

    @TruffleBoundary
    public void setDNUShortcutSelectors(final NativeObject[] newSelectors) {
        assert newSelectors == null || newSelectors.length <= MAX_DNU_SHORTCUT_ARITY + 1;
        final NativeObject[] normalized = normalizeDNUShortcutSelectors(newSelectors);
        if (sameDNUShortcutSelectors(dnuShortcutSelectors, normalized)) {
            return;
        }
        if (normalized != null) {
            // Invalidate the fast-path assumption if it's currently valid.
            if (dnuShortcutsAbsent.isValid()) {
                dnuShortcutsAbsent.invalidate("DNU shortcuts set");
            }
            dnuShortcutSelectors = normalized;
        } else {
            dnuShortcutSelectors = null;
            // Recreate the assumption so new send sites can use the fast path again.
            if (!dnuShortcutsAbsent.isValid()) {
                dnuShortcutsAbsent = Truffle.getRuntime().createAssumption("DNU shortcuts");
            }
        }
        // Failed lookups resolve differently now: drop their send site caches and cache entries.
        invalidateFallbackLookupAssumptions("DNU shortcut selectors changed");
        flushMethodCache();
    }

    private static NativeObject[] normalizeDNUShortcutSelectors(final NativeObject[] selectors) {
        if (selectors == null) {
            return null;
        }
        int newLength = selectors.length;
        while (newLength > 0 && selectors[newLength - 1] == null) {
            newLength--;
        }
        return newLength == 0 ? null : Arrays.copyOf(selectors, newLength);
    }

    private static boolean sameDNUShortcutSelectors(final NativeObject[] a, final NativeObject[] b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    @TruffleBoundary
    private void invalidateFallbackLookupAssumptions(final String reason) {
        synchronized (lookupAssumptions) {
            fallbackLookupAssumptions.invalidateAll(reason);
            if (rejectedDNUShortcutMethods != null) {
                rejectedDNUShortcutMethods.clear();
                hasRejectedDNUShortcutMethods = false;
            }
        }
    }

    public void recordRejectedDNUShortcutMethod(final CompiledCodeObject method) {
        CompilerAsserts.neverPartOfCompilation();
        synchronized (lookupAssumptions) {
            if (rejectedDNUShortcutMethods == null) {
                rejectedDNUShortcutMethods = new WeakHashMap<>();
            }
            rejectedDNUShortcutMethods.put(method, Boolean.TRUE);
            hasRejectedDNUShortcutMethods = true;
        }
    }

    @TruffleBoundary
    private boolean invalidateIfRejectedDNUShortcutMethod(final CompiledCodeObject method) {
        synchronized (lookupAssumptions) {
            if (rejectedDNUShortcutMethods != null && rejectedDNUShortcutMethods.containsKey(method)) {
                invalidateFallbackLookupAssumptions("primitive 116 for a rejected DNU shortcut");
                return true;
            }
            return false;
        }
    }

    private boolean isDNUShortcutSelector(final NativeObject selector) {
        if (hasDNUShortcuts()) {
            for (final NativeObject shortcutSelector : dnuShortcutSelectors) {
                if (selector == shortcutSelector) {
                    return true;
                }
            }
        }
        return false;
    }

    public TruffleFile getHomePath() {
        return homePath;
    }

    public TruffleFile getLibraryPath() {
        final TruffleFile libraryPath = getHomePath().resolve("lib");
        assert libraryPath.exists() : "Library path not found";
        return libraryPath;
    }

    public NativeObject getResourcesDirectory() {
        ensureResourcesDirectoryAndPathInitialized();
        return NativeObject.newNativeBytes(byteStringClass, resourcesDirectoryBytes.clone());
    }

    public NativeObject getResourcesPath() {
        ensureResourcesDirectoryAndPathInitialized();
        return NativeObject.newNativeBytes(byteStringClass, resourcesPathBytes.clone());
    }

    private void ensureResourcesDirectoryAndPathInitialized() {
        if (resourcesDirectoryBytes == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            final TruffleFile path;
            if (getLanguage().getTruffleLanguageHome() != null) {
                path = getHomePath().resolve("resources");
            } else { /* Fallback to image directory. */
                path = env.getInternalTruffleFile(getImagePath()).getParent();
                if (path == null) {
                    throw SqueakException.create("`parent` should not be `null`.");
                }
            }
            resourcesDirectoryBytes = MiscUtils.stringToBytes(path.getAbsoluteFile().getPath());
            resourcesPathBytes = MiscUtils.stringToBytes(path.getAbsoluteFile().getPath() + env.getFileNameSeparator());
        }
    }

    public ClassObject getByteSymbolClass() {
        return byteSymbolClass;
    }

    public void setByteSymbolClass(final ClassObject classObject) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        assert byteSymbolClass == null;
        byteSymbolClass = classObject;
    }

    public static void initializeBeforeLoadingImage() {
        SlotLocation.initialize();
    }

    public ClassObject getWideStringClass() {
        assert wideStringClass != null;
        return wideStringClass;
    }

    public ClassObject initializeWideStringClass() {
        assert wideStringClass == null;
        return wideStringClass = new ClassObject(this);
    }

    public ClassObject getDoubleByteArrayClass() {
        assert doubleByteArrayClass != null;
        return doubleByteArrayClass;
    }

    public ClassObject initializeDoubleByteArrayClass() {
        assert doubleByteArrayClass == null;
        return doubleByteArrayClass = new ClassObject(this);
    }

    public ClassObject getWordArrayClass() {
        assert wordArrayClass != null;
        return wordArrayClass;
    }

    public ClassObject initializeWordArrayClass() {
        assert wordArrayClass == null;
        return wordArrayClass = new ClassObject(this);
    }

    public ClassObject getDoubleWordArrayClass() {
        assert doubleWordArrayClass != null;
        return doubleWordArrayClass;
    }

    public ClassObject initializeDoubleWordArrayClass() {
        assert doubleWordArrayClass == null;
        return doubleWordArrayClass = new ClassObject(this);
    }

    public ClassObject getFullBlockClosureClass() {
        assert fullBlockClosureClass != null;
        return fullBlockClosureClass;
    }

    public ClassObject initializeFullBlockClosureClass() {
        assert fullBlockClosureClass == null;
        return fullBlockClosureClass = new ClassObject(this);
    }

    public AbstractSqueakObject getExternalAddressClass() {
        return NilObject.nullToNil(externalAddressClass);
    }

    public ClassObject initializeExternalAddressClass() {
        assert externalAddressClass == null;
        return externalAddressClass = new ClassObject(this);
    }

    public AbstractSqueakObject getExternalStructureClass() {
        return NilObject.nullToNil(externalStructureClass);
    }

    public ClassObject initializeExternalStructureClass() {
        assert externalStructureClass == null;
        return externalStructureClass = new ClassObject(this);
    }

    public AbstractSqueakObject getExternalDataClass() {
        return NilObject.nullToNil(externalDataClass);
    }

    public ClassObject initializeExternalDataClass() {
        assert externalDataClass == null;
        return externalDataClass = new ClassObject(this);
    }

    public ClassObject getExternalFunctionClassOrNull() {
        return externalFunctionClass;
    }

    public AbstractSqueakObject getExternalFunctionClass() {
        return NilObject.nullToNil(getExternalFunctionClassOrNull());
    }

    public ClassObject initializeExternalFunctionClass() {
        assert externalFunctionClass == null;
        return externalFunctionClass = new ClassObject(this);
    }

    public AbstractSqueakObject getExternalLibraryClass() {
        return NilObject.nullToNil(externalLibraryClass);
    }

    public ClassObject initializeExternalLibraryClass() {
        assert externalLibraryClass == null;
        return externalLibraryClass = new ClassObject(this);
    }

    public AbstractSqueakObject getAlienClass() {
        return NilObject.nullToNil(alienClass);
    }

    public ClassObject initializeAlienClass() {
        assert alienClass == null;
        return alienClass = new ClassObject(this);
    }

    public AbstractSqueakObject getUnsafeAlienClass() {
        return NilObject.nullToNil(unsafeAlienClass);
    }

    public ClassObject initializeUnsafeAlienClass() {
        assert unsafeAlienClass == null;
        return unsafeAlienClass = new ClassObject(this);
    }

    public ClassObject getForeignObjectClass() {
        assert foreignObjectClass != null;
        return foreignObjectClass;
    }

    public Assumption getForeignObjectClassStableAssumption() {
        return foreignObjectClassStable.getAssumption();
    }

    public boolean setForeignObjectClass(final ClassObject classObject) {
        foreignObjectClassStable.invalidate("New foreign object class");
        foreignObjectClass = classObject;
        return true;
    }

    public ClassObject getLinkedListClass() {
        if (linkedListClass == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            final Object lists = getScheduler().instVarAt0Slow(PROCESS_SCHEDULER.PROCESS_LISTS);
            linkedListClass = SqueakObjectClassNode.executeUncached(((ArrayObject) lists).getObject(0));
        }
        return linkedListClass;
    }

    public PointersObject getScheduler() {
        if (scheduler == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            scheduler = (PointersObject) schedulerAssociation.instVarAt0Slow(ASSOCIATION.VALUE);
        }
        return scheduler;
    }

    public PointersObject getActiveProcessSlow() {
        return AbstractPointersObjectReadNode.getUncached().executePointers(getScheduler(), PROCESS_SCHEDULER.ACTIVE_PROCESS);
    }

    private void setActiveProcessSlow(final PointersObject process) {
        AbstractPointersObjectWriteNode.getUncached().execute(getScheduler(), PROCESS_SCHEDULER.ACTIVE_PROCESS, process);
    }

    public Object getSpecialObject(final int index) {
        return specialObjectsArray.getObjectStorage()[index];
    }

    public void setSpecialObject(final int index, final Object value) {
        specialObjectsArray.getObjectStorage()[index] = value;
    }

    private ArrayObject getSpecialSelectors() {
        return (ArrayObject) getSpecialObject(SPECIAL_OBJECT.SPECIAL_SELECTORS);
    }

    public NativeObject getSpecialSelector(final int index) {
        return (NativeObject) getSpecialSelectors().getObjectStorage()[index * 2];
    }

    public int getSpecialSelectorNumArgs(final int index) {
        return MiscUtils.toIntExact((long) getSpecialSelectors().getObjectStorage()[index * 2 + 1]);
    }

    public void setSemaphore(final int index, final AbstractSqueakObject semaphore) {
        assert semaphore == NilObject.SINGLETON || isSemaphoreClass(((AbstractSqueakObjectWithClassAndHash) semaphore).getSqueakClass());
        setSpecialObject(index, semaphore);
    }

    /**
     * Ensure the active process is saved and try to signal low space semaphore (see
     * #setSignalLowSpaceFlagAndSaveProcess). The JVM has just thrown a {@link StackOverflowError},
     * so thread stack space is limited. To avoid hitting the limit again, free up some space by
     * unwinding a couple of sends before actually signaling the low space semaphore.
     */
    public StackOverflowError tryToSignalLowSpace(final VirtualFrame frame, final StackOverflowError stackOverflowError) {
        CompilerAsserts.neverPartOfCompilation();
        final Object lastSavedProcess = getSpecialObject(SPECIAL_OBJECT.PROCESS_SIGNALING_LOW_SPACE);
        if (lastSavedProcess == NilObject.SINGLETON) {
            setSpecialObject(SPECIAL_OBJECT.PROCESS_SIGNALING_LOW_SPACE, getActiveProcessSlow());
        }
        if (lowSpaceSkippedSendsCount < LOW_SPACE_NUM_SKIPPED_SENDS) {
            lowSpaceSkippedSendsCount++;
            throw stackOverflowError; // continue further up the sender chain
        } else {
            final Object lowSpaceSemaphoreOrNil = getSpecialObject(SPECIAL_OBJECT.THE_LOW_SPACE_SEMAPHORE);
            if (SignalSemaphoreNodeGen.executeUncached(frame, this, lowSpaceSemaphoreOrNil)) {
                // success! reset counter and continue in new process
                lowSpaceSkippedSendsCount = 0;
                throw ProcessSwitch.SINGLETON;
            }
            throw CompilerDirectives.shouldNotReachHere("Failed to signal low space semaphore.", stackOverflowError);
        }
    }

    public SqueakDisplay getDisplay() {
        return display;
    }

    public String getImagePath() {
        if (imagePath == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            setImagePath(SqueakImageLocator.findImage(options.imagePath()));
        }
        return imagePath;
    }

    public void setImagePath(final String path) {
        imagePath = path;
    }

    public String[] getImageArguments() {
        if (options.imageArguments().length > 0) {
            return options.imageArguments();
        } else {
            return env.getApplicationArguments();
        }
    }

    public AbstractSqueakObject getSystemAttribute(final int index) {
        return systemAttributes.getSystemAttribute(index);
    }

    public boolean interruptHandlerDisabled() {
        return options.disableInterruptHandler();
    }

    public void attachDisplayIfNecessary() {
        if (!isHeadless) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            display = SqueakDisplay.create(this);
        }
    }

    public boolean isTesting() {
        return options.isTesting();
    }

    public void finalizeContext() {
        if (options.printResourceSummary()) {
            MiscUtils.printResourceSummary();
        }
        interrupt.shutdown();
        squeakSocketContext.close();
    }

    public int getPrimFailCode() {
        assert primFailCode >= 0;
        final int result = primFailCode;
        primFailCode = 0;
        return result;
    }

    public void setPrimFailCode(final PrimitiveFailed primitiveFailed) {
        primFailCode = primitiveFailed.getPrimFailCode();
    }

    @TruffleBoundary
    public Object getScope() {
        ensureLoaded();
        if (smalltalkScope == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            smalltalkScope = smalltalk.send(this, "asInteropScope");
        }
        return smalltalkScope;
    }

    /*
     * METHOD CACHE
     */

    private void initializeMethodCache() {
        for (int i = 0; i < METHOD_CACHE_SIZE; i++) {
            methodCache[i] = new MethodCacheEntry();
        }
    }

    /*
     * Probe the cache, and return the matching entry if found. Otherwise, return one that can be
     * used (selector and class set) with method == null. Initial probe is class xor selector,
     * reprobe delta is selector. We do not try to optimize probe time -- all are equally 'fast'
     * compared to lookup. Instead, we randomize the reprobe so two or three very active conflicting
     * entries will not keep dislodging each other.
     */
    @ExplodeLoop
    public MethodCacheEntry findMethodCacheEntry(final ClassObject classObject, final NativeObject selector) {
        methodCacheRandomish = methodCacheRandomish + 1 & 3;
        final int selectorHash = System.identityHashCode(selector);
        int firstProbe = (System.identityHashCode(classObject) ^ selectorHash) & METHOD_CACHE_MASK;
        final int stride = (selectorHash << 1) | 1;

        int probe = firstProbe;
        for (int i = 0; i < METHOD_CACHE_REPROBES; i++) {
            /* Entries are never null (see initializeMethodCache()), avoid null checks. */
            final MethodCacheEntry entry = AbstractInterpreterNode.ACCESS.uncheckedCast(methodCache[probe], MethodCacheEntry.class);
            if (entry.getClassObject() == classObject && entry.getSelector() == selector) {
                return entry;
            }
            if (i == methodCacheRandomish) {
                firstProbe = probe;
            }
            probe = probe + stride & METHOD_CACHE_MASK;
        }
        return AbstractInterpreterNode.ACCESS.uncheckedCast(methodCache[firstProbe], MethodCacheEntry.class).reuseFor(classObject, selector);
    }

    /**
     * Looks up a method in the method cache. Partial evaluation inlines this into every megamorphic
     * send, so only the read-only probes stay on the fast path. Updating the cache on a miss (entry
     * replacement, method dictionary lookup) happens behind a boundary.
     *
     * @return the method or the object used as method that the lookup found, or the
     *         {@link MethodCacheEntry} of the lookup if it failed (DNU or CI), which caches what
     *         to call instead (see {@link MethodCacheEntry#getOrCreateDispatchFailure}). Never
     *         {@code null}.
     */
    @ExplodeLoop
    public Object lookup(final ClassObject receiverClass, final NativeObject selector) {
        final int selectorHash = System.identityHashCode(selector);
        final int stride = (selectorHash << 1) | 1;
        int probe = (System.identityHashCode(receiverClass) ^ selectorHash) & METHOD_CACHE_MASK;
        for (int i = 0; i < METHOD_CACHE_REPROBES; i++) {
            /* Entries are never null (see initializeMethodCache()), avoid null checks. */
            final MethodCacheEntry entry = AbstractInterpreterNode.ACCESS.uncheckedCast(methodCache[probe], MethodCacheEntry.class);
            if (entry.getClassObject() == receiverClass && entry.getSelector() == selector) {
                final Object result = entry.getRawResult();
                if (result != null) {
                    return result;
                }
                break;
            }
            probe = probe + stride & METHOD_CACHE_MASK;
        }
        return lookupSlow(receiverClass, selector);
    }

    @TruffleBoundary
    private Object lookupSlow(final ClassObject receiverClass, final NativeObject selector) {
        final MethodCacheEntry cachedEntry = findMethodCacheEntry(receiverClass, selector);
        if (!cachedEntry.hasResult()) {
            cachedEntry.setResult(receiverClass.lookupInMethodDictSlow(selector));
        }
        return cachedEntry.getRawResult();
    }

    @TruffleBoundary
    public void registerNamedPrimitiveMethod(final CompiledCodeObject method) {
        namedPrimitiveMethods.put(method, PrimitiveNodeFactory.isNamedPrimitiveDisabled(method));
    }

    /*
     * Look up named primitives again (prim 89), but only those whose call was disabled or enabled
     * since they were resolved (see PCCByLiterals). Flushing a method drops its call target and
     * invalidates all compiled code that calls it. The image flushes its caches often (e.g., after
     * every class definition), so flushing all named primitives each time makes compiled code of
     * core methods (String>>hash, file streams, ...) short-lived.
     */
    @TruffleBoundary
    public void flushNamedPrimitives() {
        final Iterator<Map.Entry<CompiledCodeObject, Boolean>> iterator = namedPrimitiveMethods.entrySet().iterator();
        while (iterator.hasNext()) {
            final Map.Entry<CompiledCodeObject, Boolean> entry = iterator.next();
            final CompiledCodeObject method = entry.getKey();
            if (method != null && PrimitiveNodeFactory.isNamedPrimitiveDisabled(method) != entry.getValue()) {
                method.flushPrimitive();
                iterator.remove();
            }
        }
    }

    /* Clear all cache entries (prim 89). */
    public void flushMethodCache() {
        for (int i = 0; i < METHOD_CACHE_SIZE; i++) {
            methodCache[i].freeAndRelease();
        }
    }

    /* Clear cache entries for selector (prim 119). */
    private void flushMethodCacheForSelector(final NativeObject selector) {
        if (isFallbackSelector(selector)) {
            /*
             * A fallback method changed. Flush the entire method cache to ensure that no entry of
             * a failed lookup is holding onto a stale fallback method.
             */
            flushMethodCache();
            return;
        }
        for (int i = 0; i < METHOD_CACHE_SIZE; i++) {
            if (methodCache[i].getSelector() == selector) {
                methodCache[i].freeAndRelease();
            }
        }
    }

    /* Clear cache entries for method (prim 116). */
    public void flushMethodCacheForMethod(final CompiledCodeObject method) {
        if (hasRejectedDNUShortcutMethods && invalidateIfRejectedDNUShortcutMethod(method)) {
            flushMethodCache();
            return;
        }
        for (int i = 0; i < METHOD_CACHE_SIZE; i++) {
            final MethodCacheEntry entry = methodCache[i];
            if (entry.usesMethod(method)) {
                entry.freeAndRelease();
            }
        }
    }

    public void flushMethodCacheAfterBecome() {
        /* TODO: Could be selective by checking class, selector, and method against mutations. */
        flushMethodCache();
    }

    /*
     * CLASS CHECKS
     */

    public boolean isBitmapClass(final ClassObject object) {
        return object == bitmapClass;
    }

    public boolean isBlockClosureClass(final ClassObject object) {
        return object == blockClosureClass;
    }

    public boolean isByteString(final NativeObject object) {
        return object.hasSqueakClass(byteStringClass);
    }

    public boolean isByteStringClass(final ClassObject object) {
        return object == byteStringClass;
    }

    public boolean isByteSymbol(final NativeObject object) {
        return object.hasSqueakClass(getByteSymbolClass());
    }

    public boolean isByteSymbolClass(final ClassObject object) {
        return object == getByteSymbolClass();
    }

    public boolean isFloatClass(final ClassObject object) {
        return object == floatClass;
    }

    public boolean isFullBlockClosureClass(final ClassObject object) {
        return object == fullBlockClosureClass; /* may be null */
    }

    public boolean isLargeIntegerClass(final ClassObject object) {
        return object == largePositiveIntegerClass || object == largeNegativeIntegerClass;
    }

    public boolean isLargeInteger(final NativeObject object) {
        return object.hasSqueakClass(largePositiveIntegerClass) || object.hasSqueakClass(largeNegativeIntegerClass);
    }

    public boolean isLargePositiveInteger(final NativeObject object) {
        return object.hasSqueakClass(largePositiveIntegerClass);
    }

    public boolean isLargeNegativeInteger(final NativeObject object) {
        return object.hasSqueakClass(largeNegativeIntegerClass);
    }

    public boolean isMetaClass(final ClassObject object) {
        return object == metaClass;
    }

    public boolean isMethodContextClass(final ClassObject object) {
        return object == methodContextClass;
    }

    public boolean isNilClass(final ClassObject object) {
        return object == nilClass;
    }

    public boolean isPoint(final AbstractPointersObject object) {
        return object.hasSqueakClass(pointClass);
    }

    public boolean isSemaphoreClass(final ClassObject object) {
        return object == semaphoreClass;
    }

    public boolean isWideStringClass(final ClassObject object) {
        return object == getWideStringClass();
    }

    /*
     * INSTANCE CREATION
     */

    public ArrayObject asArrayOfLongs(final long... elements) {
        return ArrayObject.createWithStorage(arrayClass, elements);
    }

    public ArrayObject asArrayOfObjects(final Object... elements) {
        return ArrayObject.createWithStorage(arrayClass, elements);
    }

    public ClassObject getFractionClass() {
        if (fractionClass == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            final Object fractionLookup = lookup("Fraction");
            if (fractionLookup instanceof final ClassObject c) {
                fractionClass = c;
            } else {
                throw SqueakException.create("Unable to find Fraction class");
            }
        }
        return fractionClass;
    }

    public PointersObject asFractionOrPrimFail(final long numerator, final long denominator, final AbstractPointersObjectWriteNode writeNode) {
        final long actualNumerator;
        final long actualDenominator;
        if (denominator < 0) { // "keep sign in numerator"
            if (numerator == Long.MIN_VALUE || denominator == Long.MIN_VALUE) {
                // Negation would overflow; let Smalltalk normalize using LargeIntegers.
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            actualNumerator = -numerator;
            actualDenominator = -denominator;
        } else {
            actualNumerator = numerator;
            actualDenominator = denominator;
        }
        // Calculate gcd
        long n = actualNumerator;
        long m = actualDenominator;
        while (n != 0) {
            n = m % (m = n);
        }
        final long gcd = Math.abs(m);
        // Instantiate reduced fraction
        final PointersObject fraction = new PointersObject(getFractionClass());
        writeNode.execute(fraction, FRACTION.NUMERATOR, actualNumerator / gcd);
        writeNode.execute(fraction, FRACTION.DENOMINATOR, actualDenominator / gcd);
        return fraction;
    }

    public static double fromFractionOrPrimFail(final PointersObject fraction, final AbstractPointersObjectReadNode readNode, final Node inlineTarget) {
        assert SqueakGuards.isFraction(fraction, inlineTarget);
        final Object numerator = readNode.execute(fraction, ObjectLayouts.FRACTION.NUMERATOR);
        final Object denominator = readNode.execute(fraction, ObjectLayouts.FRACTION.DENOMINATOR);
        if (numerator instanceof final Long n && denominator instanceof final Long d && isExactDouble(n) && isExactDouble(d)) {
            // Both conversions are exact, so that the quotient is rounded only once.
            return n / (double) d;
        }
        /*
         * Let Smalltalk handle fractions containing LargeIntegers, including overflow in asFloat,
         * and fractions whose numerator or denominator cannot be converted exactly.
         */
        throw PrimitiveFailed.GENERIC_ERROR;
    }

    private static boolean isExactDouble(final long value) {
        return -(1L << FloatObject.PRECISION) <= value && value <= 1L << FloatObject.PRECISION;
    }

    public NativeObject asByteArray(final byte[] bytes) {
        return NativeObject.newNativeBytes(byteArrayClass, bytes);
    }

    /** Returns a copy of the random bytes that identify this session. */
    public byte[] getSessionId() {
        return sessionId.clone();
    }

    public NativeObject asByteString(final byte[] bytes) {
        return NativeObject.newNativeBytes(byteStringClass, bytes);
    }

    public NativeObject asByteString(final String value) {
        return asByteString(MiscUtils.stringToBytes(value));
    }

    public NativeObject asByteSymbol(final String value) {
        CompilerAsserts.neverPartOfCompilation();
        return (NativeObject) asByteString(value).send(this, "asSymbol");
    }

    private NativeObject asWideString(final String value) {
        return NativeObject.newNativeInts(getWideStringClass(), MiscUtils.stringToCodePointsArray(value));
    }

    public NativeObject asString(final String value, final InlinedConditionProfile wideStringProfile, final Node node) {
        return wideStringProfile.profile(node, NativeObject.needsWideString(value)) ? asWideString(value) : asByteString(value);
    }

    public PointersObject asPoint(final AbstractPointersObjectWriteNode writeNode, final Object xPos, final Object yPos) {
        final PointersObject point = new PointersObject(pointClass);
        writeNode.execute(point, POINT.X, xPos);
        writeNode.execute(point, POINT.Y, yPos);
        return point;
    }

    public ArrayObject newEmptyArray() {
        return ArrayObject.createWithStorage(arrayClass, ArrayUtils.EMPTY_ARRAY);
    }

    public PointersObject newMessage(final AbstractPointersObjectWriteNode writeNode, final NativeObject selector, final ClassObject lookupClass, final Object[] arguments) {
        final PointersObject message = new PointersObject(messageClass);
        writeNode.execute(message, MESSAGE.SELECTOR, selector);
        writeNode.execute(message, MESSAGE.ARGUMENTS, asArrayOfObjects(arguments));
        assert message.instsize() > MESSAGE.LOOKUP_CLASS : "Early versions do not have lookupClass";
        writeNode.execute(message, MESSAGE.LOOKUP_CLASS, lookupClass);
        return message;
    }

    /*
     * INTEROP
     */

    @TruffleBoundary
    public NativeObject toInteropSelector(final Message message) {
        assert message.getLibraryClass() == InteropLibrary.class;
        return interopMessageToSelectorMap.computeIfAbsent(message, _ -> {
            final String libraryName = message.getLibraryClass().getSimpleName();
            final String libraryPrefix = libraryName.substring(0, 1).toLowerCase(Locale.ROOT) + libraryName.substring(1, libraryName.length() - 7);
            final String messageName = message.getSimpleName();
            final String messageCapitalized = messageName.substring(0, 1).toUpperCase(Locale.ROOT) + messageName.substring(1);
            final String suffix;
            switch (message.getParameterCount()) {
                case 1 -> suffix = "";
                case 2 -> suffix = ":";
                default -> suffix = ":" + "and:".repeat(Math.max(0, message.getParameterCount() - 2));
            }
            return asByteSymbol(libraryPrefix + messageCapitalized + suffix);
        });
    }
}
