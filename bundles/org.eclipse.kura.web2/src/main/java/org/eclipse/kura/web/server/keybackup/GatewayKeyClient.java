/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;

/** The v1 codec over the same authenticated JVM connection used by generation/handoff. */
public final class GatewayKeyClient {
    @FunctionalInterface interface Exchange { byte[] call(byte[] request) throws Exception; }
    /** Only failures proven to precede the first socket write may become local rejections. */
    public static final class BeforeDispatch extends Exception {
        private static final long serialVersionUID = 1L;
        private final String reason;
        BeforeDispatch(String reason) { super(reason); this.reason = reason; }
        public String getReason() { return this.reason; }
    }
    private final Exchange exchange;
    public GatewayKeyClient() { this(new GatewayKeyRootTransport()::exchange); }
    GatewayKeyClient(Exchange exchange) { this.exchange = exchange; }
    GatewayKeyClient(GatewayKeyRootTransport transport) { this(transport::exchange); }

    public GwtGatewayKeyResult call(JsonObject request) throws Exception {
        try { GatewayKeyProtocol.validateRequest(request); }
        catch (Exception failure) { throw new BeforeDispatch("INVALID_ARGUMENT"); }
        byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8), response=null;
        try {
            response=this.exchange.call(bytes);
            if (response==null || response.length==0 || response.length>GatewayKeyProtocol.MAX_FRAME) { throw new IOException(); }
            return GatewayKeyProtocol.project(request,StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response)).toString());
        } catch (BeforeDispatch failure) { throw failure; }
        catch (Exception failure) { throw new IOException("UNKNOWN"); }
        finally { Arrays.fill(bytes,(byte)0); if(response!=null) { Arrays.fill(response,(byte)0); } }
    }
}
