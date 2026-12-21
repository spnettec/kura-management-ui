/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GatewayRecoveryClientTest {
    @Test void readerCanSendOnlyTheFixedMetadataRequestOnceAndWipesWireBuffers() throws Exception {
        AtomicInteger calls=new AtomicInteger();byte[][] sent=new byte[1][];byte[] reply=GatewayRecoveryProtocolTest.info().toString().getBytes(StandardCharsets.UTF_8);
        String result=new GatewayRecoveryClient(bytes->{calls.incrementAndGet();sent[0]=bytes;assertEquals("{\"schema\":1,\"action\":\"recovery-info\"}",new String(bytes,StandardCharsets.UTF_8));return reply;}).call();
        assertEquals(GatewayRecoveryProtocolTest.info().toString(),result);assertEquals(1,calls.get());assertArrayEquals(new byte[sent[0].length],sent[0]);assertArrayEquals(new byte[reply.length],reply);
    }
    @Test void failedPeerOrSocketPreflightStaysUnavailableAndNeverRetries() {
        AtomicInteger calls=new AtomicInteger();
        var client=new GatewayRecoveryClient(bytes->{calls.incrementAndGet();throw new GatewayKeyClient.BeforeDispatch("UNAVAILABLE");});
        Exception failure=assertThrows(IOException.class,client::call);assertEquals("UNAVAILABLE",failure.getMessage());assertEquals(1,calls.get());
    }
    @Test void protocolAndTransportFailuresAreBoundedSanitizedAndNeverRetried() throws Exception {
        for(byte[] reply:new byte[][]{null,new byte[0],new byte[GatewayKeyProtocol.MAX_FRAME+1],new byte[]{(byte)0xff},"{}{}".getBytes(StandardCharsets.UTF_8)}) {
            AtomicInteger calls=new AtomicInteger();var client=new GatewayRecoveryClient(bytes->{calls.incrementAndGet();return reply;});
            assertEquals("UNAVAILABLE",assertThrows(IOException.class,client::call).getMessage());assertEquals(1,calls.get());if(reply!=null){assertArrayEquals(new byte[reply.length],reply);}
        }
        AtomicInteger calls=new AtomicInteger();var client=new GatewayRecoveryClient(bytes->{calls.incrementAndGet();throw new IOException("private traceback");});
        assertEquals("UNAVAILABLE",assertThrows(IOException.class,client::call).getMessage());assertEquals(1,calls.get());
    }
}
