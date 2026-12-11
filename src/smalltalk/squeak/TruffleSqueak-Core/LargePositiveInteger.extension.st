Extension { #name : #LargePositiveInteger }

{ #category : #'*TruffleSqueak-Core-number' }
LargePositiveInteger >> interopAsBigInteger [
	^ Java asBigInteger: self
]

{ #category : #'*TruffleSqueak-Core-number' }
LargePositiveInteger >> interopFitsInBigInteger [
	^ true
]
