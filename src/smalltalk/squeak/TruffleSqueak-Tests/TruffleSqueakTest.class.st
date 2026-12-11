Class {
	#name : #TruffleSqueakTest,
	#superclass : #TestCase,
	#category : #'TruffleSqueak-Tests'
}

{ #category : #accessing }
TruffleSqueakTest >> assertSorted: aCollection name: aName [
	| previousElement |
	previousElement := aCollection at: 1.
	2 to: aCollection size do: [ :index |
		| element |
		element := aCollection at: index.
		self assert: (previousElement caseInsensitiveLessOrEqual: element)
			description: aName, ' is not sorted at ', index, '(', previousElement, ' > ', element, ')'.
		previousElement := element ]
]

{ #category : #failures }
TruffleSqueakTest >> expectedFailures [
	^ Polyglot isSupportedByVM
		ifTrue: [ #() ]
		ifFalse: [ self class allTestSelectors ]
]

{ #category : #testing }
TruffleSqueakTest >> testArrayStatistics [
	[ TruffleSqueakUtilities arrayStatistics ] on: Error do: [ :e | self fail: e ]
]

{ #category : #testing }
TruffleSqueakTest >> testCallTarget [
	| method callTarget string |
	
	self assert: (SmalltalkImage >> #exitToDebugger) callTarget isNil.
	
	method := Integer >> #benchFib.
	1 benchFib. "Ensure method is called"
	callTarget := method callTarget.

	self deny: callTarget isNil.
	
	(callTarget getClass getName asString includesSubstring: 'OptimizedCallTarget')
		ifFalse: [ ^ self ].

	string := CallTargetBrowser callTargetInfoStringFor: callTarget.
	self assert: (string includesSubstring: 'knownCallSiteCount')

]

{ #category : #testing }
TruffleSqueakTest >> testLayoutStatistics [
	[ TruffleSqueakUtilities layoutStatistics ] on: Error do: [ :e | self fail: e ]
]

{ #category : #testing }
TruffleSqueakTest >> testVMIntrospection [
	| testObject metaObject metaObjectParents squeakHashAndBits |
	testObject := SmalltalkImage vmObject.
	"Every Java object understands hashCode"
	self assert: (Interop fitsInLong: testObject hashCode).
	"Ensure that class has a layout"
	self assert: testObject hasLayout.
	"Traverse class and unwrap object"
	self assert: 'Object' equals: testObject getSuperclass toString asString.
	"Allocate Object[]"
	self assert: 10 equals: (testObject getOtherPointers getClass new: 10) size.
	"Test inst vars"
	self assert: (testObject allInstVarNames includesAllOf: #('squeakClass' 'squeakHashAndBits' 'superclass' 'methodDict')).
	self deny: (testObject allInstVarNames includesAnyOf: #('clone' 'become' 'finalize' 'object0')).
	"Read and write inst vars"
	squeakHashAndBits := testObject squeakHashAndBits.
	self assert: (testObject squeakHashAndBits: (Java asInteger: 42)) = 42.
	self assert: testObject squeakHashAndBits = 42.
	testObject squeakHashAndBits: (Java asInteger: squeakHashAndBits).
	
	"Meta Object API"
	self assert: (Interop hasMetaObject: testObject).
	metaObject := Interop getMetaObject: testObject.
	self assert: (Interop isMetaObject: metaObject).
	self assert: 'ClassObject' equals: (Interop getMetaSimpleName: metaObject) asString.
	metaObjectParents := Interop getMetaParents: metaObject.
	self assert: 1 equals: metaObjectParents size.
	self assert: 'AbstractSqueakObjectWithClassAndHash' equals: (Interop getMetaSimpleName: (metaObjectParents at: 1)) asString.
	self assert: (Interop isMetaInstance: metaObject instance: testObject).	

]
