/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolFamily;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Same-JVM Root transport; the native owner check observes the actual Core PID.
 * Java 16+ APIs are reflected to keep the web bundle's Java 11 bytecode contract.
 * The supported runtime remains JDK 21 or newer.
 */
public final class GatewayKeyRootTransport {
    static final int MAX_FRAME = 65536;
    private static final Path SOCKET = Path.of("/run/kura-key-service/control.sock");
    private static final Semaphore SLOTS = new Semaphore(4);
    @FunctionalInterface interface Preflight { void check() throws Exception; }
    @FunctionalInterface interface PeerCheck { void check(SocketChannel channel) throws Exception; }
    private final Path socket;
    private final Preflight preflight;
    private final PeerCheck peer;
    private final long timeoutMillis;

    public GatewayKeyRootTransport() {
        this(SOCKET, GatewayKeyRootTransport::trustedSocket, GatewayKeyRootTransport::rootPeer, 25000);
    }

    GatewayKeyRootTransport(Path socket, Preflight preflight, PeerCheck peer, long timeoutMillis) {
        if (timeoutMillis <= 0 || timeoutMillis > 120000) { throw new IllegalArgumentException(); }
        this.socket = socket; this.preflight = preflight; this.peer = peer; this.timeoutMillis = timeoutMillis;
    }

    /** Exactly one connection/frame. After the first write attempt every failure is uncertain. */
    public byte[] exchange(byte[] request) throws Exception {
        if (request == null || request.length == 0 || request.length > MAX_FRAME) {
            throw new GatewayKeyClient.BeforeDispatch("INVALID_ARGUMENT");
        }
        try { this.preflight.check(); }
        catch (Exception failure) { throw new GatewayKeyClient.BeforeDispatch("UNAVAILABLE"); }
        if (!SLOTS.tryAcquire()) { throw new GatewayKeyClient.BeforeDispatch("BUSY"); }
        byte[] bytes = request.clone();
        ByteBuffer frame = ByteBuffer.allocate(4 + bytes.length).putInt(bytes.length).put(bytes);
        boolean attempted = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(this.timeoutMillis);
        try (SocketChannel channel = openUnix(); Selector selector = Selector.open()) {
            channel.configureBlocking(false);
            SelectionKey key = channel.register(selector, 0);
            if (!channel.connect(address(this.socket))) {
                while (!channel.finishConnect()) { await(selector, key, SelectionKey.OP_CONNECT, deadline); }
            }
            this.peer.check(channel);
            frame.flip();
            while (frame.hasRemaining()) {
                remaining(deadline);
                attempted = true;
                if (channel.write(frame) == 0) { await(selector, key, SelectionKey.OP_WRITE, deadline); }
            }
            channel.shutdownOutput();
            ByteBuffer header = ByteBuffer.allocate(4); read(channel, selector, key, header, deadline);
            header.flip(); int length = header.getInt();
            if (length <= 0 || length > MAX_FRAME) { throw new IOException("UNKNOWN"); }
            ByteBuffer response = ByteBuffer.allocate(length); read(channel, selector, key, response, deadline);
            ByteBuffer trailing = ByteBuffer.allocate(1);
            int count;
            while ((count = channel.read(trailing)) == 0) { await(selector, key, SelectionKey.OP_READ, deadline); }
            if (count != -1) { throw new IOException("UNKNOWN"); }
            return response.array();
        } catch (Exception failure) {
            if (!attempted) { throw new GatewayKeyClient.BeforeDispatch("UNAVAILABLE"); }
            // Closing this channel cannot cancel/restart an admitted Root operation.
            throw new IOException("UNKNOWN");
        } finally {
            Arrays.fill(bytes, (byte) 0); Arrays.fill(frame.array(), (byte) 0); SLOTS.release();
        }
    }

    static SocketChannel openUnix() throws Exception {
        ProtocolFamily family = Enum.valueOf(StandardProtocolFamily.class, "UNIX");
        return (SocketChannel) SocketChannel.class.getMethod("open", ProtocolFamily.class).invoke(null, family);
    }

    static SocketAddress address(Path socket) throws Exception {
        Class<?> type = Class.forName("java.net.UnixDomainSocketAddress", true, ClassLoader.getPlatformClassLoader());
        return (SocketAddress) type.getMethod("of", Path.class).invoke(null, socket);
    }

    @SuppressWarnings("unchecked")
    static UserPrincipal peerUser(SocketChannel channel) throws Exception {
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        Class<?> options = Class.forName("jdk.net.ExtendedSocketOptions", true, platform);
        SocketOption<Object> option = (SocketOption<Object>) options.getField("SO_PEERCRED").get(null);
        Object credentials = channel.getOption(option);
        Class<?> type = Class.forName("jdk.net.UnixDomainPrincipal", true, platform);
        return (UserPrincipal) type.getMethod("user").invoke(credentials);
    }

    private static void rootPeer(SocketChannel channel) throws Exception {
        Path run = Path.of("/run");
        if (((Number) Files.getAttribute(run, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue() != 0
                || !peerUser(channel).equals(Files.getOwner(run, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException();
        }
    }

    private static void trustedSocket() throws Exception {
        if (!"Linux".equals(System.getProperty("os.name")) || Runtime.version().feature() < 21) { throw new IOException(); }
        for (Path path : new Path[] {Path.of("/"), Path.of("/run"), SOCKET.getParent(), SOCKET}) {
            int mode = ((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue();
            int expected = path.equals(SOCKET) ? 0140000 : 0040000;
            if ((mode & 0170000) != expected
                    || ((Number) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue() != 0
                    || (path.equals(SOCKET) ? (mode & 07777) != 0660 : (mode & 0022) != 0)) { throw new IOException(); }
            if (path.equals(SOCKET) && ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) {
                throw new IOException();
            }
        }
    }

    private static void read(SocketChannel channel, Selector selector, SelectionKey key, ByteBuffer value, long deadline) throws Exception {
        while (value.hasRemaining()) {
            remaining(deadline);
            int count = channel.read(value);
            if (count < 0) { throw new EOFException("UNKNOWN"); }
            if (count == 0) { await(selector, key, SelectionKey.OP_READ, deadline); }
        }
    }

    private static void await(Selector selector, SelectionKey key, int interest, long deadline) throws Exception {
        key.interestOps(interest);
        if (Thread.currentThread().isInterrupted()) { throw new IOException("UNKNOWN"); }
        long nanos = remaining(deadline);
        selector.select(Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos)));
        selector.selectedKeys().clear();
        remaining(deadline);
    }

    private static long remaining(long deadline) throws IOException {
        long value = deadline - System.nanoTime(); if (value <= 0) { throw new IOException("UNKNOWN"); } return value;
    }
}
