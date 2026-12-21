/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Fixed public recovery metadata only, using the same authenticated JVM transport. */
public final class GatewayRecoveryClient {
    private static final String REQUEST="{\"schema\":1,\"action\":\"recovery-info\"}";
    private final GatewayKeyClient.Exchange exchange;
    public GatewayRecoveryClient() { this(new GatewayKeyRootTransport()::exchange); }
    GatewayRecoveryClient(GatewayKeyClient.Exchange exchange) { this.exchange=exchange; }
    public String call() throws Exception {
        byte[] bytes=REQUEST.getBytes(StandardCharsets.UTF_8), response=null;
        try {
            response=this.exchange.call(bytes);
            if(response==null || response.length==0 || response.length>GatewayKeyProtocol.MAX_FRAME) { throw new IOException(); }
            return GatewayRecoveryProtocol.project(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response)).toString());
        } catch(Exception failure) { throw new IOException("UNAVAILABLE"); }
        finally { Arrays.fill(bytes,(byte)0);if(response!=null) { Arrays.fill(response,(byte)0); } }
    }
}
