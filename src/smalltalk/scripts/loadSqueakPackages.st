"Loads all TruffleSqueak packages in Tonel format from a checkout of the image branch
 into a plain Squeak release image. Only needs what ships with the release image
 (Monticello): the Tonel files are read by this script, turned into Monticello
 snapshots, and installed with a single Monticello loader, which orders the
 definitions of all packages by dependency. Tonel has no time stamps, so the
 methods and class comments are installed without one.

 Usage: <vm> <image> /abs/path/to/scripts/loadSqueakPackages.st [/path/to/tonel] [--update] [--no-save]

 The tonel directory defaults to the one next to this script's directory. On success
 the image is saved and quit (exit code 0), or only quit with --no-save. Any
 failure quits with exit code 1 and leaves the image file untouched.
 By default, the packages are installed without looking at what the image already
 contains, which is faster and right for an image without the packages. Use --update
 for an image that has an older version of them, so that only the differences are
 loaded and definitions that no longer exist are removed.
 External dependencies (JSON, FileSystem, Squot) are not loaded."
[
    | log readFile newLine parseSton readTonel arguments srcPath srcDir packageNames readSnapshot snapshots loader
      undeclaredBefore undeclaredAfter failures |

    FileStream startUp: true.
    ToolSet default: CommandLineToolSet.
    Utilities
        authorName: 'TruffleSqueak';
        setAuthorInitials: 'TS'.

    log := [ :message | FileStream stdout nextPutAll: message; lf; flush ].
    readFile := [ :directory :fileName |
        (FileStream readOnlyFileNamed: (directory fullNameFor: fileName) do: [ :stream |
            stream binary; contents ]) asString utf8ToSqueak withSqueakLineEndings ].
    newLine := String cr.

    "Reads the subset of STON that Tonel uses for its metadata. Symbols are answered as strings."
    parseSton := nil.
    parseSton := [ :stream | | char result |
        stream skipSeparators.
        char := stream peek.
        char = ${
            ifTrue: [
                stream next; skipSeparators.
                result := Dictionary new.
                [ stream peek = $} ] whileFalse: [ | key |
                    key := parseSton value: stream.
                    stream skipSeparators.
                    stream next = $: ifFalse: [ self error: 'STON: colon expected after ', key printString ].
                    result at: key put: (parseSton value: stream).
                    stream skipSeparators.
                    stream peek = $, ifTrue: [ stream next; skipSeparators ] ].
                stream next.
                result ]
            ifFalse: [ char = $[
                ifTrue: [
                    stream next; skipSeparators.
                    result := OrderedCollection new.
                    [ stream peek = $] ] whileFalse: [
                        result add: (parseSton value: stream).
                        stream skipSeparators.
                        stream peek = $, ifTrue: [ stream next; skipSeparators ] ].
                    stream next.
                    result asArray ]
                ifFalse: [
                    char = $# ifTrue: [ stream next. char := stream peek ].
                    char = $'
                        ifTrue: [ | done |
                            stream next.
                            done := false.
                            String streamContents: [ :string |
                                [ done ] whileFalse: [ | each |
                                    each := stream next.
                                    (each = $' and: [ stream peek ~= $' ])
                                        ifTrue: [ done := true ]
                                        ifFalse: [
                                            each = $' ifTrue: [ stream next ].
                                            string nextPut: each ] ] ] ]
                        ifFalse: [ | token |
                            token := String streamContents: [ :string |
                                [ stream atEnd or: [ stream peek isSeparator or: [ ',]}' includes: stream peek ] ] ]
                                    whileFalse: [ string nextPut: stream next ] ].
                            token = 'true' ifTrue: [ true ] ifFalse: [
                            token = 'false' ifTrue: [ false ] ifFalse: [
                            token = 'nil' ifTrue: [ nil ] ifFalse: [ token ] ] ] ] ] ] ].

    "Reads a Tonel file and answers its kind (Class or Extension), its metadata, the class
     comment, and its methods, each as {class side or not. source. protocol}:
       ""
       class comment (double quotes are doubled)
       ""
       Class { #name : #Foo, #superclass : #Object, #instVars : [ 'a' ], #category : #'Some-Category' }

       { #category : #protocol }
       Foo class >> selector: argument [
           the rest of the method source, up to a line that only has the closing bracket
       ]"
    readTonel := [ :content | | stream comment kind metadata methods |
        stream := content readStream.
        stream skipSeparators.
        comment := ''.
        stream peek = $" ifTrue: [ | done |
            stream next.
            done := false.
            comment := String streamContents: [ :string |
                [ done ] whileFalse: [ | each |
                    each := stream next.
                    (each = $" and: [ stream peek ~= $" ])
                        ifTrue: [ done := true ]
                        ifFalse: [
                            each = $" ifTrue: [ stream next ].
                            string nextPut: each ] ] ].
            "The comment is on its own lines"
            (comment beginsWith: newLine) ifTrue: [ comment := comment allButFirst ].
            (comment endsWith: newLine) ifTrue: [ comment := comment allButLast ] ].
        kind := (stream upTo: ${) withBlanksTrimmed.
        stream skip: -1.
        metadata := parseSton value: stream.
        methods := OrderedCollection new.
        [ stream skipSeparators. stream atEnd ] whileFalse: [ | methodMetadata line arrow bracket source |
            methodMetadata := parseSton value: stream.
            stream skipSeparators.
            line := stream upTo: newLine first.
            arrow := line findString: ' >> ' startingAt: 1.
            bracket := line findString: ' [' startingAt: arrow + 1.
            (arrow = 0 or: [ bracket = 0 ]) ifTrue: [ self error: 'Tonel: method expected instead of ', line printString ].
            "The declaration and whatever follows the opening bracket are the method source"
            source := String streamContents: [ :string | | bodyLine |
                string
                    nextPutAll: (line copyFrom: arrow + 4 to: bracket - 1);
                    nextPutAll: (line allButFirst: bracket + 1).
                [ stream atEnd ifTrue: [ self error: 'Tonel: no end of method ', line printString ].
                  (bodyLine := stream upTo: newLine first) = ']' ] whileFalse: [
                    string nextPutAll: newLine; nextPutAll: bodyLine ] ].
            methods add: {
                (line first: arrow - 1) endsWith: ' class'.
                source.
                methodMetadata at: 'category' } ].
        { kind. metadata. comment. methods } ].

    "Locate the packages"
    arguments := Smalltalk arguments reject: [ :each | each beginsWith: '--' ].
    srcPath := arguments isEmpty
        ifTrue: [ ((FileDirectory on: Smalltalk documentPath) containingDirectory containingDirectory / 'squeak') fullName ]
        ifFalse: [ arguments first ].
    srcDir := FileDirectory on: srcPath.
    srcDir exists ifFalse: [ self error: 'TruffleSqueak packages not found at "', srcPath, '"' ].
    "All packages are loaded. The baseline needs Metacello, which is not part of a release image."
    packageNames := (srcDir directoryNames
        select: [ :each | (srcDir directoryNamed: each) fileExists: 'package.st' ]) sorted.
    (Smalltalk hasClassNamed: #BaselineOf) ifFalse: [
        packageNames := packageNames copyWithout: 'BaselineOfTruffleSqueak' ].
    packageNames ifEmpty: [ self error: 'No packages found in "', srcPath, '"' ].

    "Answers the Monticello snapshot for a Tonel package directory, which has one
     Foo.class.st or Foo.extension.st file per class"
    readSnapshot := [ :packageName | | packageDir definitions categories |
        packageDir := srcDir directoryNamed: packageName.
        definitions := OrderedCollection new.
        categories := Set with: packageName asSymbol.
        (packageDir fileNames select: [ :each | (each endsWith: '.class.st') or: [ each endsWith: '.extension.st' ] ]) sorted do: [ :fileName | | tonel metadata className |
            tonel := readTonel value: (readFile value: packageDir value: fileName).
            metadata := tonel second.
            className := (metadata at: 'name') asSymbol.
            (#('Class' 'Extension') includes: tonel first) ifFalse: [
                self error: 'Unsupported Tonel definition in ', fileName, ': ', tonel first ].
            tonel first = 'Class' ifTrue: [ | category |
                "Pharo writes #package and #tag instead of #category"
                category := metadata at: 'category' ifAbsent: [
                    (metadata at: 'package'), ((metadata at: 'tag' ifAbsent: [ nil ])
                        ifNil: [ '' ] ifNotNil: [ :tag | '-', tag ]) ].
                categories add: category asSymbol.
                definitions add: (MCClassDefinition
                    name: className
                    superclassName: (metadata at: 'superclass') asSymbol
                    traitComposition: '{}'
                    classTraitComposition: '{}'
                    category: category asSymbol
                    instVarNames: (metadata at: 'instVars' ifAbsent: [ #() ])
                    classVarNames: (metadata at: 'classVars' ifAbsent: [ #() ])
                    poolDictionaryNames: (metadata at: 'pools' ifAbsent: [ #() ])
                    classInstVarNames: (metadata at: 'classInstVars' ifAbsent: [ #() ])
                    type: (metadata at: 'type' ifAbsent: [ 'normal' ]) asSymbol
                    comment: tonel third
                    commentStamp: '') ].
            tonel fourth do: [ :method |
                definitions add: (MCMethodDefinition
                    className: className
                    classIsMeta: method first
                    selector: (Parser new parseSelector: method second)
                    category: method third
                    timeStamp: ''
                    source: method second) ] ].
        definitions add: (MCOrganizationDefinition categories: categories sorted asArray).
        MCSnapshot fromDefinitions: definitions ].

    "Read"
    snapshots := Dictionary new.
    packageNames do: [ :packageName |
        log value: 'Reading ', packageName, ' ...'.
        snapshots at: packageName put: (readSnapshot value: packageName) ].

    "Load everything with one loader. This is much faster than one load per package, in
     particular on TruffleSqueak, which needs to warm up again after each batch of changes."
    undeclaredBefore := Undeclared keys asSet.
    loader := MCPackageLoader new.
    packageNames do: [ :packageName | | package snapshot |
        "Register the working copy first. Otherwise, Monticello creates one named after
         the first part of the category (TruffleSqueak) for the new classes."
        package := MCPackage named: packageName.
        package workingCopy.
        "Leave out the organization of packages that are not in the image yet: the categories are
         created along with the classes, and reordering all system categories once per package is slow."
        snapshot := package packageInfo systemCategories
            ifEmpty: [ MCSnapshot fromDefinitions: ((snapshots at: packageName) definitions
                reject: [ :each | each isOrganizationDefinition ]) ]
            ifNotEmpty: [ snapshots at: packageName ].
        "Taking a snapshot of a package in the image searches all classes for its extension methods"
        (Smalltalk arguments includes: '--update')
            ifTrue: [ loader updatePackage: package withSnapshot: snapshot ]
            ifFalse: [ loader installSnapshot: snapshot ] ].
    log value: 'Loading ', packageNames size printString, ' packages ...'.
    "Monticello looks up the working copies of every changed method among all working copies
     to mark them as modified. Do not notify it during the load; they are reset below anyway."
    SystemChangeNotifier uniqueInstance noMoreNotificationsFor: MCWorkingCopy.
    [[[ loader loadWithNameLike: 'TruffleSqueak' ]
        on: Warning
        do: [ :warning |
            log value: 'WARNING: ', warning messageText asString.
            warning resume: true ]]
        on: ProgressInitiationException
        do: [ :progress | "Do not draw progress bars"
            progress isNested
                ifTrue: [ progress pass ]
                ifFalse: [ progress rearmHandlerDuring: [
                    [ progress sendNotificationsTo: [ :min :max :current | ] ]
                        on: ProgressNotification do: [ :notification | notification resume ] ] ] ]]
        ensure: [ MCWorkingCopy registerForNotifications ].

    "Verify that the image now contains exactly what is in the package directories"
    failures := 0.
    packageNames do: [ :packageName | | package differences |
        package := MCPackage named: packageName.
        differences := (package snapshot patchRelativeToBase: (snapshots at: packageName)) operations.
        differences do: [ :each | log value: 'MISMATCH in ', packageName, ': ', each summary ].
        failures := failures + differences size.
        differences isEmpty ifTrue: [ package workingCopy modified: false ] ].
    undeclaredAfter := (Undeclared keys reject: [ :each | undeclaredBefore includes: each ]) sorted.
    undeclaredAfter ifNotEmpty: [
        log value: 'Undeclared after loading (check that these are external dependencies): ', undeclaredAfter asCommaString ].
    failures > 0 ifTrue: [ self error: failures printString, ' definitions differ from the package directories',
        ((Smalltalk arguments includes: '--update') ifTrue: [ '' ] ifFalse: [ ' (use --update if the image already contained the packages)' ]) ].
    log value: 'Loaded ', packageNames size printString, ' TruffleSqueak packages from "', srcPath, '"'.

    (Smalltalk at: #Polyglot) initialize.
    (Smalltalk at: #TruffleSqueakUtilities) setUpAfterLoadingPackages.

    (Smalltalk arguments includes: '--no-save')
        ifTrue: [ Smalltalk quitPrimitive ]
        ifFalse: [ Smalltalk snapshot: true andQuit: true ]
]
on: Error
do: [ :ex |
    FileStream stdout lf; nextPutAll: 'Failed to load the TruffleSqueak packages:'; lf; flush.
    ex printVerboseOn: FileStream stdout.
    FileStream stdout lf; flush.
    Smalltalk quitPrimitive: 1
]
