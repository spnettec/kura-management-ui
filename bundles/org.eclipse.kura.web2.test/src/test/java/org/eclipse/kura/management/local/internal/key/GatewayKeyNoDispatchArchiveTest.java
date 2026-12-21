/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real private files/namespace framing; Root/Main/systemd replies are explicit models. */
class GatewayKeyNoDispatchArchiveTest {
    @TempDir Path temporary;
    final Map<String,JsonObject> records=new HashMap<>();
    String realm="a".repeat(64);
    int writes,reads;
    boolean loseBefore,loseAfter,rejectPlan,offline;
    Consumer<JsonObject> mutate=ignored->{};
    GatewayKeyNoDispatchArchive archive() throws Exception{return new GatewayKeyNoDispatchArchive(temporary.toRealPath(),this::endpoint);}
    GatewayKeyNoDispatchJournal journal() throws Exception{return new GatewayKeyNoDispatchJournal(temporary.toRealPath(),archive());}
    byte[] endpoint(byte[] bytes) throws Exception {
        if(offline)throw new IOException("modeled Root offline");
        JsonObject wire=GatewayKeyGenerationProtocol.strict(bytes);String action=wire.get("action").getAsString();
        JsonObject result=new JsonObject();result.addProperty("schema",1);
        if("gwt-sender-namespace".equals(action)){
            result.addProperty("namespaceSha256",realm);result.addProperty("rootDevice","1");result.addProperty("rootInode","2");return raw(result);
        }
        if("gwt-sender-bind".equals(action)){
            result=wire.deepCopy();result.remove("action");result.addProperty("purpose","yofc.kura.gwt-sender-namespace.v1");
            result.addProperty("state","GWT_SENDER_BOUND");return raw(result);
        }
        assertEquals("gwt-bound-request",action);assertEquals(realm,wire.getAsJsonObject("binding").get("namespaceSha256").getAsString());
        JsonObject request=wire.getAsJsonObject("request");action=request.get("action").getAsString();String admission=request.get("admissionId").getAsString();
        if("sender-private-fence-read".equals(action)){
            reads++;result=records.get(admission);
            if(result==null){result=new JsonObject();result.addProperty("schema",1);result.addProperty("state","NOT_RECORDED");result.addProperty("admissionId",admission);result.addProperty("scope","PRIVATE_FENCE_ONLY");}
        }else{
            assertTrue(action.equals("sender-private-fence")||action.equals("sender-private-fence-plan"));
            if(action.endsWith("-plan")&&rejectPlan)throw new IOException("modeled original reservation exists");
            JsonObject intent=request.getAsJsonObject("intent");boolean handoff=request.get("kind").getAsString().equals("HANDOFF");
            String id=intent.get(handoff?"handoffId":"operationId").getAsString();JsonObject proof=new JsonObject();
            for(String key:new String[]{"dataDirectory","dataDevice","dataInode","dataUid","kind","receiptSha256"})proof.add(key,request.get(key));
            proof.addProperty("metadataSha256","d".repeat(64));TreeSet<String> ids=new TreeSet<>();ids.add(id);
            if(handoff){ids.add(intent.get("publicationId").getAsString());ids.add(intent.get("startOperationId").getAsString());}
            JsonArray blocked=new JsonArray();ids.forEach(blocked::add);proof.add("blockedIds",blocked);
            result.addProperty("state",action.endsWith("-plan")?"PRIVATE_FENCE_PLAN":"PRIVATE_FENCE_RECORDED");
            for(String key:new String[]{"source","namespaceSha256","admissionId"})result.add(key,request.get(key));
            result.add("privateProof",proof);result.addProperty("credentialsChanged",false);result.addProperty("startRequested",false);
            if(action.endsWith("-plan")){
                result.addProperty("directory",handoff?"handoffs":"operations");result.addProperty("operationId",id);result.add("action",intent.get("action"));
            }else{
                assertTrue(Files.isRegularFile(slot(id).resolve("archive.json")),"private original fence ID precedes Root mutation");writes++;
                if(loseBefore)throw new IOException("modeled lost reply before Root publication");
                result.addProperty("nativeOperationId",id);result.add("nativeAction",intent.get("action"));result.addProperty("receiptSha256","e".repeat(64));
                records.put(admission,result.deepCopy());if(loseAfter)throw new IOException("modeled lost reply after Root publication");
            }
        }
        result=result.deepCopy();mutate.accept(result);return raw(result);
    }
    static byte[] raw(JsonObject value){return value.toString().getBytes(StandardCharsets.UTF_8);}
    Path slot(String id){return temporary.resolve("gateway-key-not-dispatched").resolve(id);}
    String record() throws Exception{
        String id=GatewayKeyProtocolTest.id();JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",id);request.addProperty("passphrase","synthetic-private-password");
        journal().record(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,GatewayKeyNoDispatchJournal.metadata(GatewayKeyWorkflowAdmission.Kind.LEGACY,request,"管理员"));return id;
    }
    @Test void positiveRootProofReleasesCapacityWhileAllOriginalFilesAndOldIdsRemain() throws Exception{
        String id=record();for(int i=1;i<64;i++)record();var before=GatewayKeyJournalTest.files(slot(id));
        assertThrows(IOException.class,this::record);
        assertEquals("PRIVATE_FENCE_RECORDED",archive().archive(id,journal().original(id)).get("state").getAsString());
        String next=record();assertNotEquals(id,next);assertEquals(65,journal().list().size());assertNotNull(journal().read(id));
        for(var entry:before.entrySet())assertEquals(entry.getValue(),GatewayKeyJournalTest.files(slot(id)).get(entry.getKey()));
        assertEquals(1,writes);assertThrows(Exception.class,()->journal().record(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,
            GatewayKeyGenerationProtocol.strict(journal().original(id)).getAsJsonObject("request")));
    }
    @Test void lostReplyAfterRootPublicationUsesOnlyTheOriginalReadAndSurvivesRestart() throws Exception{
        String id=record();loseAfter=true;assertThrows(IOException.class,()->archive().archive(id,journal().original(id)));
        var before=GatewayKeyJournalTest.files(slot(id));loseAfter=false;
        assertTrue(archive().archived(id,journal().original(id)));archive().archive(id,journal().original(id));
        assertEquals(before,GatewayKeyJournalTest.files(slot(id)));assertEquals(1,writes);assertTrue(reads>=2);
    }
    @Test void missingRootProofNeverBecomesALaterWriterOrFreesAPrivateSlot() throws Exception{
        String id=record();for(int i=1;i<64;i++)record();loseBefore=true;
        assertThrows(IOException.class,()->archive().archive(id,journal().original(id)));loseBefore=false;
        assertFalse(archive().archived(id,journal().original(id)));
        assertEquals("NOT_RECORDED",archive().archive(id,journal().original(id)).get("state").getAsString());
        assertEquals(1,writes);assertEquals(64,journal().list().size());assertThrows(IOException.class,this::record);
    }
    @Test void rejectedRootPreviewDoesNotStrandAPrivateArchiveIntent() throws Exception{
        String id=record();rejectPlan=true;assertThrows(IOException.class,()->archive().archive(id,journal().original(id)));
        assertFalse(Files.exists(slot(id).resolve("archive.json")));assertEquals(0,writes);assertNotNull(journal().read(id));
    }
    @Test void queryRefusesAChangedRealmDataBindingAndForeignRootReceipt() throws Exception{
        String id=record();archive().archive(id,journal().original(id));var before=GatewayKeyJournalTest.files(slot(id));
        for(String key:new String[]{"receiptSha256","dataInode","dataUid"}){
            mutate=result->{if(result.has("privateProof"))result.getAsJsonObject("privateProof").addProperty(key,key.equals("dataUid")?"999":"f".repeat(64));};
            assertThrows(IOException.class,()->archive().archived(id,journal().original(id)));
        }
        mutate=ignored->{};realm="b".repeat(64);assertThrows(IOException.class,()->archive().archived(id,journal().original(id)));
        assertEquals(before,GatewayKeyJournalTest.files(slot(id)));assertEquals(1,writes);
    }
    @Test void tornLocalArchiveIntentNeverAllowsASecondMetadataOrKeyWriter() throws Exception{
        String id=record();Files.writeString(slot(id).resolve("archive.json"),"{");
        Files.setPosixFilePermissions(slot(id).resolve("archive.json"),PosixFilePermissions.fromString("rw-------"));
        assertThrows(Exception.class,()->journal().read(id));assertThrows(Exception.class,()->journal().list());
        assertThrows(Exception.class,()->archive().archive(id,Files.readAllBytes(slot(id).resolve("receipt.json"))));assertEquals(0,writes);
    }
    @Test void aCopiedPublicOrLinkedArchiveIntentCannotReleaseCapacity() throws Exception{
        String id=record();archive().archive(id,journal().original(id));Path path=slot(id).resolve("archive.json");
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-r-----"));assertThrows(IOException.class,()->journal().list());
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));Path link=temporary.resolve("linked");Files.createLink(link,path);
        assertThrows(IOException.class,()->journal().list());Files.delete(link);
        JsonObject changed=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(path));changed.addProperty("admissionId",GatewayKeyProtocolTest.id());
        Files.write(path,raw(changed));assertFalse(archive().archived(id,journal().original(id)));assertEquals(1,writes);
    }
    @Test void RootUnavailabilityPreservesOriginalReadsAndRefusesNewCapacity() throws Exception{
        String id=record();archive().archive(id,journal().original(id));offline=true;var before=GatewayKeyJournalTest.files(slot(id));
        assertNotNull(journal().read(id));assertThrows(IOException.class,()->journal().list());assertThrows(IOException.class,this::record);
        assertEquals(before,GatewayKeyJournalTest.files(slot(id)));assertEquals(1,writes);
    }
    @Test void handoffProofKeepsTheThreePermanentFutureWriterIds() throws Exception{
        JsonObject request=GatewayKeyHandoffProtocolTest.intent();String id=request.get("handoffId").getAsString();
        journal().record(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id,request);var result=archive().archive(id,journal().original(id));
        assertEquals(3,result.getAsJsonObject("privateProof").getAsJsonArray("blockedIds").size());assertTrue(archive().archived(id,journal().original(id)));
        assertNotNull(journal().read(id));assertEquals(1,writes);
    }
}
