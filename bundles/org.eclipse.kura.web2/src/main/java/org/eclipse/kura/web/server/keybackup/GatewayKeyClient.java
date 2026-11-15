/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;

/** Fixed local client only: no shell, user path, inherited environment, or automatic retry. */
public final class GatewayKeyClient {
    private static final Path HELPER = Path.of("/opt/eclipse/kura/bin/kura_key_service.py");
    private static final List<String> COMMAND = List.of("/usr/bin/python3", "-I", "-B", HELPER.toString(), "--client");
    private static final Semaphore SLOTS = new Semaphore(4);
    private static final ExecutorService IO = new ThreadPoolExecutor(12, 12, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(12), task -> {
        Thread thread = new Thread(task, "kura-gateway-key-pipe"); thread.setDaemon(true); return thread;
    });
    @FunctionalInterface interface Starter { Process start() throws Exception; }
    @FunctionalInterface interface Preflight { void check() throws Exception; }
    /** Only failures proven to occur before Process.start may be recorded as local rejections. */
    public static final class BeforeDispatch extends Exception {
        private static final long serialVersionUID = 1L;
        private final String reason;
        BeforeDispatch(String reason) { super(reason); this.reason = reason; }
        public String getReason() { return this.reason; }
    }
    private final Starter starter;
    private final Preflight preflight;
    private final long timeoutMillis;

    public GatewayKeyClient() { this(GatewayKeyClient::start, GatewayKeyClient::trustedHelper, 25000); }
    GatewayKeyClient(Starter starter, Preflight preflight, long timeoutMillis) {
        this.starter = starter; this.preflight = preflight; this.timeoutMillis = timeoutMillis;
    }

    public GwtGatewayKeyResult call(JsonObject request) throws Exception {
        try { GatewayKeyProtocol.validateRequest(request); }
        catch (Exception failure) { throw new BeforeDispatch("INVALID_ARGUMENT"); }
        try { this.preflight.check(); }
        catch (Exception failure) { throw new BeforeDispatch("UNAVAILABLE"); }
        if (!SLOTS.tryAcquire()) { throw new BeforeDispatch("BUSY"); }
        Process process = null;
        Future<byte[]> output = null;
        Future<byte[]> error = null;
        Future<Void> input = null;
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(this.timeoutMillis);
            try { process = this.starter.start(); }
            catch (Exception failure) { throw new BeforeDispatch("UNAVAILABLE"); }
            final Process child = process;
            output = IO.submit(() -> read(child.getInputStream(), GatewayKeyProtocol.MAX_FRAME));
            error = IO.submit(() -> read(child.getErrorStream(), 2048));
            input = IO.submit((Callable<Void>) () -> {
                try (var stream = child.getOutputStream()) { stream.write(bytes); stream.flush(); }
                return null;
            });
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) { throw new Exception("UNKNOWN"); }
            input.get(remaining(deadline), TimeUnit.NANOSECONDS);
            byte[] response = output.get(remaining(deadline), TimeUnit.NANOSECONDS);
            error.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (process.exitValue() != 0) { throw new Exception("UNKNOWN"); }
            return GatewayKeyProtocol.project(request, StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response)).toString());
        } finally {
            if (process != null) {
                // This kills the local transport only; it never cancels or restarts a Root operation.
                if (process.isAlive()) { process.destroyForcibly(); }
                try { process.getOutputStream().close(); } catch (Exception ignored) { }
                try { process.getInputStream().close(); } catch (Exception ignored) { }
                try { process.getErrorStream().close(); } catch (Exception ignored) { }
            }
            if (input != null) { input.cancel(true); }
            if (output != null) { output.cancel(true); }
            if (error != null) { error.cancel(true); }
            Arrays.fill(bytes, (byte) 0);
            SLOTS.release();
        }
    }

    private static Process start() throws Exception {
        ProcessBuilder builder = new ProcessBuilder(COMMAND);
        Map<String, String> env = builder.environment(); env.clear();
        env.put("PATH", "/usr/bin:/bin"); env.put("LANG", "C.UTF-8");
        builder.directory(Path.of("/").toFile()); return builder.start();
    }
    private static void trustedHelper() throws Exception {
        if (!"Linux".equals(System.getProperty("os.name"))) { throw new Exception(); }
        for (Path path = Path.of("/opt/eclipse"); path != null; path = path.getParent()) { trusted(path, 0, false); }
        trustedHome(Path.of("/opt/eclipse/kura"), 0);
    }
    /** The packaged kura alias may point directly to its root-owned version directory in the same parent. */
    static void trustedHome(Path alias, long owner) throws Exception {
        Path parent = alias.getParent(); trusted(parent, owner, false);
        PosixFileAttributes info = Files.readAttributes(alias, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Path home = alias;
        if (info.isSymbolicLink()) {
            if (((Number) Files.getAttribute(alias, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue() != owner) { throw new Exception(); }
            Path target = Files.readSymbolicLink(alias);
            home = target.isAbsolute() ? target : parent.resolve(target);
            if (!home.equals(home.normalize()) || !parent.equals(home.getParent())
                    || !home.getFileName().toString().matches("kura_[A-Za-z0-9_.~+-]+")) { throw new Exception(); }
        }
        trusted(home, owner, false); trusted(home.resolve("bin"), owner, false);
        Path helper = home.resolve("bin/kura_key_service.py"); trusted(helper, owner, true);
        if (((Number) Files.getAttribute(helper, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) { throw new Exception(); }
    }
    private static void trusted(Path path, long owner, boolean file) throws Exception {
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (info.isSymbolicLink() || !(file ? info.isRegularFile() : info.isDirectory())
                || ((Number) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue() != owner
                || info.permissions().contains(PosixFilePermission.GROUP_WRITE)
                || info.permissions().contains(PosixFilePermission.OTHERS_WRITE)) { throw new Exception(); }
    }
    private static long remaining(long deadline) throws Exception {
        long value = deadline - System.nanoTime(); if (value <= 0) { throw new Exception("UNKNOWN"); } return value;
    }
    private static byte[] read(InputStream stream, int limit) throws Exception {
        try (InputStream source = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = source.read(buffer)) != -1) {
                if (out.size() + count > limit) { throw new Exception("UNKNOWN"); }
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }
}
