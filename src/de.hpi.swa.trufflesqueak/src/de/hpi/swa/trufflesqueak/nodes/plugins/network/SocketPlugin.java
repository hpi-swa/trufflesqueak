/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins.network;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.network.SqueakOpaqueSocketAddress.AddressInfo;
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
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive7WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public final class SocketPlugin extends AbstractPrimitiveFactoryHolder {
    protected abstract static class AbstractNetworkPrimitiveNode extends AbstractPrimitiveNode {
        protected final Resolver getResolver() {
            return getContext().squeakSocketContext.getResolver();
        }

        protected final SqueakSocketContext getSocketContext() {
            return getContext().squeakSocketContext;
        }

        /* Concatenates behind a boundary to keep string building out of compiled code. */
        @TruffleBoundary
        protected static final void logFiner(final String message, final Object value) {
            LogUtils.SOCKET.finer(message + value);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveHasSocketAccess")
    protected abstract static class PrimHasSocketAccessNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected boolean hasSocketAccess(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.wrap(getSocketContext().hasSocketAccess());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveInitializeNetwork")
    protected abstract static class PrimInitializeNetwork1Node extends AbstractNetworkPrimitiveNode implements Primitive1 {
        @Specialization
        protected final Object doWork(final Object receiver, final long resolverSemaIndex) {
            getResolver().initialize();
            if (resolverSemaIndex > 0) {
                final int semaIndex = (int) resolverSemaIndex;
                final SqueakImageContext image = getContext();
                getResolver().setStatusChangeCallback(() -> image.interrupt.signalSemaphoreWithIndex(semaIndex));
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverLocalAddress")
    protected abstract static class PrimResolverLocalAddressNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        /** Return the local address of this host. */
        @Specialization
        protected final AbstractSqueakObject doWork(@SuppressWarnings("unused") final Object receiver) {
            // Legacy primitive assumes IPv4
            final byte[] address = getResolver().getLoopbackInetAddress(SqueakSocketContext.SQ_FAMILY_INET4).getAddress();
            if (LogUtils.SOCKET.isLoggable(Level.FINER)) {
                logFiner("Local Address: ", SqueakOpaqueSocketAddress.getIpAddressString(address, getSocketContext().getSessionID()));
            }
            return getContext().asByteArray(address);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverHostNameResult")
    protected abstract static class PrimResolverHostNameResultNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "targetString.isByteType()")
        protected final Object doResult(@SuppressWarnings("unused") final Object receiver, final NativeObject targetString) {
            final byte[] localHostName = getSocketContext().getLocalHostName();
            if (targetString.getByteLength() < localHostName.length) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            UnsafeUtils.copyBytes(localHostName, 0, targetString.getByteStorage(), 0, localHostName.length);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverHostNameSize")
    protected abstract static class PrimResolverHostNameSizeNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doSize(@SuppressWarnings("unused") final Object receiver) {
            return getSocketContext().getLocalHostName().length;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfo")
    protected abstract static class PrimResolverGetAddressInfoNode extends AbstractNetworkPrimitiveNode implements Primitive6WithFallback {
        @Specialization
        protected final Object doWork(final Object receiver, final Object hostName, final Object servName, final long flags, final long family, final long type, final long protocol) {
            final String host = (hostName instanceof NativeObject no && no.isByteType()) ? no.asStringFromUtf8Unsafe() : null;
            final String serv = (servName instanceof NativeObject no && no.isByteType()) ? no.asStringFromUtf8Unsafe() : null;

            getResolver().setGlobalAddressInfoResult(host, serv, (int) flags, (int) family, (int) type, (int) protocol);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoSize")
    protected abstract static class PrimResolverGetAddressInfoSizeNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doSize(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getGlobalAddressInfoSize();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoFamily")
    protected abstract static class PrimResolverGetAddressInfoFamilyNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doFamily(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getGlobalAddressInfoFamily();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoType")
    protected abstract static class PrimResolverGetAddressInfoTypeNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doType(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getGlobalAddressInfoType();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoProtocol")
    protected abstract static class PrimResolverGetAddressInfoProtocolNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doProtocol(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getGlobalAddressInfoProtocol();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoResult")
    protected abstract static class PrimResolverGetAddressInfoResultNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "socketAddress.isByteType()")
        protected final Object doResult(final Object receiver, final NativeObject socketAddress) {
            final byte[] bytes = getResolver().getGlobalAddressInfoResultBytes();
            if (bytes == null) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            final byte[] buffer = socketAddress.getByteStorage();
            if (buffer.length < bytes.length) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            System.arraycopy(bytes, 0, buffer, 0, bytes.length);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetAddressInfoNext")
    protected abstract static class PrimResolverGetAddressInfoNextNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final Object doNext(@SuppressWarnings("unused") final Object receiver) {
            return BooleanObject.wrap(getResolver().advanceGlobalAddressInfo());
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetNameInfo")
    protected abstract static class PrimResolverGetNameInfoNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doWork(final Object receiver, final NativeObject address, final long flags) {
            getResolver().getNameInfo(address.getByteStorage(), (int) flags);
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetNameInfoHostSize")
    protected abstract static class PrimResolverGetNameInfoHostSizeNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doSize(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getNameInfoHostSize();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetNameInfoHostResult")
    protected abstract static class PrimResolverGetNameInfoHostResultNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "targetString.isByteType()")
        protected final Object doResult(final Object receiver, final NativeObject targetString) {
            final byte[] bytes = getResolver().getNameInfoHostResult();
            System.arraycopy(bytes, 0, targetString.getByteStorage(), 0, Math.min(bytes.length, targetString.getByteLength()));
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetNameInfoServiceSize")
    protected abstract static class PrimResolverGetNameInfoServiceSizeNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        @Specialization
        protected final long doSize(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getNameInfoServiceSize();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverGetNameInfoServiceResult")
    protected abstract static class PrimResolverGetNameInfoServiceResultNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "targetString.isByteType()")
        protected final Object doResult(final Object receiver, final NativeObject targetString) {
            final byte[] bytes = getResolver().getNameInfoServiceResult();
            System.arraycopy(bytes, 0, targetString.getByteStorage(), 0, Math.min(bytes.length, targetString.getByteLength()));
            return receiver;
        }
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private static SqueakSocket getSocketOrPrimFail(final PointersObject socketHandle) {
        final Object socket = socketHandle.getHiddenObject();
        if (socket instanceof final SqueakSocket o) {
            return o;
        } else {
            throw PrimitiveFailed.andTransferToInterpreter();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketLocalPort")
    protected abstract static class PrimSocketLocalPortNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Return the local port for this socket, or zero if no port has yet been assigned. */
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doLocalPort(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getSocketOrPrimFail(sd).getLocalPort();
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Retrieving local port failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketLocalAddressResult")
    protected abstract static class PrimSocketLocalAddressResultNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doResult(final Object receiver, final PointersObject sd, final NativeObject address) {
            try {
                final InetSocketAddress localAddr = getSocketOrPrimFail(sd).getLocalSocketAddress();
                final AddressInfo info = new AddressInfo(localAddr.getAddress(), localAddr.getPort(), 0, 0, 0);
                final byte[] opaqueBytes = info.toSockaddrBytes(getSocketContext().getSessionID());
                final byte[] buffer = address.getByteStorage();
                if (buffer.length < opaqueBytes.length) {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
                System.arraycopy(opaqueBytes, 0, buffer, 0, opaqueBytes.length);
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketRemoteAddressResult")
    protected abstract static class PrimSocketRemoteAddressResultNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doResult(final Object receiver, final PointersObject sd, final NativeObject address) {
            try {
                final InetSocketAddress remoteAddr = getSocketOrPrimFail(sd).getRemoteSocketAddress();
                if (remoteAddr == null) {
                    throw PrimitiveFailed.andTransferToInterpreter(); // Match OSVM behavior: fail the result primitive
                }
                final AddressInfo info = new AddressInfo(remoteAddr.getAddress(), remoteAddr.getPort(), 0, 0, 0);
                final byte[] opaqueBytes = info.toSockaddrBytes(getSocketContext().getSessionID());
                final byte[] buffer = address.getByteStorage();
                if (buffer.length < opaqueBytes.length) {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
                System.arraycopy(opaqueBytes, 0, buffer, 0, opaqueBytes.length);
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketBindTo")
    protected abstract static class PrimSocketBindToNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doBind(final Object receiver, final PointersObject sd, final NativeObject address) {
            try {
                final InetSocketAddress socketAddress = SqueakOpaqueSocketAddress.unpack(address.getByteStorage(), getSocketContext().getSessionID());
                getSocketOrPrimFail(sd).bindTo(socketAddress.getAddress().getHostAddress(), socketAddress.getPort());
            } catch (final Exception e) {
                LogUtils.SOCKET.log(Level.FINE, "Socket bindTo failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketBindToPort")
    protected abstract static class PrimSocketBindToPortNode extends AbstractNetworkPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doBind(final Object receiver, final PointersObject sd, final NativeObject address, final long port) {
            try {
                final SqueakSocket socket = getSocketOrPrimFail(sd);
                final String host = SqueakOpaqueSocketAddress.getIpAddressString(address.getByteStorage(), getSocketContext().getSessionID());
                socket.bindTo(host, (int) port);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Socket bindToPort failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketListenOnPort")
    protected abstract static class PrimSocketListenOnPortNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final Object doListen(final Object receiver, final PointersObject sd, final long port) {
            try {
                getSocketOrPrimFail(sd).listenOn(null, port, 1L);
            } catch (final IOException e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketListenWithBacklog")
    protected abstract static class PrimSocketListenWithBacklogNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final Object doListen(final Object receiver, final PointersObject sd, final long backlog) {
            try {
                getSocketOrPrimFail(sd).listenBacklog(backlog);
            } catch (final IOException e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketListenWithOrWithoutBacklog")
    protected abstract static class PrimSocketListenWithOrWithoutBacklog3Node extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        /**
         * Listen for a connection on the given port. This is an asynchronous call; query the socket
         * status to discover if and when the connection is actually completed.
         */
        @Specialization
        protected static final Object doListen(final Object receiver,
                        final PointersObject sd,
                        final long port) {
            try {
                listenOn(sd, port);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Listen failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void listenOn(final PointersObject sd, final long port) throws IOException {
            getSocketOrPrimFail(sd).listenOn(null, port, 0L);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketListenWithOrWithoutBacklog")
    protected abstract static class PrimSocketListenWithOrWithoutBacklog4Node extends AbstractNetworkPrimitiveNode implements Primitive3WithFallback {
        /**
         * Set up the socket to listen on the given port. Will be used in conjunction with #accept
         * only.
         */
        @Specialization
        protected static final Object doListen(final Object receiver,
                        final PointersObject sd,
                        final long port,
                        final long backlogSize) {
            try {
                listenOn(sd, port, backlogSize);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Listen failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void listenOn(final PointersObject sd, final long port, final long backlogSize) throws IOException {
            getSocketOrPrimFail(sd).listenOn(null, port, backlogSize);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketListenOnPortBacklogInterface")
    protected abstract static class PrimSocketListenOnPortBacklogInterfaceNode extends AbstractNetworkPrimitiveNode implements Primitive4WithFallback {
        /**
         * Set up the socket to listen on the given port. Will be used in conjunction with #accept
         * only.
         */
        @Specialization(guards = "interfaceAddress.isByteType()")
        protected final Object doListen(final Object receiver, final PointersObject sd, final long port, final long backlogSize, final NativeObject interfaceAddress) {
            try {
                final String ifaceStr = SqueakOpaqueSocketAddress.getIpAddressString(interfaceAddress.getByteStorage(), getSocketContext().getSessionID());
                listenOn(sd, ifaceStr, port, backlogSize);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Listen failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static void listenOn(final PointersObject sd, final String address, final long port, final long backlogSize) throws IOException {
            getSocketOrPrimFail(sd).listenOn(address, port, backlogSize);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketSetOptions")
    protected abstract static class PrimSocketSetOptionsNode extends AbstractNetworkPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "option.isByteType()")
        protected final ArrayObject doSet(@SuppressWarnings("unused") final Object receiver, final PointersObject sd, final NativeObject option, final NativeObject value) {
            return setSocketOption(getContext(), getSocketOrPrimFail(sd), option.asStringFromUtf8Unsafe(), value.asStringFromUtf8Unsafe());
        }

        @TruffleBoundary
        private static ArrayObject setSocketOption(final SqueakImageContext image, final SqueakSocket socket, final String option, final String value) {
            try {
                if (socket.supportsOption(option)) {
                    socket.setOption(option, value);
                    return image.asArrayOfObjects(0L, image.asUtf8ByteString(value));
                }
            } catch (final Exception e) {
                // Safely absorb UnsupportedOperationException for options like SO_REUSEPORT on Mac
            }
            return image.asArrayOfObjects(1L, image.asUtf8ByteString("0"));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketConnectTo")
    protected abstract static class PrimSocketConnectToNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doConnect(final Object receiver, final PointersObject sd, final NativeObject address) {
            try {
                final InetSocketAddress socketAddress = SqueakOpaqueSocketAddress.unpack(address.getByteStorage(), getSocketContext().getSessionID());
                getSocketOrPrimFail(sd).connectTo(socketAddress.getAddress().getHostAddress(), socketAddress.getPort());
            } catch (final Exception e) {
                LogUtils.SOCKET.log(Level.FINE, "Socket connectTo failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketConnectToPort")
    protected abstract static class PrimSocketConnectToPortNode extends AbstractNetworkPrimitiveNode implements Primitive3WithFallback {
        @Specialization(guards = "hostAddress.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final long doConnectToPort(
                        @SuppressWarnings("unused") final Object receiver, final PointersObject sd,
                        final NativeObject hostAddress, final long port) {
            try {
                final SqueakSocket socket = getSocketOrPrimFail(sd);
                final String host = SqueakOpaqueSocketAddress.getIpAddressString(hostAddress.getByteStorage(), getSocketContext().getSessionID());
                socket.connectTo(host, (int) port);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Socket connect failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return 0L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketConnectionStatus")
    protected abstract static class PrimSocketConnectionStatusNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Return an integer reflecting the connection status of this socket. */
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doStatus(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getSocketOrPrimFail(sd).getStatus().id();
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Retrieving socket status failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketLocalAddressSize")
    protected abstract static class PrimSocketLocalAddressSizeNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doSize(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return SqueakOpaqueSocketAddress.getOpaqueAddressSize(getSocketOrPrimFail(sd).getLocalAddress());
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketRemoteAddressSize")
    protected abstract static class PrimSocketRemoteAddressSizeNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doSize(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                // Call getRemoteSocketAddress() directly to bypass the legacy wildcard synthesis
                final InetSocketAddress remote = getSocketOrPrimFail(sd).getRemoteSocketAddress();
                if (remote == null) {
                    return -1L; // Match OSVM behavior: return -1 when no peer exists
                }
                return SqueakOpaqueSocketAddress.getOpaqueAddressSize(remote.getAddress().getAddress());
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketAddressGetPort")
    protected abstract static class PrimSocketAddressGetPortNode extends AbstractNetworkPrimitiveNode implements Primitive0WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final long doGetPort(final NativeObject address) {
            try {
                return SqueakOpaqueSocketAddress.getPort(address.getByteStorage(), getSocketContext().getSessionID());
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketAddressSetPort")
    protected abstract static class PrimSocketAddressSetPortNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization(guards = "address.isByteType()")
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected final Object doSetPort(final NativeObject address, final long port) {
            try {
                SqueakOpaqueSocketAddress.setPort(address.getByteStorage(), (int) port, getSocketContext().getSessionID());
            } catch (final Exception e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return address;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketRemoteAddress")
    protected abstract static class PrimSocketRemoteAddressNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final AbstractSqueakObject doAddress(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getContext().asByteArray(getRemoteAddress(sd));
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Retrieving remote address failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static byte[] getRemoteAddress(final PointersObject sd) throws IOException {
            return getSocketOrPrimFail(sd).getRemoteAddress();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketRemotePort")
    protected abstract static class PrimSocketRemotePortNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doRemotePort(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getSocketOrPrimFail(sd).getRemotePort();
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Retrieving remote port failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketGetOptions")
    protected abstract static class PrimSocketGetOptionsNode extends AbstractNetworkPrimitiveNode implements Primitive2WithFallback {
        /**
         * Get some option information on this socket. Refer to the UNIX man pages for valid SO,
         * TCP, IP, UDP options. In case of doubt refer to the source code. TCP_NODELAY,
         * SO_KEEPALIVE are valid options for example returns an array containing the error code and
         * the option value.
         */
        @Specialization(guards = "option.isByteType()")
        protected final Object doGetOption(@SuppressWarnings("unused") final Object receiver, final PointersObject sd, final NativeObject option) {
            return getSocketOption(getContext(), getSocketOrPrimFail(sd), option.asStringFromUtf8Unsafe());
        }

        @TruffleBoundary
        private static ArrayObject getSocketOption(final SqueakImageContext image, final SqueakSocket socket, final String option) {
            try {
                if (socket.supportsOption(option)) {
                    return image.asArrayOfObjects(0L, image.asUtf8ByteString(socket.getOption(option)));
                }
            } catch (final Exception e) {
                // Safely absorb UnsupportedOperationException or IOExceptions for missing options like SO_REUSEPORT on Windows
            }
            return image.asArrayOfObjects(1L, image.asUtf8ByteString("0"));
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketReceiveDataAvailable")
    protected abstract static class PrimSocketReceiveDataAvailableNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Return true if there is data available to be read from this socket. */
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final boolean doDataAvailable(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            return getSocketOrPrimFail(sd).isDataAvailable();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketError")
    protected abstract static class PrimSocketErrorNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static long doWork(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getSocketOrPrimFail(sd).socketError;
            } catch (PrimitiveFailed e) {
                throw e;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketLocalAddress")
    protected abstract static class PrimSocketLocalAddressNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final AbstractSqueakObject doLocalAddress(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                return getContext().asByteArray(getLocalAddress(sd));
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Retrieving local address failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static byte[] getLocalAddress(final PointersObject sd) throws IOException {
            return getSocketOrPrimFail(sd).getLocalAddress();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketSendDataBufCount")
    protected abstract static class PrimSocketSendDataBufCountNode extends AbstractNetworkPrimitiveNode implements Primitive4WithFallback {
        /**
         * Send data to the remote host through the given socket starting with the given byte index
         * of the given byte array. The data sent is 'pushed' immediately. Return the number of
         * bytes of data actually sent; any remaining data should be re-submitted for sending after
         * the current send operation has completed. Note: In general, it may take several sendData
         * calls to transmit a large data array since the data is sent in send-buffer-sized chunks.
         * The size of the send buffer is determined when the socket is created.
         */
        @Specialization(guards = "buffer.isByteType()")
        protected static final long doCount(
                        @SuppressWarnings("unused") final Object receiver,
                        final PointersObject sd,
                        final NativeObject buffer,
                        final long startIndex,
                        final long count) {
            return sendData(sd, buffer.getByteStorage(), (int) startIndex - 1, (int) count);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long sendData(final PointersObject sd, final byte[] data, final int start, final int count) {
            return getSocketOrPrimFail(sd).sendData(data, start, count);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketSendUDPDataBufCount")
    protected abstract static class PrimSocketSendUDPDataBufCountNode extends AbstractNetworkPrimitiveNode implements Primitive6WithFallback {
        /**
         * Send data to the given host and port through the given connectionless socket. Return the
         * number of bytes sent. Like in the OpenSmalltalkVM, the host is a raw IP address (opaque
         * socket addresses are not accepted) and the remote address of the socket is left alone.
         */
        @Specialization(guards = {"buffer.isByteType()", "hostAddress.isByteType()", "startIndex >= 1", "count >= 0", "port >= 0", "port <= 65535"})
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final long doSend(@SuppressWarnings("unused") final Object receiver, final PointersObject sd, final NativeObject buffer, final NativeObject hostAddress, final long port,
                        final long startIndex, final long count) {
            final int byteLength = buffer.getByteLength();
            if (count > byteLength || startIndex - 1 > byteLength - count) {
                throw PrimitiveFailed.BAD_INDEX;
            }
            final SqueakSocket socket = getSocketOrPrimFail(sd);
            try {
                final InetSocketAddress target = new InetSocketAddress(InetAddress.getByAddress(hostAddress.getByteStorage()), (int) port);
                return socket.sendDatagram(buffer.getByteStorage(), (int) (startIndex - 1), (int) count, target);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Sending a datagram failed", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketReceiveUDPDataBufCount")
    protected abstract static class PrimSocketReceiveUDPDataBufCountNode extends AbstractNetworkPrimitiveNode implements Primitive4WithFallback {
        /**
         * Receive a datagram from the given connectionless socket into the given array starting at
         * the given index. Return an array with the number of bytes read, the address and the port
         * of the sender (zero if no datagram was available), and a flag that tells whether more
         * data is available.
         */
        @Specialization(guards = {"buffer.isByteType()", "startIndex >= 1", "count >= 0"})
        @TruffleBoundary(transferToInterpreterOnException = false)
        protected static final ArrayObject doReceive(@SuppressWarnings("unused") final Object receiver, final PointersObject sd, final NativeObject buffer, final long startIndex, final long count,
                        @Bind final SqueakImageContext image) {
            final int byteLength = buffer.getByteLength();
            if (count > byteLength || startIndex - 1 > byteLength - count) {
                throw PrimitiveFailed.BAD_INDEX;
            }
            final SqueakSocket socket = getSocketOrPrimFail(sd);
            final SqueakSocket.Datagram datagram;
            try {
                datagram = socket.receiveDatagram(buffer.getByteStorage(), (int) (startIndex - 1), (int) count);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Receiving a datagram failed", e);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            final InetSocketAddress sender = datagram.sender();
            final byte[] address = sender != null ? sender.getAddress().getAddress() : new byte[4];
            final long port = sender != null ? sender.getPort() : 0;
            /*
             * The flag is always false, like in the OpenSmalltalkVM: the rest of a datagram that
             * does not fit into count bytes is discarded and DatagramChannel does not report that.
             */
            return image.asArrayOfObjects((long) datagram.byteCount(), image.asByteArray(address), port, BooleanObject.FALSE);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketCloseConnection")
    protected abstract static class PrimSocketCloseConnectionNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Close the connection on the given port. The remote end is informed that this end has closed and will do no more sends. */
        @Specialization
        protected static final Object doClose(final Object receiver, final PointersObject sd) {
            try {
                getSocketOrPrimFail(sd).close();
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Closing socket failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketAbortConnection")
    protected abstract static class PrimSocketAbortConnectionNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Terminate the connection on the given socket immediately without sending a 'close' message to the remote end. */
        @Specialization
        protected static final Object doAbort(final Object receiver, final PointersObject sd) {
            try {
                getSocketOrPrimFail(sd).close();
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Aborting socket connection failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketSendDone")
    protected abstract static class PrimSocketSendDoneNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Return true if the most recent send operation on this socket has completed. */
        @Specialization
        protected static final Object doSendDone(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            return BooleanObject.wrap(isSendDone(sd));
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static boolean isSendDone(final PointersObject sd) {
            return getSocketOrPrimFail(sd).isSendDone();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketReceiveDataBufCount")
    protected abstract static class PrimSocketReceiveDataBufCountNode extends AbstractNetworkPrimitiveNode implements Primitive4WithFallback {
        /**
         * Receive data from the given socket into the given array starting at the given index.
         * Return the number of bytes read or zero if no data is available.
         */
        @Specialization(guards = "buffer.isByteType()")
        protected static final long doCount(
                        @SuppressWarnings("unused") final Object receiver, final PointersObject sd,
                        final NativeObject buffer, final long startIndex, final long count) {
            return receiveData(sd, buffer.getByteStorage(), (int) startIndex - 1, (int) count);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "buffer.isIntType()")
        protected static final long doCountInt(
                        final Object receiver, final PointersObject sd,
                        final NativeObject buffer, final long startIndex, final long count) {
            // TODO: not yet implemented
            throw PrimitiveFailed.andTransferToInterpreter();
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static long receiveData(final PointersObject sd, final byte[] data, final int start, final int count) {
            return getSocketOrPrimFail(sd).receiveData(data, start, count);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketDestroy")
    protected abstract static class PrimSocketDestroyNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /** Release the resources associated with this socket. */
        @Specialization
        protected static final long doDestroy(@SuppressWarnings("unused") final Object receiver, final PointersObject sd) {
            try {
                close(sd);
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Destroying socket failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return 0L;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketCreate3Semaphores")
    protected abstract static class PrimSocketCreate3SemaphoresNode extends AbstractNetworkPrimitiveNode implements Primitive7WithFallback {
        /** Create a new socket and return its handle. */
        @SuppressWarnings("unused")
        @Specialization
        protected final PointersObject doWork(final PointersObject receiver,
                        final long netType,
                        final long socketType,
                        final long rcvBufSize,
                        final long sendBufSize,
                        final long semaphoreIndex,
                        final long aReadSemaphore,
                        final long aWriteSemaphore,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile socketTypeProfile) {

            final SqueakSocket socket;
            try {
                if (socketTypeProfile.profile(node, socketType == 1)) {
                    socket = createSqueakUDPSocket(getSocketContext(), netType, semaphoreIndex, aReadSemaphore, aWriteSemaphore);
                } else {
                    socket = createSqueakTCPSocket(getSocketContext(), netType, semaphoreIndex, aReadSemaphore, aWriteSemaphore);
                }
            } catch (final IOException e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return PointersObject.newHandleWithHiddenObject(getContext(node), socket);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static SqueakUDPSocket createSqueakUDPSocket(final SqueakSocketContext socketContext, final long netType, final long statusSema, final long readSema, final long writeSema)
                        throws IOException {
            return new SqueakUDPSocket(socketContext, netType, statusSema, readSema, writeSema);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static SqueakTCPSocket createSqueakTCPSocket(final SqueakSocketContext socketContext, final long netType, final long statusSema, final long readSema, final long writeSema)
                        throws IOException {
            return new SqueakTCPSocket(socketContext, netType, statusSema, readSema, writeSema);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketAccept3Semaphores")
    protected abstract static class PrimSocketAccept3SemaphoresNode extends AbstractNetworkPrimitiveNode implements Primitive6WithFallback {
        @SuppressWarnings("unused")
        @Specialization
        protected final PointersObject doAccept(final Object receiver,
                        final PointersObject sd,
                        final long receiveBufferSize,
                        final long sendBufSize,
                        final long semaphoreIndex,
                        final long readSemaphoreIndex,
                        final long writeSemaphoreIndex) {
            try {
                return PointersObject.newHandleWithHiddenObject(getContext(), accept(sd, semaphoreIndex, readSemaphoreIndex, writeSemaphoreIndex));
            } catch (final IOException e) {
                LogUtils.SOCKET.log(Level.FINE, "Accepting socket failed", e);
                throw PrimitiveFailed.andTransferToInterpreter();
            }
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static SqueakSocket accept(final PointersObject sd, final long statusSema, final long readSema, final long writeSema) throws IOException {
            final SqueakSocket socket = getSocketOrPrimFail(sd).accept(statusSema, readSema, writeSema);
            if (socket == null) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return socket;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveSocketCreate")
    protected abstract static class PrimSocketCreateNode extends AbstractNetworkPrimitiveNode implements Primitive5WithFallback {
        @SuppressWarnings("unused")
        @Specialization
        protected final PointersObject doWork(final PointersObject receiver,
                        final long netType,
                        final long socketType,
                        final long rcvBufSize,
                        final long sendBufSize,
                        final long semaphoreIndex,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile socketTypeProfile) {
            final SqueakSocket socket;
            try {
                if (socketTypeProfile.profile(node, socketType == 1)) {
                    socket = createSqueakUDPSocket(getSocketContext(), netType, semaphoreIndex, semaphoreIndex, semaphoreIndex);
                } else {
                    socket = createSqueakTCPSocket(getSocketContext(), netType, semaphoreIndex, semaphoreIndex, semaphoreIndex);
                }
            } catch (final IOException e) {
                throw PrimitiveFailed.andTransferToInterpreter();
            }
            return PointersObject.newHandleWithHiddenObject(getContext(node), socket);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static SqueakUDPSocket createSqueakUDPSocket(final SqueakSocketContext socketContext, final long netType, final long statusSema, final long readSema, final long writeSema)
                        throws IOException {
            return new SqueakUDPSocket(socketContext, netType, statusSema, readSema, writeSema);
        }

        @TruffleBoundary(transferToInterpreterOnException = false)
        private static SqueakTCPSocket createSqueakTCPSocket(final SqueakSocketContext socketContext, final long netType, final long statusSema, final long readSema, final long writeSema)
                        throws IOException {
            return new SqueakTCPSocket(socketContext, netType, statusSema, readSema, writeSema);
        }
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private static void close(final PointersObject sd) throws IOException {
        getSocketOrPrimFail(sd).close();
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverStatus")
    protected abstract static class PrimResolverStatusNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        /** Return an integer reflecting the status of the network name resolver. */
        @Specialization
        protected long doWork(@SuppressWarnings("unused") final Object receiver) {
            return getResolver().getLegacyStatus().id();
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverStartNameLookup")
    protected abstract static class PrimResolverStartNameLookupNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /**
         * Look up the given host name in the Domain Name Server to find its address. This call is
         * asynchronous. To get the results, wait for it to complete or time out and then use
         * primNameLookupResult.
         */
        @Specialization(guards = "hostName.isByteType()")
        protected final Object doWork(final Object receiver, final NativeObject hostName) {
            if (LogUtils.SOCKET.isLoggable(Level.FINER)) {
                logFiner("Starting lookup for host name ", hostName);
            }
            getResolver().startHostNameLookUp(hostName.asStringFromUtf8Unsafe());
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverStartAddressLookup")
    protected abstract static class PrimResolverStartAddressLookupNode extends AbstractNetworkPrimitiveNode implements Primitive1WithFallback {
        /**
         * Look up the given host address in the Domain Name Server to find its name. This call is
         * asynchronous. To get the results, wait for it to complete or time out and then use
         * primAddressLookupResult.
         */
        @Specialization(guards = "address.isByteType()")
        protected final Object doWork(final Object receiver, final NativeObject address) {
            if (LogUtils.SOCKET.isLoggable(Level.FINER)) {
                logFiner("Starting lookup for address ", address);
            }
            getResolver().startAddressLookUp(address.getByteStorage());
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverNameLookupResult")
    protected abstract static class PrimResolverNameLookupResultNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        /**
         * Return the host address found by the last host name lookup. Returns nil if the last
         * lookup was unsuccessful.
         */
        @Specialization
        protected final AbstractSqueakObject doWork(@SuppressWarnings("unused") final Object receiver,
                        @Bind final Node node,
                        @Cached final InlinedConditionProfile hasResultProfile) {
            final byte[] lastNameLookup = getResolver().lastHostNameLookupResult();
            if (LogUtils.SOCKET.isLoggable(Level.FINER)) {
                logFiner("Name Lookup Result: ", SqueakOpaqueSocketAddress.getIpAddressString(lastNameLookup, getSocketContext().getSessionID()));
            }
            return hasResultProfile.profile(node, lastNameLookup == null) ? NilObject.SINGLETON : getContext(node).asByteArray(lastNameLookup);
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(names = "primitiveResolverAddressLookupResult")
    protected abstract static class PrimResolverAddressLookupResultNode extends AbstractNetworkPrimitiveNode implements Primitive0 {
        /**
         * Return the host name found by the last host address lookup. Returns nil if the last
         * lookup was unsuccessful.
         */
        @Specialization
        protected final AbstractSqueakObject doWork(@SuppressWarnings("unused") final Object receiver) {
            final String lastAddressLookup = getResolver().lastAddressLookUpResult();
            if (LogUtils.SOCKET.isLoggable(Level.FINER)) {
                logFiner(">> Address Lookup Result: ", lastAddressLookup);
            }
            return lastAddressLookup == null ? NilObject.SINGLETON : getContext().asUtf8ByteString(lastAddressLookup);
        }
    }

    @Override
    public List<? extends NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return SocketPluginFactory.getFactories();
    }
}
