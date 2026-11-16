/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;

public final class GatewayKeyGenerationClient {
    public GwtGatewayKeyGeneration call(JsonObject request) throws Exception {
        GatewayKeyGenerationProtocol.validate(request);
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8), response = null;
        try { response = new GatewayKeyRootTransport().exchange(bytes); return GatewayKeyGenerationProtocol.project(request, response); }
        finally { Arrays.fill(bytes, (byte) 0); if (response != null) { Arrays.fill(response, (byte) 0); } }
    }
}
