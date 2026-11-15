/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Fixed public-metadata reader. It accepts no caller request, path or command. */
public final class GatewayRecoveryClient {
    private static final byte[] REQUEST = "{\"schema\":1,\"action\":\"recovery-info\"}".getBytes(StandardCharsets.UTF_8);
    private static final List<String> COMMAND = List.of("/usr/bin/python3", "-I", "-B",
            "/opt/eclipse/kura/bin/kura_key_service.py", "--client");
    private static final Semaphore SLOTS = new Semaphore(2);
    private static final ExecutorService IO = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4), task -> { Thread thread = new Thread(task, "kura-recovery-info-pipe"); thread.setDaemon(true); return thread; });
    @FunctionalInterface interface Starter { Process start() throws Exception; }
    @FunctionalInterface interface Preflight { void check() throws Exception; }
    private final Starter starter;
    private final Preflight preflight;
    private final long timeoutMillis;

    public GatewayRecoveryClient() { this(GatewayRecoveryClient::start, GatewayRecoveryClient::trusted, 25000); }
    GatewayRecoveryClient(Starter starter, Preflight preflight, long timeoutMillis) {
        this.starter = starter; this.preflight = preflight; this.timeoutMillis = timeoutMillis;
    }

    public String call() throws Exception {
        this.preflight.check();
        if (!SLOTS.tryAcquire()) { throw new IllegalStateException(); }
        Process process = null; Future<byte[]> output = null, error = null;
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(this.timeoutMillis);
            process = this.starter.start(); final Process child = process;
            output = IO.submit(() -> read(child.getInputStream(), GatewayKeyProtocol.MAX_FRAME));
            error = IO.submit(() -> read(child.getErrorStream(), 2048));
            try (var input = process.getOutputStream()) { input.write(REQUEST); input.flush(); }
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) { throw new IllegalStateException(); }
            byte[] bytes = output.get(remaining(deadline), TimeUnit.NANOSECONDS);
            error.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (process.exitValue() != 0) { throw new IllegalStateException(); }
            return GatewayRecoveryProtocol.project(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } finally {
            if (process != null) {
                // This service can only read metadata, and never issues a retry.
                if (process.isAlive()) { process.destroyForcibly(); }
                try { process.getOutputStream().close(); } catch (Exception ignored) { }
                try { process.getInputStream().close(); } catch (Exception ignored) { }
                try { process.getErrorStream().close(); } catch (Exception ignored) { }
            }
            if (output != null) { output.cancel(true); }
            if (error != null) { error.cancel(true); }
            SLOTS.release();
        }
    }

    private static Process start() throws Exception {
        ProcessBuilder builder = new ProcessBuilder(COMMAND); builder.environment().clear();
        builder.environment().put("PATH", "/usr/bin:/bin"); builder.environment().put("LANG", "C.UTF-8");
        builder.directory(Path.of("/").toFile()); return builder.start();
    }
    private static void trusted() throws Exception {
        if (!"Linux".equals(System.getProperty("os.name"))) { throw new IllegalStateException(); }
        for (Path path = Path.of("/opt/eclipse"); path != null; path = path.getParent()) {
            var info = java.nio.file.Files.readAttributes(path, java.nio.file.attribute.PosixFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!info.isDirectory() || info.isSymbolicLink()
                    || ((Number) java.nio.file.Files.getAttribute(path, "unix:uid", java.nio.file.LinkOption.NOFOLLOW_LINKS)).longValue() != 0
                    || info.permissions().contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)
                    || info.permissions().contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)) { throw new IllegalStateException(); }
        }
        GatewayKeyClient.trustedHome(Path.of("/opt/eclipse/kura"), 0);
    }
    private static long remaining(long deadline) {
        long value = deadline - System.nanoTime(); if (value <= 0) { throw new IllegalStateException(); } return value;
    }
    private static byte[] read(InputStream input, int limit) throws Exception {
        try (InputStream stream = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = stream.read(buffer)) != -1) {
                if (out.size() + count > limit) { throw new IllegalStateException(); }
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }
}
