/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;

/** No process, caller path, arbitrary Root action, or automatic retry. */
public final class GatewayKeyHandoffClient {
    private final GatewayKeyRootTransport transport;
    public GatewayKeyHandoffClient() { this(new GatewayKeyRootTransport()); }
    GatewayKeyHandoffClient(GatewayKeyRootTransport transport) { this.transport = transport; }
    public GwtGatewayKeyHandoff call(JsonObject request) throws Exception {
        GatewayKeyHandoffProtocol.validate(request);
        byte[] encoded = request.toString().getBytes(StandardCharsets.UTF_8), response = null;
        try { response = this.transport.exchange(encoded); return GatewayKeyHandoffProtocol.project(request, response); }
        finally { Arrays.fill(encoded, (byte) 0); if (response != null) { Arrays.fill(response, (byte) 0); } }
    }
}
