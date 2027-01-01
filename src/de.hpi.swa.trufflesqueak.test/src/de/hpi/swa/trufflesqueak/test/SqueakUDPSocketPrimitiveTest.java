/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.charset.StandardCharsets;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive7;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;

/** Tests primitiveSocketSendUDPDataBufCount and primitiveSocketReceiveUDPDataBufCount. */
public final class SqueakUDPSocketPrimitiveTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final long FAMILY_INET4 = 2;
    private static final long TCP_SOCKET_TYPE = 0;
    private static final long UDP_SOCKET_TYPE = 1;
    private static final byte[] LOOPBACK = {127, 0, 0, 1};
    private static final long RECEIVE_TIMEOUT_MILLIS = 10_000;

    private DatagramChannel peer;
    private PointersObject socket;

    @BeforeClass
    public static void setUpSocketHandleClass() {
        /* Socket handles are instances of Point, which needs a format in the dummy image. */
        image.pointClass.setFormat(2L);
    }

    @Before
    public void openSockets() throws IOException {
        peer = openPeer();
        socket = createSocket(UDP_SOCKET_TYPE);
    }

    @After
    public void closeSockets() throws IOException {
        destroySocket(socket);
        peer.close();
    }

    @Test
    public void testSendAndReceiveWithAddresses() throws IOException {
        assertEquals(3L, send(socket, bytes("-abc-"), LOOPBACK, port(peer), 2, 3));
        final ByteBuffer received = ByteBuffer.allocate(16);
        final InetSocketAddress socketAddress = (InetSocketAddress) peer.receive(received);
        assertEquals("abc", new String(received.array(), 0, received.position(), StandardCharsets.US_ASCII));
        assertEquals(localPort(socket), socketAddress.getPort());

        peer.send(ByteBuffer.wrap("hello".getBytes(StandardCharsets.US_ASCII)), socketAddress);
        final NativeObject buffer = bytes("........");
        final Object[] result = receiveDatagram(socket, buffer, 3, 6);
        assertEquals(5L, result[0]);
        assertArrayEquals(LOOPBACK, ((NativeObject) result[1]).getByteStorage());
        assertEquals(port(peer), result[2]);
        assertSame(BooleanObject.FALSE, result[3]);
        assertEquals("..hello.", new String(buffer.getByteStorage(), StandardCharsets.US_ASCII));
    }

    @Test
    public void testReceiveWithoutDatagram() {
        final Object[] result = receive(socket, bytes("...."), 1, 4);
        assertEquals(0L, result[0]);
        assertArrayEquals(new byte[4], ((NativeObject) result[1]).getByteStorage());
        assertEquals(0L, result[2]);
        assertSame(BooleanObject.FALSE, result[3]);
    }

    @Test
    public void testReceiveEmptyDatagramAnswersSender() throws IOException {
        assertEquals(0L, send(socket, bytes(""), LOOPBACK, port(peer), 1, 0));
        final InetSocketAddress socketAddress = (InetSocketAddress) peer.receive(ByteBuffer.allocate(16));
        assertNotNull(socketAddress);

        peer.send(ByteBuffer.allocate(0), socketAddress);
        final Object[] result = receiveDatagram(socket, bytes("...."), 1, 4);
        assertEquals(0L, result[0]);
        assertArrayEquals(LOOPBACK, ((NativeObject) result[1]).getByteStorage());
        assertEquals(port(peer), result[2]);
    }

    @Test
    public void testSendLeavesRemoteAddressAlone() {
        assertEquals(1L, send(socket, bytes("a"), LOOPBACK, port(peer), 1, 1));
        assertEquals(0L, run("primitiveSocketRemotePort", socket));
    }

    @Test
    public void testConnectedSocketDoesNotRedirectDatagrams() throws IOException {
        try (DatagramChannel other = openPeer()) {
            run("primitiveSocketConnectToPort", socket, image.asByteArray(LOOPBACK), port(peer));
            /* Sending to the peer of the connection works, ... */
            assertEquals(1L, send(socket, bytes("a"), LOOPBACK, port(peer), 1, 1));
            assertNotNull(peer.receive(ByteBuffer.allocate(16)));
            /* ... sending elsewhere fails instead of reaching the peer of the connection. */
            assertThrows(PrimitiveFailed.class, () -> send(socket, bytes("b"), LOOPBACK, port(other), 1, 1));
            assertNotEquals(0L, run("primitiveSocketError", socket));
            assertEquals(port(peer), run("primitiveSocketRemotePort", socket));
            peer.configureBlocking(false);
            assertNull(peer.receive(ByteBuffer.allocate(16)));
        }
    }

    @Test
    public void testBoundsChecks() {
        final NativeObject buffer = bytes("abcd");
        for (final long[] startAndCount : new long[][]{{0, 1}, {1, 5}, {2, 4}, {5, 1}, {1, -1}, {2, Long.MAX_VALUE}, {Long.MAX_VALUE, 1}, {Long.MAX_VALUE, Long.MAX_VALUE}}) {
            assertThrows(PrimitiveFailed.class, () -> send(socket, buffer, LOOPBACK, port(peer), startAndCount[0], startAndCount[1]));
            assertThrows(PrimitiveFailed.class, () -> receive(socket, buffer, startAndCount[0], startAndCount[1]));
        }
        assertEquals(0L, send(socket, buffer, LOOPBACK, port(peer), 5, 0));
        assertEquals(0L, receive(socket, buffer, 5, 0)[0]);
    }

    @Test
    public void testInvalidAddresses() {
        final NativeObject buffer = bytes("abcd");
        assertThrows(PrimitiveFailed.class, () -> send(socket, buffer, LOOPBACK, -1, 1, 4));
        assertThrows(PrimitiveFailed.class, () -> send(socket, buffer, LOOPBACK, 65536, 1, 4));
        assertThrows(PrimitiveFailed.class, () -> send(socket, buffer, new byte[5], port(peer), 1, 4));
        /* An IPv6 address does not work with an IPv4 socket. */
        final byte[] loopback6 = new byte[16];
        loopback6[15] = 1;
        assertThrows(PrimitiveFailed.class, () -> send(socket, buffer, loopback6, port(peer), 1, 4));
        assertNotEquals(0L, run("primitiveSocketError", socket));
    }

    @Test
    public void testStreamSocketsFail() {
        final PointersObject tcpSocket = createSocket(TCP_SOCKET_TYPE);
        try {
            assertThrows(PrimitiveFailed.class, () -> send(tcpSocket, bytes("abcd"), LOOPBACK, port(peer), 1, 4));
            assertThrows(PrimitiveFailed.class, () -> receive(tcpSocket, bytes("abcd"), 1, 4));
        } finally {
            destroySocket(tcpSocket);
        }
    }

    private static DatagramChannel openPeer() throws IOException {
        final DatagramChannel channel = DatagramChannel.open(StandardProtocolFamily.INET);
        channel.bind(new InetSocketAddress(InetAddress.getByAddress(LOOPBACK), 0));
        return channel;
    }

    private static long port(final DatagramChannel channel) {
        try {
            return ((InetSocketAddress) channel.getLocalAddress()).getPort();
        } catch (final IOException e) {
            throw new AssertionError(e);
        }
    }

    private static NativeObject bytes(final String value) {
        return image.asByteArray(value.getBytes(StandardCharsets.US_ASCII));
    }

    private static PointersObject createSocket(final long socketType) {
        return (PointersObject) ((Primitive7) primitive("primitiveSocketCreate3Semaphores", 8)).execute(null, nilClassBinding, FAMILY_INET4, socketType, 8192L, 8192L, 0L, 0L, 0L);
    }

    private static void destroySocket(final PointersObject sd) {
        run("primitiveSocketDestroy", sd);
    }

    private static long localPort(final PointersObject sd) {
        return (long) run("primitiveSocketLocalPort", sd);
    }

    private static long send(final PointersObject sd, final NativeObject buffer, final byte[] address, final long port, final long startIndex, final long count) {
        return (long) ((Primitive6) primitive("primitiveSocketSendUDPDataBufCount", 7)).execute(null, nilClassBinding, sd, buffer, image.asByteArray(address), port, startIndex, count);
    }

    private static Object[] receive(final PointersObject sd, final NativeObject buffer, final long startIndex, final long count) {
        final Object result = ((Primitive4) primitive("primitiveSocketReceiveUDPDataBufCount", 5)).execute(null, nilClassBinding, sd, buffer, startIndex, count);
        return ((ArrayObject) result).getObjectStorage();
    }

    /** Receives until a datagram arrives, which is identified by the port of its sender. */
    private static Object[] receiveDatagram(final PointersObject sd, final NativeObject buffer, final long startIndex, final long count) {
        final long deadline = System.currentTimeMillis() + RECEIVE_TIMEOUT_MILLIS;
        while (true) {
            final Object[] result = receive(sd, buffer, startIndex, count);
            if ((long) result[2] != 0 || System.currentTimeMillis() > deadline) {
                return result;
            }
            Thread.onSpinWait();
        }
    }

    private static Object run(final String name, final Object arg1) {
        return ((Primitive1) primitive(name, 2)).execute(null, nilClassBinding, arg1);
    }

    private static Object run(final String name, final Object arg1, final Object arg2, final Object arg3) {
        return ((Primitive3) primitive(name, 4)).execute(null, nilClassBinding, arg1, arg2, arg3);
    }

    private static AbstractPrimitiveNode primitive(final String name, final int numReceiverAndArguments) {
        final ArrayObject externalCall = image.asArrayOfObjects(image.asByteString("SocketPlugin"), image.asByteString(name), 0L, 0L);
        final CompiledCodeObject method = makeMethod(makeHeaderWord(numReceiverAndArguments - 1, numReceiverAndArguments - 1, 3, true, false), new Object[]{externalCall},
                        139, PrimitiveNodeFactory.PRIMITIVE_EXTERNAL_CALL_INDEX, 0);
        final AbstractPrimitiveNode node = PrimitiveNodeFactory.getOrCreateNamed(method, numReceiverAndArguments);
        assertNotNull(name, node);
        return node;
    }
}
