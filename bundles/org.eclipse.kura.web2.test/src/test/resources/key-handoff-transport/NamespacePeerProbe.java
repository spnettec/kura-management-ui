/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;

/** Disposable Linux metadata test only. No request can invoke an accepted key writer. */
public final class NamespacePeerProbe {
    private static void require(boolean condition) { if (!condition) { throw new AssertionError(); } }
    public static void main(String[] args) throws Exception {
        Path data=Path.of(args[0]), alternate=Path.of(args[1]), ready=Path.of(args[2]);
        long deadline=System.nanoTime()+5_000_000_000L;
        while(!Files.exists(ready)) { require(System.nanoTime()<deadline);Thread.sleep(10); }
        JsonObject write=GatewayKeyProtocol.request("backup-create");
        write.addProperty("operationId","93e6706b-d406-4b2a-aac8-aa58474ddd26");
        write.addProperty("passphrase","synthetic-no-key-write");
        if(args[3].equals("foreign")) {
            AtomicInteger callbacks=new AtomicInteger();boolean refused=false;
            try { new GatewayKeySenderNamespace(data).call(write,callbacks::incrementAndGet); }
            catch(Exception expected) { refused=true; }
            require(refused && callbacks.get()==0);System.out.println("FOREIGN_PID_REFUSED");return;
        }
        JsonObject original=GatewayKeyProtocol.request("operation-read");
        original.addProperty("operationId",write.get("operationId").getAsString());
        var first=new GatewayKeySenderNamespace(data).call(write,()->new GatewayKeyClient().call(original));
        require(first.originalNotRecorded && "UNKNOWN".equals(first.state));
        byte[] marker=Files.readAllBytes(data.resolve("gateway-key-namespace.json"));
        var queried=new GatewayKeySenderNamespace(data).call(original,()->new GatewayKeyClient().call(original));
        require(queried.originalNotRecorded && "UNKNOWN".equals(queried.state));
        require(Arrays.equals(marker,Files.readAllBytes(data.resolve("gateway-key-namespace.json"))));
        var rejected=new GatewayKeyClient().call(write);
        require("FORBIDDEN".equals(rejected.error));
        new GatewayKeySenderNamespace(data).call(write,()->{
            byte[] encoded=GatewayKeySenderNamespace.encode(original), reply=null;
            try {
                JsonObject outer=GatewayKeyGenerationProtocol.strict(encoded);
                outer.getAsJsonObject("binding").addProperty("dataInode","999");
                reply=new GatewayKeyRootTransport().exchange(outer.toString().getBytes(StandardCharsets.UTF_8));
                require("CONFLICT".equals(GatewayKeyGenerationProtocol.strict(reply).get("error").getAsString()));
            } finally { Arrays.fill(encoded,(byte)0);if(reply!=null) { Arrays.fill(reply,(byte)0); } }
            return null;
        });
        AtomicInteger callbacks=new AtomicInteger();boolean refused=false;
        try { new GatewayKeySenderNamespace(alternate).call(write,callbacks::incrementAndGet); }
        catch(Exception expected) { refused=true; }
        require(refused && callbacks.get()==0);
        require(Arrays.equals(marker,Files.readAllBytes(data.resolve("gateway-key-namespace.json"))));
        System.out.println("NAMESPACE_NATIVE_METADATA_OK");
    }
}
