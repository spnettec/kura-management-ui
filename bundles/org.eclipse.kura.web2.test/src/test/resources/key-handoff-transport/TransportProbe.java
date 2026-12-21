/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Run only against the isolated framing fixture, never against a live Root service. */
public final class TransportProbe {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        byte[] request = "{\"schema\":1,\"action\":\"generation-handoff-read\",\"handoffId\":\"c92d40a1-5b13-4ec9-b85c-37cc5d0f44cc\"}".getBytes(StandardCharsets.UTF_8);
        try {
            byte[] response = new GatewayKeyRootTransport().exchange(request);
            if (!mode.equals("ok") || !new String(response, StandardCharsets.UTF_8).equals("{}")) { throw new AssertionError(); }
        } catch (GatewayKeyClient.BeforeDispatch failure) {
            if (!mode.equals("before") || !failure.getReason().equals("UNAVAILABLE")) { throw new AssertionError(); }
        } catch (IOException failure) {
            if (!mode.equals("unknown") || !failure.getMessage().equals("UNKNOWN")) { throw new AssertionError(); }
        }
        System.out.println("TRANSPORT_PROBE_OK " + ProcessHandle.current().pid());
    }
}
