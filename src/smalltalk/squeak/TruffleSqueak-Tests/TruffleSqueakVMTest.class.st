Class {
	#name : #TruffleSqueakVMTest,
	#superclass : #TestCase,
	#category : #'TruffleSqueak-Tests'
}

{ #category : #private }
TruffleSqueakVMTest >> osrNonLocalReturnFromBlock: n [
	[ 1 to: n do: [ :i | i = n ifTrue: [ ^ i ] ] ] value.
	^ 0

]

{ #category : #testing }
TruffleSqueakVMTest >> testAdoptInstanceArrays [
	{ByteArray. DoubleByteArray. WordArray. DoubleWordArray}
		combinations: 2 atATimeDo: [ :each | | instance |
			instance := each second withAll: (1 to: 8).
			each first adoptInstance: instance.
			self deny: instance size = 8.
			each second adoptInstance: instance.
			self assert: ((1 to: 8) hasEqualElements: instance) ]
]

{ #category : #testing }
TruffleSqueakVMTest >> testCannotInterpretFallback [
	| trapSuperclass trapClass instance result |
    
	"Create a superclass that explicitly handles #cannotInterpret:"
	trapSuperclass := Behavior new.
	trapSuperclass superclass: Object.
	trapSuperclass setFormat: Object format.
	trapSuperclass methodDictionary: MethodDictionary new.
    
	"Compile a custom #cannotInterpret: that just returns the failing Message"
	trapSuperclass compile: 'cannotInterpret: aMessage
		^ aMessage'.

	"Create our broken anonymous class, inheriting from our custom superclass"
	trapClass := Behavior new.
	trapClass superclass: trapSuperclass. 
	trapClass setFormat: Object format.
	trapClass methodDictionary: nil. 

	"Instantiate the broken class"
	instance := trapClass basicNew.

	"Send a message to the instance of the broken class."
	result := instance thisMessageWillTriggerCannotInterpret.
	self assert: result class == Message.
	self assert: result selector == #thisMessageWillTriggerCannotInterpret.
	
	result := instance inject: 1 into: [ :a :b | a + b].
	self assert: result class == Message.
	self assert: result selector == #inject:into:.
	self assert: result arguments size = 2.
	self assert: result arguments first = 1.

]

{ #category : #testing }
TruffleSqueakVMTest >> testEagerBecomeUpdatesUnreferencedReceiver [
	"The receiver array is only referenced by the send, see https://github.com/hpi-swa/trufflesqueak/issues/406"
	| object |
	object := Object new.
	self assert: #(42 42) equals: ({object. object} elementsForwardIdentityTo: {42. 42}).
	object := Object new.
	self assert: #(nil $a) equals: ({object. Object new} elementsForwardIdentityTo: {nil. $a})

]

{ #category : #testing }
TruffleSqueakVMTest >> testMethodDeletionFlushesPIC [
	| dummySuper dummySub instance |

	"Setup the class hierarchy dynamically"
	dummySuper := Object subclass: #TruffleSqueakPICDummySuper
		instanceVariableNames: ''
		classVariableNames: ''
		poolDictionaries: ''
		category: 'TruffleSqueak-Tests'.

	dummySub := dummySuper subclass: #TruffleSqueakPICDummySub
		instanceVariableNames: ''
		classVariableNames: ''
		poolDictionaries: ''
		category: 'TruffleSqueak-Tests'.

	[
		"Compile superclass fallback behavior"
		dummySuper compile: 'testMessage ^ ''super'''.

		"Compile subclass specific behavior"
		dummySub compile: 'testMessage ^ ''sub'''.

		"Compile the call site. The PIC will be built here."
		dummySuper compile: 'callTestMessage ^ self testMessage'.

		instance := dummySub new.

		"Run it 5,000 times to ensure Graal compiles the call site and builds the IC"
		1 to: 5000 do: [ :i |
			self assert: 'sub' equals: instance callTestMessage.
		].

		"Deleting this should signal the TruffleSqueak VM to invalidate the assumption protecting the inline cache at `callTestMessage`."
		dummySub removeSelector: #testMessage.

		"If the PIC was NOT flushed, this might still return 'sub' (stale cache).
		 If it WAS properly flushed, it will re-evaluate and find the superclass method."
		self assert: 'super' equals: instance callTestMessage.

	] ensure: [
		dummySub removeFromSystem.
		dummySuper removeFromSystem.
	]
]

{ #category : #testing }
TruffleSqueakVMTest >> testMethodInstalledAfterFailedLookup [
	"A send site that has cached a failed lookup must find a method that is installed into an existing method dictionary afterwards, once caches are flushed for its selector."
	| results |
	results := OrderedCollection new.
	[ 1 to: 3 do: [ :i |
		results add: ([ Object new tsInstalledAfterFailedLookup ]
			on: MessageNotUnderstood
			do: [ :e |
				Object methodDict at: #tsInstalledAfterFailedLookup put: (ProtoObject >> #isNil) copy.
				#tsInstalledAfterFailedLookup flushCache.
				e return: #notUnderstood ]) ] ]
		ensure: [
			Object methodDict removeKey: #tsInstalledAfterFailedLookup ifAbsent: [].
			#tsInstalledAfterFailedLookup flushCache ].
	self assert: #(#notUnderstood false false) equals: results asArray

]

{ #category : #testing }
TruffleSqueakVMTest >> testMutatingSuperSend [
	| superA superB subClass instance result |

	"1. Create the Old Superclass (returns 1)"
	superA := Object subclass: #TSVMSuperSendTestA 
		instanceVariableNames: '' 
		classVariableNames: '' 
		poolDictionaries: '' 
		category: 'TruffleSqueak-Tests'.
	superA compile: 'dummy: a with: b with: c ^ 1'.

	"2. Create the New Superclass (returns 2)"
	superB := Object subclass: #TSVMSuperSendTestB
		instanceVariableNames: '' 
		classVariableNames: '' 
		poolDictionaries: '' 
		category: 'TruffleSqueak-Tests'.
	superB compile: 'dummy: a with: b with: c ^ 2'.

	"3. Create our Target Class, initially inheriting from SuperA"
	subClass := superA subclass: #TSVMSuperSendTestSub 
		instanceVariableNames: '' 
		classVariableNames: '' 
		poolDictionaries: '' 
		category: 'TruffleSqueak-Tests'.
		
	[
		"4. Install a method that changes its own superclass mid-execution"
		subClass compile: 'doMutatingSuperSend
			"Redefine the class to inherit from SuperB. This triggers a becomeForward:"
			TSVMSuperSendTestB subclass: #TSVMSuperSendTestSub 
				instanceVariableNames: '''' 
				classVariableNames: '''' 
				poolDictionaries: '''' 
				category: ''TruffleSqueak-Tests''.

			"Execute extended super send. 
			- Unpatched AST will use the stale class and call SuperA >> dummy (returns 1).
			- Patched AST will heal itself, follow the forwarding pointer to the new class, 
			and call SuperB >> dummy (returns 2)."
			^ super dummy: 1 with: 2 with: 3'.

		"5. Execute the test"
		instance := subClass new.
		result := instance doMutatingSuperSend.
	] ensure: [
		"6. Cleanup"
		subClass removeFromSystem.
		superA removeFromSystem.
		superB removeFromSystem.
	].

	"7. Assert the fix"
	self assert: result = 2

]

{ #category : #testing }
TruffleSqueakVMTest >> testOSRInBlock [
	"Loops in blocks that are activated only once must enter OSR code and still be able to access the closure, the receiver, and the home context (for non-local returns)."
	<timeout: 60>
	| outer block |
	outer := 0.
	block := [ :n :k | | s |
		s := 0.
		1 to: n do: [ :i |
			s := s + (i \\ k).
			outer := outer + 1 ].
		s ].
	self assert: 29999997 equals: (block value: 10000000 value: 7).
	self assert: 10000000 equals: outer.
	self assert: self equals: ([ :n | | r | 1 to: n do: [ :i | r := self ]. r ] value: 10000000).
	self assert: 10000000 equals: (self osrNonLocalReturnFromBlock: 10000000)

]

{ #category : #testing }
TruffleSqueakVMTest >> testOSRWithStackWalk [
	"The first stack walk for an activation happens while its OSR code runs, after frames of the method were materialized (Truffle then runs OSR code on the parent frame and restores it from the OSR arguments during stack walks)."
	<timeout: 60>
	| dummy |
	dummy := Object subclass: #TruffleSqueakOSRDummy
		instanceVariableNames: ''
		classVariableNames: ''
		poolDictionaries: ''
		category: 'TruffleSqueak-Tests'.
	[
		dummy compile: 'loop: n materialize: m walk: w
	| s |
	s := 0.
	m ifTrue: [ ^ [ :x | x ] value: 0 ].
	1 to: n do: [ :i |
		s := s + (i \\ 7).
		i = n ifTrue: [ s := s + (self senderNumArgs: w) ] ].
	^ s'.
		dummy compile: 'senderNumArgs: w
	^ w ifTrue: [ thisContext sender method numArgs ] ifFalse: [ 0 ]'.
		"Materialize a frame of #loop:materialize:walk: (creates a closure)."
		dummy new loop: 1 materialize: true walk: false.
		"Execute the send of #senderNumArgs: without walking the stack."
		3 timesRepeat: [ self assert: 1 equals: (dummy new loop: 1 materialize: false walk: false) ].
		"Long enough to enter OSR code before the stack walk at the end of the loop."
		self assert: 29999997 + 3 equals: (dummy new loop: 10000000 materialize: false walk: true)
	] ensure: [ dummy removeFromSystem ]

]

{ #category : #testing }
TruffleSqueakVMTest >> testResumedContextReachability [
    | ready resume finished results |
    ready := Semaphore new.
    resume := Semaphore new.
    finished := Semaphore new.
    
    [
        [
            | uniqueObject instances |
            "Create object locally, only reachable from this Context."
            uniqueObject := MessageSend receiver: #TruffleSqueak selector: #reachabilityTest.
            
            "Force this Context to be run by ResumeContextRootNode when it resumes."
            ready signal.
            resume wait.
                        
            "Force GC while resumed."
            Smalltalk garbageCollect.
            
            "Gather the instances. If the Context isn't linked, uniqueObject will not be found among the instances."
            instances := MessageSend allInstances select: [ :each | 
                each selector == #reachabilityTest 
            ].
            
            "Send result to the main thread."
            results := { uniqueObject. instances }.
            
        ] ensure: [ 
            "Guarantee the main thread is woken up, even if an exception occurs"
            finished signal 
        ].
    ] fork.
    
    "Wait for the fork to initialize and suspend"
    ready wait.
    
    "Resume the fork, triggering ResumeContextRootNode"
    resume signal.
    
    "Wait for the fork to complete GC and data gathering"
    finished wait.
    
    self assert: results notNil description: 'Forked process failed to gather results'.
    self assert: results second size = 1.
    self assert: results second first == results first.

]
