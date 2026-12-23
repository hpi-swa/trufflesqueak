| fileEntry testSuite failingTests result retries exitCode |

StdIOWriteStream stdout nextPutAll: 'Setting author information for testing ...'; newLine; flush.
Utilities classPool at: #AuthorName put: 'TruffleSqueak'.
Utilities classPool at: #AuthorInitials put: 'TS'.

fileEntry := DirectoryEntry currentDirectory / 'src' / 'image-tests' // 'extendCompiledMethodWithTestsCuis.st'.
fileEntry exists ifFalse: [
    StdIOWriteStream stdout cr; cr; nextPutAll: 'CompiledMethod extensions and tests not found at "', fileEntry asString, '". EXITING'; cr; cr; flush.
    Smalltalk quitPrimitive: 1].

CompiledMethod preferredBytecodeSetEncoderClass == EncoderForSistaV1
    ifTrue: [
        StdIOWriteStream stdout nextPutAll: 'Loading CompiledMethod extensions from "', fileEntry asString, '" ...'; newLine; flush.
        ChangeSet fileIn: fileEntry]
    ifFalse: [
        StdIOWriteStream stdout nextPutAll: 'Image does not support EncoderForSistaV1...'; newLine; flush].

"TruffleSqueak's SmallIntegers are 64-bit (Java longs), but Cuis caches a hard-coded 61-bit range.
 Determine the actual range (like `SmallInteger class>>#startUp:` in Squeak), so that the image agrees with the VM."
StdIOWriteStream stdout nextPutAll: 'Determining SmallInteger range ...'; newLine; flush.
[ | val next |
    val := -32768. "Assume at least 16 bits"
    [next := val + val.
     next class == SmallInteger] whileTrue: [val := next].
    SmallInteger instVarNamed: 'minVal' put: val.
    SmallInteger instVarNamed: 'maxVal' put: -1 - val ] value.

"Cuis does not load the TruffleSqueak packages, so define a Java class with the class-side #isAOT method of TruffleSqueak-Core."
StdIOWriteStream stdout nextPutAll: 'Defining Java class>>#isAOT ...'; newLine; flush.
Object subclass: #Java
    instanceVariableNames: ''
    classVariableNames: ''
    poolDictionaries: ''
    category: 'TruffleSqueak-Core'.
Java class compile: 'isAOT
    ^ self primitiveIsHostLookupAllowed and: [ self primitiveReadMember: (self primitiveLookupHostSymbol: ''com.oracle.truffle.api.TruffleOptions'') member: ''AOT'' ]'.
Java class compile: 'primitiveIsHostLookupAllowed
    <primitive: ''primitiveIsHostLookupAllowed'' module: ''PolyglotPlugin''>
    ^ false'.
Java class compile: 'primitiveLookupHostSymbol: aSymbol
    <primitive: ''primitiveLookupHostSymbol'' module: ''PolyglotPlugin''>
    self error: aSymbol, '' not found'''.
Java class compile: 'primitiveReadMember: anObject member: aMember
    <primitive: ''primitiveReadMember'' module: ''PolyglotPlugin''>
    self error: ''Member '', aMember, '' is not readable'''.

failingTests := OrderedCollection new.
{
    #SmallIntegerTest -> #(#testMaxVal #testMinVal #testPrintString). "assume SmallIntegers are 31 or 61 bit rather than 64 bit (long)."
} collect: [:assoc | | testCase |
    testCase := Smalltalk at: assoc key.
    assoc value do: [:sel | failingTests add: (testCase selector: sel) ]].

(Smalltalk platformName = 'unix' and: [ Smalltalk platformSubtype = 'arm64' ]) ifTrue: [
    {
        #FloatTest -> #(#testE #testExp #testPrimExpAndLn). "assume `1.0 exp = Float e`, but `Math.exp(1.0)` is off by one ulp on aarch64 (no intrinsic as on x64). Cuis expects these to fail on macOS."
    } collect: [:assoc | | testCase |
        testCase := Smalltalk at: assoc key.
        assoc value do: [:sel | failingTests add: (testCase selector: sel) ]].
].

"Cuis sets DoingStartup to true on startup and runs this script before clearing it again (Cuis 7.3 has no such variable)."
(SystemDictionary classPool includesKey: #DoingStartup) ifTrue: [
    SystemDictionary classPool at: #DoingStartup put: false ].

StdIOWriteStream stdout newLine; nextPutAll: 'Passing TestCases:'; newLine; flush.
testSuite := TestCase buildSuite.
testSuite tests removeAllSuchThat: [:ea | failingTests anySatisfy: [:t | ea class == t class and: [ ea selector == t selector ]]].
"Decompiling and recompiling the classes of all categories is slow: only check Kernel and Compiler on native standalones. JVM standalones run all decompiler tests."
Java isAOT ifTrue: [
    testSuite tests removeAllSuchThat: [:ea | ea class == DecompilerTests and: [
        (ea selector beginsWith: 'testDecompiler') and: [ (ea selector endsWith: 'Classes') and: [
            (#(#testDecompilerKernelClasses #testDecompilerCompilerClasses) includes: ea selector) not ] ] ] ] ].
result := testSuite run.
result printReport.

exitCode := result hasPassed ifTrue: [ 0 ] ifFalse: [ 1 ].

retries := 3.
[ exitCode == 1 and: [ retries > 0 ] ] whileTrue: [
    StdIOWriteStream stdout newLine; nextPutAll: 'Retry failures or errors:'; newLine; flush.
    testSuite := TestSuite new.
    testSuite tests addAll: result failures.
    testSuite tests addAll: result errors.
    result := testSuite run.
    result printReport.
    exitCode := result hasPassed ifTrue: [ 0 ] ifFalse: [ 1 ].
    retries := retries - 1.
].

StdIOWriteStream stdout newLine; nextPutAll: 'Failing and Flaky TestCases:'; newLine; flush.
testSuite := TestSuite new.
testSuite tests addAll: failingTests.
testSuite run printReport.

Smalltalk quitPrimitive: exitCode
