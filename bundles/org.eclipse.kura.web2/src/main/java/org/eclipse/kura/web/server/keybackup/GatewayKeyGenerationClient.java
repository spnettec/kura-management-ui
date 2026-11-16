/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;

public final class GatewayKeyGenerationClient {
    public GwtGatewayKeyGeneration call(JsonObject request) throws Exception {
        GatewayKeyGenerationProtocol.validate(request);
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
        try { return GatewayKeyGenerationProtocol.project(request, new GatewayKeyRootTransport().exchange(bytes)); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }
}
