/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyClientTest {
    @TempDir Path temporary;
    private Path installation() throws Exception {
        Path parent = temporary.toRealPath(); Path home = parent.resolve("kura_6.0.0-SNAPSHOT_linux");
        Files.createDirectory(home); Files.createDirectory(home.resolve("bin")); Files.writeString(home.resolve("bin/kura_key_service.py"), "# trusted fixture\n");
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwxr-x---"));
        Files.setPosixFilePermissions(home.resolve("bin"), PosixFilePermissions.fromString("rwxr-x---"));
        Files.setPosixFilePermissions(home.resolve("bin/kura_key_service.py"), PosixFilePermissions.fromString("rw-r-----"));
        Files.createSymbolicLink(parent.resolve("kura"), home); return parent;
    }
    private static long uid(Path path) throws Exception { return ((Number)Files.getAttribute(path,"unix:uid")).longValue(); }
    @Test void packagedRootAliasAndDirectInstallationAreAcceptedOnlyUnderTheSameProtectedParent() throws Exception {
        Path parent = installation(); GatewayKeyClient.trustedHome(parent.resolve("kura"), uid(parent));
        Files.delete(parent.resolve("kura")); Files.move(parent.resolve("kura_6.0.0-SNAPSHOT_linux"), parent.resolve("kura"));
        GatewayKeyClient.trustedHome(parent.resolve("kura"), uid(parent));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(parent.resolve("kura"), uid(parent)+1));
    }
    @Test void writableParentsOrTargetsAndForeignOrChainedAliasesAreRejected() throws Exception {
        Path parent = installation(), alias = parent.resolve("kura"), home = parent.resolve("kura_6.0.0-SNAPSHOT_linux"); long owner=uid(parent);
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
        Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwxr-x---"));
        Files.delete(alias); Files.createSymbolicLink(alias, parent.getParent());
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
        Files.delete(alias); Files.createSymbolicLink(parent.resolve("kura_chain"), home); Files.createSymbolicLink(alias, parent.resolve("kura_chain"));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
    }
    @Test void linkedOrWritableHelpersNeverPassPreflight() throws Exception {
        Path parent = installation(), alias = parent.resolve("kura"), helper = parent.resolve("kura_6.0.0-SNAPSHOT_linux/bin/kura_key_service.py"); long owner=uid(parent);
        Files.setPosixFilePermissions(helper, PosixFilePermissions.fromString("rw-rw----"));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
        Files.setPosixFilePermissions(helper, PosixFilePermissions.fromString("rw-r-----")); Files.createLink(parent.resolve("hardlink"), helper);
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner)); Files.delete(parent.resolve("hardlink"));
        Files.move(helper, parent.resolve("real-helper")); Files.createSymbolicLink(helper, parent.resolve("real-helper"));
        assertThrows(Exception.class, () -> GatewayKeyClient.trustedHome(alias, owner));
    }
    static final class Child extends Process {
        final ByteArrayOutputStream input = new ByteArrayOutputStream();
        final InputStream output;
        final InputStream error;
        final int code;
        boolean timeout;
        boolean killed;
        Child(byte[] output, byte[] error, int code) { this.output = new ByteArrayInputStream(output); this.error = new ByteArrayInputStream(error); this.code = code; }
        Child(String output) { this(output.getBytes(StandardCharsets.UTF_8), new byte[0], 0); }
        @Override public OutputStream getOutputStream() { return input; }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return error; }
        @Override public int waitFor() { return code; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return !this.timeout; }
        @Override public int exitValue() { return code; }
        @Override public boolean isAlive() { return timeout && !killed; }
        @Override public void destroy() { killed = true; }
        @Override public Process destroyForcibly() { killed = true; return this; }
    }
    @Test void secretsTravelOnlyThroughTheBoundedStdinRequest() throws Exception {
        String id = GatewayKeyProtocolTest.id(); Child child = new Child(GatewayKeyProtocolTest.success(id).toString());
        AtomicInteger starts = new AtomicInteger();
        var client = new GatewayKeyClient(() -> { starts.incrementAndGet(); return child; }, () -> {}, 5000);
        var request = GatewayKeyProtocolTest.create(id);
        var result = client.call(request);
        assertEquals("SUCCEEDED", result.state); assertEquals(request.toString(), child.input.toString(StandardCharsets.UTF_8));
        assertFalse(result.backupJson.contains(GatewayKeyProtocolTest.PASSWORD)); assertEquals(1, starts.get());
    }
    @Test void invalidInputAndUntrustedPreflightNeverStartAProcess() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        var client = new GatewayKeyClient(() -> { starts.incrementAndGet(); throw new AssertionError(); }, () -> { throw new Exception("sensitive path"); }, 5000);
        var failure = assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> client.call(GatewayKeyProtocolTest.create(GatewayKeyProtocolTest.id())));
        assertEquals("UNAVAILABLE", failure.getReason()); assertFalse(failure.toString().contains("sensitive"));
        var malformed = GatewayKeyProtocolTest.create("../key");
        assertEquals("INVALID_ARGUMENT", assertThrows(GatewayKeyClient.BeforeDispatch.class, () -> client.call(malformed)).getReason());
        assertEquals(0, starts.get());
    }
    @Test void startFailureIsSanitizedAndProvenToPrecedeDispatch() {
        var client = new GatewayKeyClient(() -> { throw new Exception("sensitive command"); }, () -> {}, 5000);
        assertEquals("UNAVAILABLE", assertThrows(GatewayKeyClient.BeforeDispatch.class,
                () -> client.call(GatewayKeyProtocolTest.create(GatewayKeyProtocolTest.id()))).getReason());
    }
    @Test void postStartFailuresNeverBecomeBeforeDispatchOrRetry() throws Exception {
        for (String mode : new String[] {"exit", "stdout-limit", "stderr-limit", "malformed", "utf8", "timeout", "wrong-id"}) {
            String id = GatewayKeyProtocolTest.id(); Child child;
            switch (mode) {
                case "exit": child = new Child(new byte[0], "sensitive traceback".getBytes(StandardCharsets.UTF_8), 2); break;
                case "stdout-limit": child = new Child(" ".repeat(GatewayKeyProtocol.MAX_FRAME + 1)); break;
                case "stderr-limit": child = new Child(GatewayKeyProtocolTest.success(id).toString().getBytes(StandardCharsets.UTF_8), new byte[2049], 0); break;
                case "utf8": child = new Child(new byte[] {(byte)0xff}, new byte[0], 0); break;
                case "timeout": child = new Child(""); child.timeout = true; break;
                case "wrong-id": child = new Child(GatewayKeyProtocolTest.success(GatewayKeyProtocolTest.id()).toString()); break;
                default: child = new Child("{}{}"); break;
            }
            AtomicInteger starts = new AtomicInteger();
            var client = new GatewayKeyClient(() -> { starts.incrementAndGet(); return child; }, () -> {}, 5000);
            Exception failure = assertThrows(Exception.class, () -> client.call(GatewayKeyProtocolTest.create(id)), mode);
            assertFalse(failure instanceof GatewayKeyClient.BeforeDispatch, mode); assertEquals(1, starts.get(), mode);
            assertFalse(failure.toString().contains("sensitive"), mode);
            if (mode.equals("timeout")) { assertTrue(child.killed); }
        }
    }
}
