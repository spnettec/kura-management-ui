/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;

/** Disposable cross-UID metadata test. It never calls an accepted GWT key writer. */
public final class SharedAdmissionPeerProbe {
    private static void require(boolean value) { if(!value) { throw new AssertionError(); } }
    private static JsonObject request(String id) {
        JsonObject r=GatewayKeyProtocol.request("backup-create");r.addProperty("operationId",id);r.addProperty("passphrase","synthetic-cross-uid-only");return r;
    }
    public static void main(String[] args) throws Exception {
        Path data=Path.of(args[0]),ready=Path.of(args[1]);long deadline=System.nanoTime()+8_000_000_000L;
        while(!Files.exists(ready)) { require(System.nanoTime()<deadline);Thread.sleep(10); }
        BufferedReader commands=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
        String id=UUID.randomUUID().toString();JsonObject original=request(id);
        GatewayKeySenderAdmission sender=new GatewayKeySenderAdmission(data);
        sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,original,"synthetic-admin",()->{
            require(!Files.exists(data.resolve("gateway-key-operations")));
            JsonObject intent=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(data.resolve("gateway-key-admissions").resolve(id).resolve("intent.json")));
            JsonObject namespace=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(data.resolve("gateway-key-admissions").resolve(id).resolve("namespace.json")));
            System.out.println("CORE_RESERVED");System.out.flush();require("CLOSE".equals(commands.readLine()));
            JsonObject close=GatewayKeyProtocol.request("sender-admission-close");close.add("admissionId",intent.get("admissionId"));
            close.addProperty("source","gwt");close.add("namespaceSha256",namespace.get("namespaceSha256"));
            byte[] encoded=close.toString().getBytes(StandardCharsets.UTF_8),reply=null;
            try { reply=new GatewayKeyRootTransport().exchange(encoded);require("NOT_ADMITTED".equals(GatewayKeyGenerationProtocol.strict(reply).get("state").getAsString())); }
            finally { Arrays.fill(encoded,(byte)0);if(reply!=null) { Arrays.fill(reply,(byte)0); } }
            return null;
        });
        System.out.println("CORE_CLOSED");System.out.flush();require("TRY".equals(commands.readLine()));
        String next=UUID.randomUUID().toString();AtomicInteger writers=new AtomicInteger();boolean denied=false;
        try { sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,next,request(next),"synthetic-admin",writers::incrementAndGet); }
        catch(GatewayKeySenderAdmission.NotAdmitted expected) { denied=true; }
        require(denied && writers.get()==0 && !Files.exists(data.resolve("gateway-key-operations")));
        System.out.println("CORE_BLOCKED_AFTER_INTAKE");System.out.flush();require("END".equals(commands.readLine()));
    }
}
