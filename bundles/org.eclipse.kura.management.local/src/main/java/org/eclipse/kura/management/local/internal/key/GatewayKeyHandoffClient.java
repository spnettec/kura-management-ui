/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.GatewayKeyHandoff;

/** No process, caller path, arbitrary Root action, or automatic retry. */
public final class GatewayKeyHandoffClient {
    private final GatewayKeyRootTransport transport;
    public GatewayKeyHandoffClient() { this(new GatewayKeyRootTransport()); }
    GatewayKeyHandoffClient(GatewayKeyRootTransport transport) { this.transport = transport; }
    public GatewayKeyHandoff call(JsonObject request) throws Exception {
        GatewayKeyHandoffProtocol.validate(request);
        byte[] encoded = GatewayKeySenderNamespace.encode(request), response = null;
        try { response = this.transport.exchange(encoded); return GatewayKeyHandoffProtocol.project(request, response); }
        finally { Arrays.fill(encoded, (byte) 0); if (response != null) { Arrays.fill(response, (byte) 0); } }
    }
}
