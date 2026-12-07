testing
testEagerBecomeUpdatesUnreferencedReceiver
	"The receiver array is only referenced by the send, see https://github.com/hpi-swa/trufflesqueak/issues/406"
	| object |
	object := Object new.
	self assert: #(42 42) equals: ({object. object} elementsForwardIdentityTo: {42. 42}).
	object := Object new.
	self assert: #(nil $a) equals: ({object. Object new} elementsForwardIdentityTo: {nil. $a})
