/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GatewayKeyRootTransportTest {
    private static final byte[] REQUEST = "{\"schema\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    @FunctionalInterface interface Reply { void send(SocketChannel socket) throws Exception; }
    static class Fixture implements AutoCloseable {
        final Path directory = Files.createTempDirectory(Path.of("/tmp"), "krt-");
        final Path socket = directory.resolve("control.sock");
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        final ExecutorService worker = Executors.newSingleThreadExecutor(task -> { Thread t = new Thread(task); t.setDaemon(true); return t; });
        final Future<?> result;
        final AtomicInteger accepted = new AtomicInteger();
        Fixture(Reply reply) throws Exception {
            server.bind(UnixDomainSocketAddress.of(socket));
            result = worker.submit(() -> { try (SocketChannel peer = server.accept()) { accepted.incrementAndGet(); reply.send(peer); } return null; });
        }
        GatewayKeyRootTransport client() { return new GatewayKeyRootTransport(socket, () -> {}, peer -> {
            assertEquals(Files.getOwner(directory), GatewayKeyRootTransport.peerUser(peer));
        }, 3000); }
        @Override public void close() throws Exception {
            try { result.get(4, TimeUnit.SECONDS); }
            finally { server.close(); worker.shutdownNow(); Files.deleteIfExists(socket); Files.delete(directory); }
        }
    }
    private static void request(SocketChannel peer) throws Exception {
        var input = new DataInputStream(Channels.newInputStream(peer));
        assertArrayEquals(REQUEST, input.readNBytes(input.readInt()));
        assertEquals(-1, input.read());
    }
    @Test void fragmentedLengthAndPayloadAreReadThroughTheAuthenticatedSameJvmConnection() throws Exception {
        try (Fixture fixture = new Fixture(peer -> {
            request(peer);
            for (byte value : new byte[] {0,0,0,2,'{','}'}) {
                Channels.newOutputStream(peer).write(value); Thread.sleep(2);
            }
        })) {
            assertArrayEquals(new byte[] {'{','}'}, fixture.client().exchange(REQUEST));
            assertArrayEquals("{\"schema\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8), REQUEST);
            assertEquals(1, fixture.accepted.get());
        }
    }
    @Test void peerRejectionSendsNoFrameAndRemainsBeforeDispatch() throws Exception {
        for (int attempt=0;attempt<24;attempt++) {
        try (Fixture fixture = new Fixture(peer -> assertEquals(-1, Channels.newInputStream(peer).read()))) {
            GatewayKeyRootTransport client = new GatewayKeyRootTransport(fixture.socket, () -> {}, peer -> { throw new IOException("private peer detail"); }, 3000);
            var failure = assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> client.exchange(REQUEST));
            assertEquals("UNAVAILABLE", failure.getReason()); assertFalse(failure.toString().contains("private"));
        }
        }
    }
    @Test void malformedFramesEofAndTrailingBytesAreUnknownWithExactlyOneDispatch() throws Exception {
        byte[][] replies = { {}, {0,0}, {0,0,0,0}, {0,1,0,1}, {-1,-1,-1,-1}, {0,0,0,2,'{'}, {0,0,0,2,'{','}',0} };
        for (byte[] reply : replies) {
            try (Fixture fixture = new Fixture(peer -> { request(peer); Channels.newOutputStream(peer).write(reply); })) {
                Exception failure = assertThrows(IOException.class, () -> fixture.client().exchange(REQUEST));
                assertEquals("UNKNOWN", failure.getMessage()); assertEquals(1, fixture.accepted.get());
            }
        }
    }
    @Test void waitingForResponseEofIsBoundedAndDoesNotRedispatch() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        try (Fixture fixture = new Fixture(peer -> {
            request(peer); var output = new DataOutputStream(Channels.newOutputStream(peer));
            output.writeInt(2); output.write(new byte[] {'{','}'}); output.flush(); finish.await(3, TimeUnit.SECONDS);
        })) {
            var client = new GatewayKeyRootTransport(fixture.socket, () -> {}, peer -> {}, 200);
            try { assertEquals("UNKNOWN", assertThrows(IOException.class, () -> client.exchange(REQUEST)).getMessage()); }
            finally { finish.countDown(); }
            assertEquals(1, fixture.accepted.get());
        }
    }
    @Test void invalidRequestsAndFailedPreflightNeverConnect() throws Exception {
        AtomicInteger checks = new AtomicInteger();
        Path missing = Path.of("/tmp/never-a-kura-key-socket");
        var client = new GatewayKeyRootTransport(missing, () -> { checks.incrementAndGet(); throw new IOException("private"); }, peer -> fail(), 100);
        for (byte[] bytes : new byte[][] {null, {}, new byte[65537]}) {
            assertEquals("INVALID_ARGUMENT", assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> client.exchange(bytes)).getReason());
        }
        assertEquals(0, checks.get());
        assertEquals("UNAVAILABLE", assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> client.exchange(REQUEST)).getReason());
        assertEquals(1, checks.get());
        var noServer = new GatewayKeyRootTransport(missing, () -> {}, peer -> fail(), 100);
        assertEquals("UNAVAILABLE", assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> noServer.exchange(REQUEST)).getReason());
    }
}
