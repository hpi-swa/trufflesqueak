/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.plugins.network;

import static java.net.StandardSocketOptions.SO_BROADCAST;
import static java.net.StandardSocketOptions.SO_REUSEADDR;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AlreadyConnectedException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.NetworkChannel;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.UnsupportedAddressTypeException;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

final class SqueakUDPSocket extends SqueakSocket {
    private final DatagramChannel channel;
    private InetSocketAddress remoteAddress;

    SqueakUDPSocket(final SqueakSocketContext context, final long netType, final long statusSema, final long readSema, final long writeSema) throws IOException {
        super(context, netType, statusSema, readSema, writeSema);
        channel = specifiesProtocolFamily() ? DatagramChannel.open(getProtocolFamily()) : DatagramChannel.open();
        channel.configureBlocking(false);
        try {
            channel.setOption(SO_REUSEADDR, true);
            channel.setOption(SO_BROADCAST, true);
        } catch (IOException ignored) {
        }
    }

    @Override
    protected NetworkChannel asNetworkChannel() {
        return channel;
    }

    @Override
    protected SelectableChannel asSelectableChannel() {
        return channel;
    }

    @Override
    protected InetSocketAddress getLocalSocketAddress() throws IOException {
        final InetSocketAddress address = castAddress(channel.getLocalAddress());
        if (address != null) {
            return address;
        }
        // Fallback for unbound sockets
        return listening ? loopbackAddressFor(0) : socketAddressFor(null, 0);
    }

    /** Return the local port for this socket, or zero if no port has yet been assigned. */
    @Override
    protected long getLocalPort() throws IOException {
        final InetSocketAddress address = castAddress(channel.getLocalAddress());
        return address == null ? 0L : address.getPort();
    }

    @Override
    protected InetSocketAddress getRemoteSocketAddress() throws IOException {
        if (remoteAddress != null) {
            return remoteAddress;
        }
        if (channel.isConnected()) {
            return castAddress(channel.getRemoteAddress());
        }
        return null;
    }

    @Override
    protected long getRemotePort() throws IOException {
        if (remoteAddress != null) {
            return remoteAddress.getPort();
        }
        if (channel.isConnected()) {
            return castAddress(channel.getRemoteAddress()).getPort();
        }
        return 0L;
    }

    @Override
    protected Status getStatus() {
        return Status.Connected;
    }

    @Override
    protected void connectTo(final String address, final long port) throws IOException {
        context.register(channel, SelectionKey.OP_READ | SelectionKey.OP_WRITE, this);
        remoteAddress = new InetSocketAddress(address, (int) port);
        try {
            channel.connect(remoteAddress);
        } catch (Exception e) {
            // Silently ignore connection failures (expected for broadcast addresses).
            // sendDataTo will fall back to using the connectionless send() method.
        }
    }

    @Override
    protected void bindTo(final String address, final int port) throws IOException {
        if (!channel.socket().isBound()) {
            channel.bind(socketAddressFor(address, port));
            context.register(channel, SelectionKey.OP_READ | SelectionKey.OP_WRITE, this);
        }
    }

    @Override
    protected void listenBacklog(final long backlogSize) throws IOException {
        listening = true;
        context.register(channel, SelectionKey.OP_READ | SelectionKey.OP_WRITE, this);
    }

    @Override
    protected void listenOn(final String address, final long port, final long backlogSize) throws IOException {
        bindTo(address, (int) port);
        listenBacklog(backlogSize);
    }

    @Override
    protected SqueakSocket accept(final long acceptStatusSema, final long acceptReadSema, final long acceptWriteSema) {
        throw new UnsupportedOperationException("accept() on UDP socket");
    }

    @Override
    protected boolean isInputShutdown() {
        return false;
    }

    @Override
    protected boolean isOutputShutdown() {
        return false;
    }

    @Override
    protected long sendDataTo(final ByteBuffer data) throws IOException {
        if (channel.isConnected()) {
            return channel.write(data);
        }
        if (remoteAddress != null) {
            return channel.send(data, remoteAddress);
        }
        return 0;
    }

    @Override
    protected long receiveDataFrom(final ByteBuffer data) {
        final int initialPosition = data.position();
        try {
            final SocketAddress address = channel.receive(data);
            if (address == null) {
                return 0; // Spurious wakeup, no bytes read
            }
            remoteAddress = castAddress(address);
        } catch (IOException e) {
            // Absorb ICMP Port Unreachable and other connectionless errors.
            // Returning 0 clears the OS readable flag and breaks the Squeak spin-loop.
            return 0;
        }
        return data.position() - initialPosition;
    }

    @Override
    protected long sendDatagram(final byte[] data, final int start, final int count, final InetSocketAddress target) throws IOException {
        try {
            /* Bind to an ephemeral port and watch the channel, so that replies can be received. */
            bindTo(null, 0);
            /* A connected channel only accepts the address of its peer here. */
            final long written = channel.send(ByteBuffer.wrap(data, start, count), target);
            if (written == 0 && count > 0) {
                writeReady = false; // Buffer is full, flag it to wait for OP_WRITE
            }
            socketError = 0;
            return written;
        } catch (final AlreadyConnectedException e) {
            socketError = POSIX_EISCONN;
            throw new IOException("Socket is connected to another address than " + target, e);
        } catch (final UnsupportedAddressTypeException e) {
            socketError = POSIX_EAFNOSUPPORT;
            throw new IOException("Socket does not support the address family of " + target, e);
        } catch (final IOException e) {
            socketError = mapExceptionToErrno(e);
            throw e;
        } finally {
            context.resumeInterest(channel, SelectionKey.OP_WRITE);
        }
    }

    @Override
    protected Datagram receiveDatagram(final byte[] data, final int start, final int count) throws IOException {
        final ByteBuffer buffer = ByteBuffer.wrap(data, start, count);
        try {
            final InetSocketAddress sender = castAddress(channel.receive(buffer));
            socketError = 0;
            return new Datagram(buffer.position() - start, sender);
        } catch (final IOException e) {
            socketError = mapExceptionToErrno(e);
            throw e;
        } finally {
            dataAvailable = false;
            context.resumeInterest(channel, SelectionKey.OP_READ);
        }
    }

    @Override
    @TruffleBoundary
    protected void close() throws IOException {
        channel.close();
    }
}
