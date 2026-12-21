/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.IOException;
import java.util.Arrays;
import com.google.gson.JsonObject;

/** Disposable cross-UID metadata test. It never calls an accepted GWT key writer. */
public final class SharedAdmissionPeerProbe {
    private static void require(boolean value) { if(!value) { throw new AssertionError(); } }
    private static JsonObject request(String id) {
        JsonObject r=GatewayKeyProtocol.request("backup-create");r.addProperty("operationId",id);r.addProperty("passphrase","synthetic-cross-uid-only");return r;
    }
    private static void retained(Path data,GatewayKeySenderAdmission sender,GatewayKeyWorkflowAdmission.Kind kind)throws Exception{
        String id=UUID.randomUUID().toString();JsonObject request;
        if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY)request=request(id);
        else if(kind==GatewayKeyWorkflowAdmission.Kind.GENERATION){
            request=GatewayKeyProtocol.request("generation-prepare");request.addProperty("operationId",id);request.addProperty("passphrase","synthetic-cross-uid-only");
            JsonObject source=new JsonObject();source.addProperty("keySha256","1".repeat(64));source.add("ringSha256",com.google.gson.JsonNull.INSTANCE);request.add("expectedSource",source);
        }else{
            request=GatewayKeyProtocol.request("generation-handoff-create");request.addProperty("handoffId",id);request.addProperty("operator","synthetic-admin");
            for(String key:new String[]{"preparationId","verificationId","publicationId","startOperationId"})request.addProperty(key,UUID.randomUUID().toString());
            request.addProperty("expectedRingSha256","1".repeat(64));request.addProperty("expectedCohortSha256","2".repeat(64));
        }
        GatewayKeyWorkflowAdmission gate=new GatewayKeyWorkflowAdmission(data,identity->{JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",identity);return new GatewayKeyClient().call(read);},
            read->new GatewayKeyGenerationClient().call(read),read->new GatewayKeyHandoffClient().call(read),sender);
        gate.submit(kind,id,request,"synthetic-admin",()->{
            if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY)return new GatewayKeyJournal(data.resolve("gateway-key-operations")).submit(id,"backup-create","synthetic-admin",null,null,()->{throw new IOException("before original intake");},identity->{JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",identity);return new GatewayKeyClient().call(read);});
            if(kind==GatewayKeyWorkflowAdmission.Kind.GENERATION)return new GatewayKeyGenerationJournal(data.resolve("gateway-key-generations")).submit(request,"synthetic-admin",read->{throw new IOException("before original intake");});
            return new GatewayKeyHandoffJournal(data.resolve("gateway-key-handoffs")).submit(request,read->{throw new IOException("before original intake");});
        });
        JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(kind,request,"synthetic-admin"),before=GatewayKeyRetainedIntent.snapshot(data,kind,id,metadata);
        require(gate.originalReceipt(kind,id,"synthetic-admin")==null);
        require(gate.senderAdmissions("synthetic-admin").stream().anyMatch(row->id.equals(row.operationId) && row.closeAllowed));
        gate.closeSenderAdmission(kind,id,"synthetic-admin");var proof=gate.originalReceipt(kind,id,"synthetic-admin");require(proof!=null);
        require(before.equals(GatewayKeyRetainedIntent.snapshot(data,kind,id,metadata)));
        require(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY?"NOT_ADMITTED".equals(proof.legacyResult().state):kind==GatewayKeyWorkflowAdmission.Kind.GENERATION?"NOT_ADMITTED".equals(proof.generationResult().state):"NOT_ADMITTED".equals(proof.handoffResult().state));
        AtomicInteger late=new AtomicInteger();try{gate.submit(kind,id,request,"synthetic-admin",late::incrementAndGet);throw new AssertionError();}catch(GatewayKeyWorkflowAdmission.NotDispatched expected){require(late.get()==0);}
        Path slot=data.resolve("gateway-key-admissions").resolve(id);JsonObject attempt=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(slot.resolve("intent.json"))),realm=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(slot.resolve("namespace.json")));
        byte[] bound=new GatewayKeySenderNamespace(data).call(request,()->GatewayKeySenderNamespace.encode(request));
        JsonObject outer=GatewayKeyProtocol.request("sender-command");outer.add("admissionId",attempt.get("admissionId"));outer.addProperty("source","gwt");outer.add("namespaceSha256",realm.get("namespaceSha256"));outer.add("request",GatewayKeyGenerationProtocol.strict(bound));Arrays.fill(bound,(byte)0);
        byte[] wire=outer.toString().getBytes(StandardCharsets.UTF_8),response=null;
        try{response=new GatewayKeyRootTransport().exchange(wire);JsonObject result=GatewayKeyGenerationProtocol.strict(response);require("UNRESOLVED_OPERATION".equals(result.get("error").getAsString()));}
        finally{Arrays.fill(wire,(byte)0);if(response!=null)Arrays.fill(response,(byte)0);}
    }
    public static void main(String[] args) throws Exception {
        Path data=Path.of(args[0]),ready=Path.of(args[1]);long deadline=System.nanoTime()+8_000_000_000L;
        while(!Files.exists(ready)) { require(System.nanoTime()<deadline);Thread.sleep(10); }
        BufferedReader commands=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
        String id=UUID.randomUUID().toString();JsonObject original=request(id);
        GatewayKeySenderAdmission sender=new GatewayKeySenderAdmission(data);
        sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,original,"synthetic-admin",()->{
            require(!Files.exists(data.resolve("gateway-key-operations")));
            var row=sender.list("synthetic-admin").get(0);require("RESERVED".equals(row.state) && row.closeAllowed && id.equals(row.operationId));
            System.out.println("CORE_RESERVED");System.out.flush();require("CLOSE".equals(commands.readLine()));
            GatewayKeyWorkflowAdmission gate=new GatewayKeyWorkflowAdmission(data,identity->{
                JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",identity);return new GatewayKeyClient().call(read);
            },request->null,request->null,sender);
            gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,"synthetic-admin");
            require("NOT_DISPATCHED".equals(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,"synthetic-admin").legacyResult().state));
            require(!gate.senderAdmissions("synthetic-admin").get(0).closeAllowed);
            return null;
        });
        for(var kind:GatewayKeyWorkflowAdmission.Kind.values())retained(data,sender,kind);
        System.out.println("CORE_CLOSED");System.out.flush();require("TRY".equals(commands.readLine()));
        String next=UUID.randomUUID().toString();AtomicInteger writers=new AtomicInteger();boolean denied=false;
        try { sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,next,request(next),"synthetic-admin",writers::incrementAndGet); }
        catch(GatewayKeySenderAdmission.NotAdmitted expected) { denied=true; }
        require(denied && writers.get()==0 && !Files.exists(data.resolve("gateway-key-operations").resolve(next)));
        System.out.println("CORE_BLOCKED_AFTER_INTAKE");System.out.flush();require("END".equals(commands.readLine()));
    }
}
