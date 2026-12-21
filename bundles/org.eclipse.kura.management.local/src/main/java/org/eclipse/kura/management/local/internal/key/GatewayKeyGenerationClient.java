/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.GatewayKeyGeneration;

public final class GatewayKeyGenerationClient {
    public GatewayKeyGeneration call(JsonObject request) throws Exception {
        GatewayKeyGenerationProtocol.validate(request);
        byte[] bytes = GatewayKeySenderNamespace.encode(request), response = null;
        try { response = new GatewayKeyRootTransport().exchange(bytes); return GatewayKeyGenerationProtocol.project(request, response); }
        finally { Arrays.fill(bytes, (byte) 0); if (response != null) { Arrays.fill(response, (byte) 0); } }
    }
}
