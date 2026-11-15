/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GatewayRecoveryClientTest {
    @Test void readerCanSendOnlyTheFixedMetadataRequestOnce() throws Exception {
        var child = new GatewayKeyClientTest.Child(GatewayRecoveryProtocolTest.info().toString());
        AtomicInteger starts = new AtomicInteger();
        String result = new GatewayRecoveryClient(() -> { starts.incrementAndGet(); return child; }, () -> {}, 5000).call();
        assertEquals(GatewayRecoveryProtocolTest.info().toString(), result);
        assertEquals("{\"schema\":1,\"action\":\"recovery-info\"}", child.input.toString(StandardCharsets.UTF_8));
        assertEquals(1, starts.get());
    }
    @Test void failedTrustPreflightCannotStartAnyProcess() {
        AtomicInteger starts = new AtomicInteger();
        var client = new GatewayRecoveryClient(() -> { starts.incrementAndGet(); throw new AssertionError(); },
                () -> { throw new IllegalStateException(); }, 5000);
        assertThrows(Exception.class, client::call); assertEquals(0, starts.get());
    }
    @Test void processAndProtocolFailuresNeverRetryAndTimeoutClosesTheReader() throws Exception {
        for (String mode : new String[] {"exit", "stdout", "stderr", "utf8", "timeout", "malformed"}) {
            GatewayKeyClientTest.Child child;
            switch (mode) {
                case "exit": child = new GatewayKeyClientTest.Child(new byte[0], "private traceback".getBytes(StandardCharsets.UTF_8), 2); break;
                case "stdout": child = new GatewayKeyClientTest.Child(" ".repeat(GatewayKeyProtocol.MAX_FRAME + 1)); break;
                case "stderr": child = new GatewayKeyClientTest.Child(GatewayRecoveryProtocolTest.info().toString().getBytes(StandardCharsets.UTF_8), new byte[2049], 0); break;
                case "utf8": child = new GatewayKeyClientTest.Child(new byte[] {(byte)0xff}, new byte[0], 0); break;
                case "timeout": child = new GatewayKeyClientTest.Child(""); child.timeout = true; break;
                default: child = new GatewayKeyClientTest.Child("{}{}"); break;
            }
            AtomicInteger starts = new AtomicInteger();
            var client = new GatewayRecoveryClient(() -> { starts.incrementAndGet(); return child; }, () -> {}, 5000);
            assertThrows(Exception.class, client::call); assertEquals(1, starts.get());
            if (mode.equals("timeout")) { assertTrue(child.killed); }
        }
    }
}
