/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GatewayKeyClientTest {
    @Test void typedResultUsesExactlyOneBoundedExchangeAndWipesBothWireBuffers() throws Exception {
        String id=GatewayKeyProtocolTest.id();byte[] reply=GatewayKeyProtocolTest.success(id).toString().getBytes(StandardCharsets.UTF_8);
        byte[][] sent=new byte[1][];AtomicInteger calls=new AtomicInteger();var request=GatewayKeyProtocolTest.create(id);
        var client=new GatewayKeyClient(bytes->{calls.incrementAndGet();sent[0]=bytes;assertEquals(request.toString(),new String(bytes,StandardCharsets.UTF_8));return reply;});
        var result=client.call(request);assertEquals("SUCCEEDED",result.state);assertEquals(1,calls.get());assertFalse(result.backupJson.contains(GatewayKeyProtocolTest.PASSWORD));
        assertArrayEquals(new byte[sent[0].length],sent[0]);assertArrayEquals(new byte[reply.length],reply);
    }
    @Test void invalidArgumentsNeverEnterTheSocketTransport() {
        AtomicInteger calls=new AtomicInteger();var client=new GatewayKeyClient(bytes->{calls.incrementAndGet();throw new AssertionError();});
        assertEquals("INVALID_ARGUMENT",assertThrows(GatewayKeyClient.BeforeDispatch.class,()->client.call(GatewayKeyProtocolTest.create("../key"))).getReason());assertEquals(0,calls.get());
    }
    @Test void provenBeforeWriteFailureRetainsItsClassificationAndWipesTheRequest() {
        for(String reason:new String[]{"UNAVAILABLE","BUSY"}) {
            byte[][] sent=new byte[1][];var client=new GatewayKeyClient(bytes->{sent[0]=bytes;throw new GatewayKeyClient.BeforeDispatch(reason);});
            assertEquals(reason,assertThrows(GatewayKeyClient.BeforeDispatch.class,()->client.call(GatewayKeyProtocolTest.create(GatewayKeyProtocolTest.id()))).getReason());
            assertArrayEquals(new byte[sent[0].length],sent[0]);
        }
    }
    @Test void failuresAfterExchangeEntryAreUnknownSanitizedAndNeverRetried() throws Exception {
        String id=GatewayKeyProtocolTest.id();
        byte[][] invalid={null,new byte[0],new byte[GatewayKeyProtocol.MAX_FRAME+1],"{}{}".getBytes(StandardCharsets.UTF_8),new byte[]{(byte)0xff},GatewayKeyProtocolTest.success(GatewayKeyProtocolTest.id()).toString().getBytes(StandardCharsets.UTF_8)};
        for(byte[] reply:invalid) {
            AtomicInteger calls=new AtomicInteger();var client=new GatewayKeyClient(bytes->{calls.incrementAndGet();return reply;});
            Exception failure=assertThrows(IOException.class,()->client.call(GatewayKeyProtocolTest.create(id)));
            assertEquals("UNKNOWN",failure.getMessage());assertEquals(1,calls.get());
            if(reply!=null) { assertArrayEquals(new byte[reply.length],reply); }
        }
        AtomicInteger calls=new AtomicInteger();var client=new GatewayKeyClient(bytes->{calls.incrementAndGet();throw new IOException("private socket detail");});
        Exception failure=assertThrows(IOException.class,()->client.call(GatewayKeyProtocolTest.create(id)));assertEquals("UNKNOWN",failure.getMessage());assertEquals(1,calls.get());
    }
    @Test void genericRootErrorsAndMissingOriginalRepliesAreStillUncertain() throws Exception {
        String id=GatewayKeyProtocolTest.id();
        var missing=new GatewayKeyClient(bytes->"{\"schema\":1,\"state\":\"NOT_FOUND\"}".getBytes(StandardCharsets.UTF_8)).call(GatewayKeyProtocolTest.original(id));
        assertEquals("UNKNOWN",missing.state);assertTrue(missing.originalNotRecorded);
        var error=new GatewayKeyClient(bytes->"{\"schema\":1,\"error\":\"BUSY\"}".getBytes(StandardCharsets.UTF_8)).call(GatewayKeyProtocolTest.create(id));
        assertEquals("UNKNOWN",error.state);assertFalse(error.originalNotRecorded);
    }
    @Test void realUnixConnectionUsesTheExistingPeerAndFramingChecksWithoutAHelper() throws Exception {
        String id=GatewayKeyProtocolTest.id();var request=GatewayKeyProtocolTest.create(id);
        try(var fixture=new GatewayKeyRootTransportTest.Fixture(peer->{
            var input=new java.io.DataInputStream(java.nio.channels.Channels.newInputStream(peer));int length=input.readInt();assertTrue(length>0 && length<=GatewayKeyProtocol.MAX_FRAME);
            assertEquals(request.toString(),new String(input.readNBytes(length),StandardCharsets.UTF_8));assertEquals(-1,input.read());
            byte[] reply=GatewayKeyProtocolTest.success(id).toString().getBytes(StandardCharsets.UTF_8);var output=new java.io.DataOutputStream(java.nio.channels.Channels.newOutputStream(peer));output.writeInt(reply.length);output.write(reply);
        })) { assertEquals("SUCCEEDED",new GatewayKeyClient(fixture.client()).call(request).state);assertEquals(1,fixture.accepted.get()); }
    }
}
