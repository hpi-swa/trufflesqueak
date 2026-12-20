testing
testVMIntrospection
	| testObject metaObject metaObjectParents format |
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
	self assert: (testObject allInstVarNames includesAllOf: #('squeakClass' 'format' 'superclass' 'methodDict')).
	self deny: (testObject allInstVarNames includesAnyOf: #('clone' 'become' 'finalize' 'object0' 'squeakHashAndBits')).
	"Read and write inst vars"
	format := testObject format.
	self assert: (testObject format: 42) = 42.
	self assert: testObject format = 42.
	testObject format: format.
	
	"Meta Object API"
	self assert: (Interop hasMetaObject: testObject).
	metaObject := Interop getMetaObject: testObject.
	self assert: (Interop isMetaObject: metaObject).
	self assert: 'ClassObject' equals: (Interop getMetaSimpleName: metaObject) asString.
	metaObjectParents := Interop getMetaParents: metaObject.
	self assert: 1 equals: metaObjectParents size.
	self assert: 'AbstractSqueakObjectWithClassAndHash' equals: (Interop getMetaSimpleName: (metaObjectParents at: 1)) asString.
	self assert: (Interop isMetaInstance: metaObject instance: testObject).	
