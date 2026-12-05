/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins.ffi;

import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SEMAPHORE;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SPECIAL_OBJECT;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectToObjectArrayCopyNode;
import de.hpi.swa.trufflesqueak.nodes.plugins.ffi.ThreadedFFI.FunctionDefinition;
import de.hpi.swa.trufflesqueak.nodes.plugins.ffi.ThreadedFFI.Type;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive5WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;

/**
 * Primitives of the foreign function interface of Pharo. In the Pharo VM, these primitives are
 * part of the VM itself and not of a plugin (see {@link #isVMPlugin()}).
 */
public final class ThreadedFFIPlugin extends AbstractPrimitiveFactoryHolder {
    public static final int TYPED_ACCESS_FIRST_INDEX = 600;
    public static final int TYPED_ACCESS_LAST_INDEX = 659;

    private static final int HANDLE_INDEX = 0;

    /* TFBasicType: handle, typeName, typeCode */
    private static final int BASIC_TYPE_CODE_INDEX = 2;
    /* TFStructType: handle, members, offsets */
    private static final int STRUCT_TYPE_MEMBERS_INDEX = 1;
    private static final int STRUCT_TYPE_OFFSETS_INDEX = 2;
    /* TFExternalFunction: handle, definition */
    private static final int EXTERNAL_FUNCTION_DEFINITION_INDEX = 1;

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return ThreadedFFIPluginFactory.getFactories();
    }

    @Override
    public boolean isVMPlugin() {
        return true;
    }

    private static NativeObject handleOf(final ThreadedFFI ffi, final Object object) {
        if (object instanceof final AbstractPointersObject pointersObject && pointersObject.size() > HANDLE_INDEX) {
            final Object handle = pointersObject.instVarAt0Slow(HANDLE_INDEX);
            if (ffi.isExternalAddress(handle)) {
                return (NativeObject) handle;
            }
        }
        throw PrimitiveFailed.BAD_ARGUMENT;
    }

    private static long getHandle(final ThreadedFFI ffi, final Object object) {
        return ThreadedFFI.readAddress(handleOf(ffi, object));
    }

    private static void setHandle(final ThreadedFFI ffi, final Object object, final long value) {
        ThreadedFFI.writeAddress(handleOf(ffi, object), value);
    }

    private static Object[] arrayElements(final Object object) {
        if (object instanceof final ArrayObject array) {
            return ArrayObjectToObjectArrayCopyNode.executeUncached(array);
        } else {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
    }

    /*
     * Types
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFillBasicType")
    protected abstract static class PrimFillBasicTypeNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doFill(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            if (receiver.size() <= BASIC_TYPE_CODE_INDEX || !(receiver.instVarAt0Slow(BASIC_TYPE_CODE_INDEX) instanceof final Long typeCode)) {
                throw PrimitiveFailed.BAD_RECEIVER;
            }
            setHandle(ffi, receiver, ThreadedFFI.basicTypeHandle(typeCode));
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = {"primitiveTypeByteSize", "primitiveStructByteSize"})
    protected abstract static class PrimTypeByteSizeNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final long doSize(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            return ffi.typeForHandle(getHandle(ffi, receiver)).getByteSize();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveInitializeStructType")
    protected abstract static class PrimInitializeStructTypeNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doInitialize(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            if (receiver.size() <= STRUCT_TYPE_OFFSETS_INDEX) {
                throw PrimitiveFailed.BAD_RECEIVER;
            }
            final Object[] members = arrayElements(receiver.instVarAt0Slow(STRUCT_TYPE_MEMBERS_INDEX));
            if (!(receiver.instVarAt0Slow(STRUCT_TYPE_OFFSETS_INDEX) instanceof final ArrayObject offsets) || members.length < 1 || ArrayObjectSizeNode.executeUncached(offsets) != members.length) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            final Type[] memberTypes = new Type[members.length];
            for (int i = 0; i < members.length; i++) {
                memberTypes[i] = ffi.typeForHandle(getHandle(ffi, members[i]));
            }
            final long handle = ffi.defineStructType(memberTypes);
            setHandle(ffi, receiver, handle);
            final long[] memberOffsets = ffi.typeForHandle(handle).getMemberOffsets();
            final Object[] offsetObjects = new Object[memberOffsets.length];
            for (int i = 0; i < memberOffsets.length; i++) {
                offsetObjects[i] = memberOffsets[i];
            }
            offsets.setStorage(offsetObjects);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFreeStruct")
    protected abstract static class PrimFreeStructNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doFree(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            ffi.freeStructType(getHandle(ffi, receiver));
            setHandle(ffi, receiver, 0);
            return receiver;
        }
    }

    /*
     * Function definitions
     */

    private static Object defineFunction(final SqueakImageContext image, final AbstractPointersObject receiver, final Object parameterHandles, final Object returnTypeHandle,
                    final int numFixedArgumentsOrNegative) {
        final ThreadedFFI ffi = image.getThreadedFFI();
        final Object[] handles = arrayElements(parameterHandles);
        final Type[] parameterTypes = new Type[handles.length];
        for (int i = 0; i < handles.length; i++) {
            parameterTypes[i] = ffi.typeForHandle(ffi.readAddressOrFail(handles[i]));
        }
        final Type returnType = ffi.typeForHandle(ffi.readAddressOrFail(returnTypeHandle));
        setHandle(ffi, receiver, ffi.defineFunction(parameterTypes, returnType, numFixedArgumentsOrNegative));
        return receiver;
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDefineFunction")
    protected abstract static class PrimDefineFunction2Node extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doDefine(final AbstractPointersObject receiver, final ArrayObject parameterHandles, final NativeObject returnTypeHandle,
                        @Bind final SqueakImageContext image) {
            return defineFunction(image, receiver, parameterHandles, returnTypeHandle, -1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDefineFunction")
    protected abstract static class PrimDefineFunction3Node extends AbstractPrimitiveNode implements Primitive3WithFallback {
        /* The ABI is ignored, the default ABI of the platform is used. */
        @Specialization
        @TruffleBoundary
        protected static final Object doDefine(final AbstractPointersObject receiver, final ArrayObject parameterHandles, final NativeObject returnTypeHandle,
                        @SuppressWarnings("unused") final long abi,
                        @Bind final SqueakImageContext image) {
            return defineFunction(image, receiver, parameterHandles, returnTypeHandle, -1);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDefineVariadicFunction")
    protected abstract static class PrimDefineVariadicFunction3Node extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "numFixedArguments >= 0")
        @TruffleBoundary
        protected static final Object doDefine(final AbstractPointersObject receiver, final ArrayObject parameterHandles, final NativeObject returnTypeHandle, final long numFixedArguments,
                        @Bind final SqueakImageContext image) {
            return defineFunction(image, receiver, parameterHandles, returnTypeHandle, (int) numFixedArguments);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveDefineVariadicFunction")
    protected abstract static class PrimDefineVariadicFunction4Node extends AbstractPrimitiveNode implements Primitive4WithFallback {
        @Specialization(guards = "numFixedArguments >= 0")
        @TruffleBoundary
        protected static final Object doDefine(final AbstractPointersObject receiver, final ArrayObject parameterHandles, final NativeObject returnTypeHandle, final long numFixedArguments,
                        @SuppressWarnings("unused") final long abi,
                        @Bind final SqueakImageContext image) {
            return defineFunction(image, receiver, parameterHandles, returnTypeHandle, (int) numFixedArguments);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFreeDefinition")
    protected abstract static class PrimFreeDefinitionNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doFree(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            ffi.freeDefinition(getHandle(ffi, receiver));
            setHandle(ffi, receiver, 0);
            return receiver;
        }
    }

    /*
     * Callbacks
     */

    private static Object registerCallback(final SqueakImageContext image, final AbstractPointersObject receiver) {
        final ThreadedFFI ffi = image.getThreadedFFI();
        if (receiver.size() <= ThreadedFFI.CALLBACK_RETURN_TYPE_HANDLER_INDEX) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        final Object[] parameterTypeObjects = arrayElements(receiver.instVarAt0Slow(ThreadedFFI.CALLBACK_PARAMETER_HANDLERS_INDEX));
        final Type[] parameterTypes = new Type[parameterTypeObjects.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            parameterTypes[i] = ffi.typeForHandle(getHandle(ffi, parameterTypeObjects[i]));
        }
        final Type returnType = ffi.typeForHandle(getHandle(ffi, receiver.instVarAt0Slow(ThreadedFFI.CALLBACK_RETURN_TYPE_HANDLER_INDEX)));
        final Object callbackData = receiver.instVarAt0Slow(ThreadedFFI.CALLBACK_DATA_INDEX);
        if (!ffi.isExternalAddress(callbackData)) {
            throw PrimitiveFailed.BAD_ARGUMENT;
        }
        final long address = ffi.registerCallback(receiver, parameterTypes, returnType);
        setHandle(ffi, receiver, address);
        /* The image identifies the callback by this address and unregisters it with it. */
        ThreadedFFI.writeAddress((NativeObject) callbackData, address);
        return receiver;
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveRegisterCallback")
    protected abstract static class PrimRegisterCallback1Node extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doRegister(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            return registerCallback(image, receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveRegisterCallback")
    protected abstract static class PrimRegisterCallback2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doRegister(final AbstractPointersObject receiver, @SuppressWarnings("unused") final Object debugString,
                        @Bind final SqueakImageContext image) {
            return registerCallback(image, receiver);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveUnregisterCallback")
    protected abstract static class PrimUnregisterCallbackNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doUnregister(final Object receiver, final NativeObject callbackHandle,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            ffi.unregisterCallback(ffi.readAddressOrFail(callbackHandle));
            return receiver;
        }
    }

    /*
     * Callbacks are executed directly when their function is called (see ThreadedFFI.Callback), so
     * that the queue of pending callbacks is always empty.
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveInitilizeCallbacks")
    protected abstract static class PrimInitializeCallbacksNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected static final Object doInitialize(final Object receiver, @SuppressWarnings("unused") final long semaphoreIndex) {
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveReadNextCallback")
    protected abstract static class PrimReadNextCallbackNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doRead(@SuppressWarnings("unused") final Object receiver) {
            return NilObject.SINGLETON;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveCallbackReturn")
    protected abstract static class PrimCallbackReturnNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final boolean doReturn(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.TRUE;
        }
    }

    /*
     * Calls
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSameThreadCallout")
    protected abstract static class PrimSameThreadCalloutNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doCall(final Object receiver, final AbstractPointersObject externalFunction, final ArrayObject arguments,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            if (externalFunction.size() <= EXTERNAL_FUNCTION_DEFINITION_INDEX) {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            final long functionAddress = getHandle(ffi, externalFunction);
            final FunctionDefinition definition = ffi.definitionForHandle(getHandle(ffi, externalFunction.instVarAt0Slow(EXTERNAL_FUNCTION_DEFINITION_INDEX)));
            return ffi.call(functionAddress, definition, arrayElements(arguments), receiver);
        }
    }

    /*
     * Workers run calls on another thread in the Pharo VM and signal a semaphore when a call has
     * returned. Here, the calls run on the calling thread and their results are kept until the image
     * asks for them.
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveCreateWorker")
    protected abstract static class PrimCreateWorkerNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        private static final long WORKER_HANDLE = 0x5300_0000_0000_0000L;

        @Specialization
        @TruffleBoundary
        protected static final Object doCreate(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            setHandle(image.getThreadedFFI(), receiver, WORKER_HANDLE);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveReleaseWorker")
    protected abstract static class PrimReleaseWorkerNode extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doRelease(final AbstractPointersObject receiver,
                        @Bind final SqueakImageContext image) {
            setHandle(image.getThreadedFFI(), receiver, 0);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveWorkerCallout")
    protected abstract static class PrimWorkerCalloutNode extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "semaphoreIndex >= 0")
        @TruffleBoundary
        protected static final Object doCall(final Object receiver, final AbstractPointersObject externalFunction, final ArrayObject arguments, final long semaphoreIndex,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            if (externalFunction.size() <= EXTERNAL_FUNCTION_DEFINITION_INDEX) {
                throw PrimitiveFailed.BAD_ARGUMENT;
            }
            final long functionAddress = getHandle(ffi, externalFunction);
            final FunctionDefinition definition = ffi.definitionForHandle(getHandle(ffi, externalFunction.instVarAt0Slow(EXTERNAL_FUNCTION_DEFINITION_INDEX)));
            final long task = ffi.addWorkerResult(ffi.call(functionAddress, definition, arrayElements(arguments), receiver));
            signalSemaphore(image, (int) semaphoreIndex);
            return ffi.newExternalAddress(task);
        }

        /*
         * The image waits for the semaphore right after this primitive. Signal it immediately if no
         * process is waiting yet, so that the image does not depend on the next interrupt check.
         */
        private static void signalSemaphore(final SqueakImageContext image, final int semaphoreIndex) {
            if (image.getSpecialObject(SPECIAL_OBJECT.EXTERNAL_OBJECTS_ARRAY) instanceof final ArrayObject externalObjects && externalObjects.isObjectType() &&
                            0 < semaphoreIndex && semaphoreIndex <= externalObjects.getObjectLength() &&
                            externalObjects.getObject(semaphoreIndex - 1) instanceof final PointersObject semaphore && semaphore.getSqueakClass().instancesAreSemaphores() &&
                            semaphore.isEmptyList(AbstractPointersObjectReadNode.getUncached())) {
                final long excessSignals = AbstractPointersObjectReadNode.getUncached().executeLong(semaphore, SEMAPHORE.EXCESS_SIGNALS);
                AbstractPointersObjectWriteNode.getUncached().execute(semaphore, SEMAPHORE.EXCESS_SIGNALS, excessSignals + 1);
            } else {
                image.interrupt.signalSemaphoreWithIndex(semaphoreIndex);
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveWorkerExtractReturnValue")
    protected abstract static class PrimWorkerExtractReturnValueNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doExtract(@SuppressWarnings("unused") final Object receiver, final NativeObject task,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            return ffi.removeWorkerResult(ffi.readAddressOrFail(task));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetSameThreadRunnerAddress")
    protected abstract static class PrimGetSameThreadRunnerAddressNode extends AbstractPrimitiveNode implements Primitive0 {
        private static final long SAME_THREAD_RUNNER_HANDLE = 0x5200_0000_0000_0000L;

        @Specialization
        @TruffleBoundary
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image) {
            return image.getThreadedFFI().newExternalAddress(SAME_THREAD_RUNNER_HANDLE);
        }
    }

    /*
     * Symbols and memory
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveLoadSymbolFromModule")
    protected abstract static class PrimLoadSymbolFromModuleNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "symbol.isByteType()")
        @TruffleBoundary
        protected static final Object doLoad(@SuppressWarnings("unused") final Object receiver, final NativeObject symbol, @SuppressWarnings("unused") final NilObject module,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            return ffi.newExternalAddress(ffi.loadSymbol(ThreadedFFI.utf8String(symbol), null));
        }

        @Specialization(guards = {"symbol.isByteType()", "module.isByteType()"})
        @TruffleBoundary
        protected static final Object doLoad(@SuppressWarnings("unused") final Object receiver, final NativeObject symbol, final NativeObject module,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            return ffi.newExternalAddress(ffi.loadSymbol(ThreadedFFI.utf8String(symbol), ThreadedFFI.utf8String(module)));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFFIAllocate")
    protected abstract static class PrimFFIAllocateNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "byteSize >= 0")
        @TruffleBoundary
        protected static final Object doAllocate(@SuppressWarnings("unused") final Object receiver, final long byteSize,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            final long address = ffi.allocate(byteSize);
            if (address == 0) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            return ffi.newExternalAddress(address);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFFIFree")
    protected abstract static class PrimFFIFreeNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doFree(@SuppressWarnings("unused") final Object receiver, final NativeObject externalAddress,
                        @Bind final SqueakImageContext image) {
            final ThreadedFFI ffi = image.getThreadedFFI();
            final long address = ffi.readAddressOrFail(externalAddress);
            if (address == 0 || (address & Long.BYTES - 1) != 0) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            ffi.free(address);
            ThreadedFFI.writeAddress(externalAddress, 0);
            return externalAddress;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveCopyFromTo")
    protected abstract static class PrimCopyFromToNode extends AbstractPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "byteSize >= 0")
        @TruffleBoundary
        protected static final Object doCopy(final Object receiver, final NativeObject from, final NativeObject to, final long byteSize,
                        @Bind final SqueakImageContext image) {
            image.getThreadedFFI().copy(from, to, byteSize);
            return receiver;
        }
    }

    /* The receiver is the FFI backend, the first argument is a bytes object or an ExternalAddress. */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFFIIntegerAt")
    protected abstract static class PrimFFIIntegerAtNode extends AbstractPrimitiveNode implements Primitive4WithFallback {
        @Specialization(guards = "byteOffset >= 1")
        @TruffleBoundary
        protected static final Object doAt(@SuppressWarnings("unused") final Object receiver, final NativeObject object, final long byteOffset, final long byteSize, final boolean isSigned,
                        @Bind final SqueakImageContext image) {
            return image.getThreadedFFI().integerAt(object, byteOffset - 1, byteSize, isSigned);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveFFIIntegerAtPut")
    protected abstract static class PrimFFIIntegerAtPutNode extends AbstractPrimitiveNode implements Primitive5WithFallback {
        @Specialization(guards = "byteOffset >= 1")
        @TruffleBoundary
        protected static final Object doAtPut(@SuppressWarnings("unused") final Object receiver, final NativeObject object, final long byteOffset, final Object value, final long byteSize,
                        final boolean isSigned,
                        @Bind final SqueakImageContext image) {
            return image.getThreadedFFI().integerAtPut(object, byteOffset - 1, value, byteSize, isSigned);
        }
    }

    /*
     * Pinned objects
     */

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetAddressOfOOP")
    protected abstract static class PrimGetAddressOfOOPNode extends AbstractPrimitiveNode implements Primitive1 {
        @Specialization
        @TruffleBoundary
        protected static final long doGet(@SuppressWarnings("unused") final Object receiver, final Object object,
                        @Bind final SqueakImageContext image) {
            return image.getThreadedFFI().addressOfPinnedObject(object);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveGetObjectFromAddress")
    protected abstract static class PrimGetObjectFromAddressNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final Object doGet(@SuppressWarnings("unused") final Object receiver, final long address,
                        @Bind final SqueakImageContext image) {
            return image.getThreadedFFI().pinnedObjectAt(address);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 183)
    protected abstract static class PrimIsPinnedNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        @TruffleBoundary
        protected static final boolean doIsPinned(final Object receiver,
                        @Bind final SqueakImageContext image) {
            return BooleanObject.wrap(image.hasThreadedFFI() && image.getThreadedFFI().isPinned(receiver));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 184)
    protected abstract static class PrimPinNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary
        protected static final boolean doPin(final Object receiver, final boolean pinned,
                        @Bind final SqueakImageContext image) {
            return BooleanObject.wrap(image.getThreadedFFI().setPinned(receiver, pinned));
        }
    }

    /*
     * Typed memory access (primitives 600-659): load and store, on bytes objects and on external
     * addresses. Offsets are zero-based.
     */

    public static AbstractPrimitiveNode createTypedAccessNode(final int primitiveIndex, final int numReceiverAndArguments) {
        final int relativeIndex = primitiveIndex - TYPED_ACCESS_FIRST_INDEX;
        final int accessType = relativeIndex % ThreadedFFI.NUM_ACCESS_TYPES;
        final boolean isStore = relativeIndex / ThreadedFFI.NUM_ACCESS_TYPES % 2 == 1;
        final boolean onExternalAddress = relativeIndex >= 2 * ThreadedFFI.NUM_ACCESS_TYPES;
        if (isStore && numReceiverAndArguments == 3) {
            return ThreadedFFIPluginFactory.PrimTypedStoreNodeGen.create(accessType, onExternalAddress);
        } else if (!isStore && numReceiverAndArguments == 2) {
            return ThreadedFFIPluginFactory.PrimTypedLoadNodeGen.create(accessType, onExternalAddress);
        } else {
            return null;
        }
    }

    private static void checkTypedAccessReceiver(final ThreadedFFI ffi, final NativeObject receiver, final boolean onExternalAddress) {
        if (!receiver.isByteType() || onExternalAddress != ffi.isExternalAddress(receiver)) {
            throw PrimitiveFailed.BAD_RECEIVER;
        }
    }

    protected abstract static class PrimTypedLoadNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        private final int accessType;
        private final boolean onExternalAddress;

        protected PrimTypedLoadNode(final int accessType, final boolean onExternalAddress) {
            this.accessType = accessType;
            this.onExternalAddress = onExternalAddress;
        }

        @Specialization(guards = "offset >= 0")
        @TruffleBoundary
        protected final Object doLoad(final NativeObject receiver, final long offset) {
            final ThreadedFFI ffi = getContext().getThreadedFFI();
            checkTypedAccessReceiver(ffi, receiver, onExternalAddress);
            return ffi.load(receiver, offset, accessType);
        }
    }

    protected abstract static class PrimTypedStoreNode extends AbstractPrimitiveNode implements Primitive2WithFallback {
        private final int accessType;
        private final boolean onExternalAddress;

        protected PrimTypedStoreNode(final int accessType, final boolean onExternalAddress) {
            this.accessType = accessType;
            this.onExternalAddress = onExternalAddress;
        }

        @Specialization(guards = "offset >= 0")
        @TruffleBoundary
        protected final Object doStore(final NativeObject receiver, final long offset, final Object value) {
            final ThreadedFFI ffi = getContext().getThreadedFFI();
            checkTypedAccessReceiver(ffi, receiver, onExternalAddress);
            return ffi.store(receiver, offset, accessType, value);
        }
    }
}
