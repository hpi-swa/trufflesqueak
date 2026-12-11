Class {
	#name : #CallTargetBrowserPython,
	#superclass : #CallTargetBrowserRuby,
	#category : #'TruffleSqueak-Utilities'
}

{ #category : #helpers }
CallTargetBrowserPython class >> callTargetFor: aMethodName of: aModuleName [
	| vmObject |
	vmObject := (self methodFor: aMethodName of: aModuleName) vmObject.
	^ (vmObject respondsTo: #function) 
		ifTrue: [ (vmObject function respondsTo: #callTarget)
				ifTrue: [ vmObject function callTarget ]
				ifFalse: nil ]
		ifFalse: nil
]

{ #category : #helpers }
CallTargetBrowserPython class >> methodGetter [
	"MethodGetter := nil"
	^ MethodGetter ifNil: [ MethodGetter := Polyglot eval: #python string:
		'import sys; lambda mod_name, meth_name : getattr(sys.modules[str(mod_name)], str(meth_name))' ]
]

{ #category : #helpers }
CallTargetBrowserPython class >> methodListGetter [
	"MethodListGetter := nil"
	^ MethodListGetter ifNil: [ MethodListGetter := Polyglot eval: #python string:
		'import sys; lambda mod_name : [x for x in dir(sys.modules[str(mod_name)]) if x[0].islower()]' ]
]

{ #category : #toolbuilder }
CallTargetBrowserPython >> labelString [
	| label |
	label := 'CallTargetBrowser for GraalPython'.
	self selectedModuleName
		ifNotNil: [ :name | label := label, ': ', name ].
	^ label
]

{ #category : #toolbuilder }
CallTargetBrowserPython >> moduleAndClassList [
	^ ((Polyglot eval: #python string: 'import sys; list(sys.modules.keys())')
			asCollection collect: [ :ea | ea asString ]) sorted
]
