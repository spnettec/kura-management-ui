/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real private files/locks/namespace framing. All Root outcomes/Main/systemd are explicit models. */
class GatewayKeyPrivateArchiveTest {
    @TempDir Path temporary;
    String realm="a".repeat(64);
    final Map<String,JsonObject> correlations=new HashMap<>(),owners=new HashMap<>(),requests=new HashMap<>();
    final Map<String,org.eclipse.kura.web.shared.model.GwtGatewayKeyResult> legacy=new HashMap<>();
    final GatewayKeyGenerationJournalTest.Root generation=new GatewayKeyGenerationJournalTest.Root();
    final Map<String,GatewayKeyHandoffJournalTest.Root> handoffs=new HashMap<>();
    int firstWrites,continuations;
    boolean loseBeforeIntent,loseAfterIntent,loseAfterReceipt,offline;
    @BeforeEach void bind()throws Exception{
        new GatewayKeySenderNamespace(temporary.toRealPath(),this::endpoint).call(GatewayKeyProtocol.request("backup-create"),()->null);
    }
    GatewayKeyPrivateArchive history()throws Exception{return new GatewayKeyPrivateArchive(temporary.toRealPath(),this::endpoint);}
    String key(JsonObject ref){return ref.get("directory").getAsString()+":"+ref.get("operationId").getAsString();}
    JsonObject entry(JsonObject ref)throws Exception{JsonObject e=ref.deepCopy();e.addProperty("sha256",GatewayKeyJournal.hash(key(ref).getBytes(StandardCharsets.US_ASCII)));return e;}
    JsonArray entries(JsonArray refs)throws Exception{JsonArray a=new JsonArray();for(var ref:refs)a.add(entry(ref.getAsJsonObject()));return a;}
    byte[] endpoint(byte[] raw)throws Exception{
        if(offline)throw new IOException("modeled Root unavailable");JsonObject wire=GatewayKeyGenerationProtocol.strict(raw);String action=wire.get("action").getAsString();
        JsonObject result=GatewayKeyProtocol.request("unused");result.remove("action");
        if(action.equals("gwt-sender-namespace")){result.addProperty("namespaceSha256",realm);result.addProperty("rootDevice","1");result.addProperty("rootInode","2");return bytes(result);}
        if(action.equals("gwt-sender-bind")){result=wire.deepCopy();result.remove("action");result.addProperty("purpose","yofc.kura.gwt-sender-namespace.v1");result.addProperty("state","GWT_SENDER_BOUND");return bytes(result);}
        if(action.equals("sender-reserve")||action.equals("sender-admission-read")){
            String admission=wire.get("admissionId").getAsString();JsonObject c=correlations.get("sender-admissions:"+admission);
            if(action.equals("sender-reserve")){
                JsonObject nativeRequest=wire.getAsJsonObject("request").getAsJsonObject("request");c=new JsonObject();c.addProperty("kind","ADMISSION");c.addProperty("source","gwt");c.addProperty("actorUid",((Number)Files.getAttribute(temporary,"unix:uid")).longValue());c.addProperty("outcome","NOT_ADMITTED");
                JsonObject target=new JsonObject();target.addProperty("directory","operations");target.add("operationId",nativeRequest.get("operationId"));target.add("action",nativeRequest.get("action"));target.addProperty("continuation",false);c.add("target",target);correlations.put("sender-admissions:"+admission,c);
            }
            result.addProperty("admissionId",admission);result.addProperty("source","gwt");result.add("namespaceSha256",wire.get("namespaceSha256"));result.addProperty("state","NOT_ADMITTED");result.addProperty("newlyReserved",false);
            result.add("nativeOperationId",c.getAsJsonObject("target").get("operationId"));result.add("nativeAction",c.getAsJsonObject("target").get("action"));return bytes(result);
        }
        assertEquals("gwt-bound-request",action);JsonObject r=wire.getAsJsonObject("request");action=r.get("action").getAsString();assertEquals(realm,r.get("namespaceSha256").getAsString());
        if(action.equals("journal-archive-reference-read")){
            JsonObject ref=new JsonObject();ref.add("directory",r.get("directory"));ref.add("operationId",r.get("operationId"));JsonObject correlation=correlations.get(key(ref));
            if(correlation==null)throw new IOException("ARCHIVE_UNSETTLED");JsonObject proof=owners.get(key(ref));
            result.addProperty("state",proof==null?"ARCHIVABLE":proof.get("state").getAsString());result.add("namespaceSha256",r.get("namespaceSha256"));
            result.add("entry",entry(ref));result.add("correlation",correlation.deepCopy());result.add("archive",proof==null?com.google.gson.JsonNull.INSTANCE:proof.deepCopy());result.addProperty("continuationAllowed",proof!=null);
            result.addProperty("credentialsChanged",false);result.addProperty("startRequested",false);return bytes(result);
        }
        if(action.equals("journal-archive-plan")){
            JsonArray entries=entries(r.getAsJsonArray("entries"));result.addProperty("state","ARCHIVE_PLAN");result.add("namespaceSha256",r.get("namespaceSha256"));result.add("entries",entries);
            result.addProperty("entriesSha256",GatewayKeyGenerationProtocol.sha(entries));result.addProperty("originalsRetained",true);result.addProperty("credentialsChanged",false);result.addProperty("startRequested",false);return bytes(result);
        }
        assertTrue(action.equals("journal-archive")||action.equals("journal-archive-continue"));String id=r.get("archiveId").getAsString();
        if(action.equals("journal-archive")){
            firstWrites++;try(var files=Files.list(temporary.resolve("gateway-key-archives"))){assertTrue(files.findAny().isPresent());}
            if(loseBeforeIntent)throw new IOException("modeled loss before Root original");requests.put(id,r.deepCopy());
        }else{
            continuations++;JsonObject normalized=r.deepCopy();normalized.addProperty("action","journal-archive");assertEquals(requests.get(id),normalized);
        }
        JsonArray entries=entries(r.getAsJsonArray("entries"));assertEquals(GatewayKeyGenerationProtocol.sha(entries),r.get("expectedEntriesSha256").getAsString());
        result.addProperty("archiveId",id);result.add("namespaceSha256",r.get("namespaceSha256"));result.addProperty("state",loseAfterIntent?"UNKNOWN":"ARCHIVE_RECORDED");result.addProperty("scope","ROOT_JOURNAL_ACTIVE_CAPACITY_ONLY");result.add("entries",entries);
        result.add("entriesSha256",r.get("expectedEntriesSha256"));result.addProperty("intentSha256","b".repeat(64));result.addProperty("originalsRetained",true);result.addProperty("credentialsChanged",false);result.addProperty("startRequested",false);
        if(!loseAfterIntent)result.addProperty("receiptSha256","c".repeat(64));for(var ref:r.getAsJsonArray("entries"))owners.put(key(ref.getAsJsonObject()),result.deepCopy());
        if(loseAfterIntent||loseAfterReceipt)throw new IOException("modeled reply lost after Root original");return bytes(result);
    }
    static byte[] bytes(JsonObject value){return value.toString().getBytes(StandardCharsets.UTF_8);}
    void registerOperation(String id,JsonObject metadata,String responseSha){
        JsonObject c=new JsonObject();c.addProperty("kind","OPERATION");c.add("action",metadata.get("action"));c.addProperty("outcome","COMPLETED");c.addProperty("responseSha256",responseSha);JsonObject binding=new JsonObject();
        for(String field:new String[]{"expectedSource","preparationId","expectedRingSha256","backupSha256","expectedKeySha256"})if(metadata.has(field))binding.add(field,metadata.get(field));c.add("binding",binding);correlations.put("operations:"+id,c);
    }
    String generationRecord()throws Exception{
        JsonObject request=GatewayKeyGenerationProtocolTest.prepare();String id=request.get("operationId").getAsString();
        new GatewayKeyGenerationJournal(temporary.resolve("gateway-key-generations"),point->{},history()).submit(request,"admin",generation);
        registerOperation(id,GatewayKeyGenerationProtocol.strict(Files.readAllBytes(temporary.resolve("gateway-key-generations").resolve(id+".json"))),"d".repeat(64));return id;
    }
    String legacyRecord()throws Exception{
        String id=GatewayKeyProtocolTest.id();new GatewayKeyJournal(temporary.resolve("gateway-key-operations"),point->{},history()).submit(id,"backup-create","admin",null,null,
            ()->{var result=GatewayKeyJournalTest.success(id);legacy.put(id,result);return result;},k->legacy.getOrDefault(k,GatewayKeyJournalTest.absent(k)));
        Path slot=temporary.resolve("gateway-key-operations").resolve(id);JsonObject document=GatewayKeyGenerationProtocol.strict(Files.readAllBytes(slot.resolve("result.json")));
        registerOperation(id,new GatewayKeyJournal(slot.getParent()).archiveMetadata(id),GatewayKeyGenerationProtocol.sha(document.getAsJsonObject("result").getAsJsonObject("original")));return id;
    }
    String handoffRecord()throws Exception{
        JsonObject request=GatewayKeyHandoffProtocolTest.intent();String id=request.get("handoffId").getAsString();handoffs.put(id,new GatewayKeyHandoffJournalTest.Root(request));
        new GatewayKeyHandoffJournal(temporary.resolve("gateway-key-handoffs"),point->{},history()).submit(request,r->handoffs.get(r.get("handoffId").getAsString()).call(r));
        JsonObject c=new JsonObject();c.addProperty("kind","HANDOFF");c.add("request",request.deepCopy());c.addProperty("outcome","COMPLETED");correlations.put("handoffs:"+id,c);return id;
    }
    void file(Path path,JsonObject value)throws Exception{file(path,bytes(value));}
    void file(Path path,byte[] value)throws Exception{
        if(!Files.exists(path.getParent()))Files.createDirectories(path.getParent());
        for(Path directory=path.getParent();!directory.equals(temporary);directory=directory.getParent())Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
        Files.write(path,value);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    String negativeAdmission(String id,JsonObject metadata)throws Exception{
        String admission=GatewayKeyProtocolTest.id();Path slot=temporary.resolve("gateway-key-admissions").resolve(id);JsonObject attempt=GatewayKeyProtocol.request("unused");attempt.remove("action");attempt.addProperty("purpose","yofc.kura.sender-attempt.v1");
        attempt.addProperty("admissionId",admission);attempt.addProperty("kind","LEGACY");attempt.addProperty("nativeOperationId",id);attempt.add("request",metadata.deepCopy());byte[] raw=bytes(attempt);file(slot.resolve("intent.json"),raw);file(slot.resolve("complete"),(GatewayKeyJournal.hash(raw)+"\n").getBytes(StandardCharsets.US_ASCII));
        JsonObject ns=GatewayKeyProtocol.request("unused");ns.remove("action");ns.addProperty("namespaceSha256",realm);file(slot.resolve("namespace.json"),ns);
        JsonObject c=new JsonObject();c.addProperty("kind","ADMISSION");c.addProperty("source","gwt");c.addProperty("actorUid",((Number)Files.getAttribute(temporary,"unix:uid")).longValue());c.addProperty("outcome","NOT_ADMITTED");
        JsonObject target=new JsonObject();target.addProperty("directory","operations");target.addProperty("operationId",id);target.add("action",metadata.get("action"));target.addProperty("continuation",false);c.add("target",target);correlations.put("sender-admissions:"+admission,c);return admission;
    }
    @Test void generationCapacityIsReleasedWhileAllOriginalsAndVerificationRulesRemain()throws Exception{
        String id=generationRecord();for(int i=1;i<64;i++)generationRecord();var before=GatewayKeyJournalTest.files(temporary.resolve("gateway-key-generations"));assertThrows(IOException.class,this::generationRecord);
        assertEquals("ARCHIVE_RECORDED",history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false).get("state").getAsString());generationRecord();
        assertEquals(65,new GatewayKeyGenerationJournal(temporary.resolve("gateway-key-generations"),point->{},history()).list("admin").size());
        for(var item:before.entrySet())assertEquals(item.getValue(),GatewayKeyJournalTest.files(temporary.resolve("gateway-key-generations")).get(item.getKey()));assertEquals(1,firstWrites);
        assertEquals("SUCCEEDED",new GatewayKeyGenerationJournal(temporary.resolve("gateway-key-generations"),point->{},history()).original(id,"admin",generation).state);
    }
    @Test void legacyCapacityIsReleasedWithoutChangingCachedResultsOrOldIdDispatch()throws Exception{
        String id=legacyRecord();for(int i=1;i<64;i++)legacyRecord();var before=GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations"));assertThrows(IOException.class,this::legacyRecord);
        history().archive(GatewayKeyPrivateArchive.Kind.LEGACY,id,false);legacyRecord();AtomicInteger late=new AtomicInteger();
        new GatewayKeyJournal(temporary.resolve("gateway-key-operations"),point->{},history()).submit(id,"backup-create","admin",null,null,()->{late.incrementAndGet();return null;},legacy::get);
        assertEquals(0,late.get());for(var item:before.entrySet())assertEquals(item.getValue(),GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations")).get(item.getKey()));
    }
    @Test void handoffCapacityRetainsAllFiveIdCollisionsAndCompletedPreparationOwnership()throws Exception{
        String id=handoffRecord();for(int i=1;i<32;i++)handoffRecord();assertThrows(IOException.class,this::handoffRecord);history().archive(GatewayKeyPrivateArchive.Kind.HANDOFF,id,false);handoffRecord();
        var journal=new GatewayKeyHandoffJournal(temporary.resolve("gateway-key-handoffs"),point->{},history());assertEquals(33,journal.list().size());
        String second=handoffs.keySet().stream().filter(k->!k.equals(id)).findFirst().orElseThrow();history().archive(GatewayKeyPrivateArchive.Kind.HANDOFF,second,false);
        JsonObject prior=correlations.get("handoffs:"+id).getAsJsonObject("request");
        for(String key:new String[]{"handoffId","preparationId","verificationId","publicationId","startOperationId"}){
            JsonObject next=GatewayKeyHandoffProtocolTest.intent();next.add("handoffId",prior.get(key));assertThrows(Exception.class,()->journal.submit(next,r->{
                if("generation-handoff-create".equals(r.get("action").getAsString()))throw new AssertionError("late writer");return handoffs.get(r.get("handoffId").getAsString()).call(r);
            }));
        }
        JsonObject same=GatewayKeyHandoffProtocolTest.intent();same.add("preparationId",prior.get("preparationId"));assertThrows(IOException.class,()->journal.submit(same,r->{
            if("generation-handoff-create".equals(r.get("action").getAsString()))throw new AssertionError("published preparation");return handoffs.get(r.get("handoffId").getAsString()).call(r);
        }));
    }
    @Test void previewDoesNotPersistOrMutateAndLostPositiveReplyOnlyQueriesOriginal()throws Exception{
        String id=generationRecord();var before=GatewayKeyJournalTest.files(temporary);assertEquals("ARCHIVABLE",history().preview(GatewayKeyPrivateArchive.Kind.GENERATION,id).get("state").getAsString());assertEquals(before,GatewayKeyJournalTest.files(temporary));
        loseAfterReceipt=true;assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false));loseAfterReceipt=false;
        assertTrue(history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));before=GatewayKeyJournalTest.files(temporary);history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);
        assertEquals(before,GatewayKeyJournalTest.files(temporary));assertEquals(1,firstWrites);assertEquals(0,continuations);
    }
    @Test void existingRootArchiveIsAdoptedWithoutAnotherMetadataWriter()throws Exception{
        String id=generationRecord();history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);Path marker=temporary.resolve("gateway-key-archives/GENERATION-"+id+".json");Files.delete(marker);
        history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);assertTrue(history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));assertEquals(1,firstWrites);
    }
    @Test void pendingOriginalRequiresExplicitSameMetadataContinuation()throws Exception{
        String id=generationRecord();loseAfterIntent=true;assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false));loseAfterIntent=false;
        assertFalse(history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);assertEquals(1,firstWrites);assertEquals(0,continuations);
        assertEquals("ARCHIVE_RECORDED",history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,true).get("state").getAsString());assertEquals(1,continuations);assertEquals(1,firstWrites);
    }
    @Test void missingRootOriginalCannotBecomeALaterFirstSendOrBeSkippedAsArchived()throws Exception{
        String id=generationRecord();loseBeforeIntent=true;assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false));loseBeforeIntent=false;
        assertFalse(history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);
        assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,true));assertEquals(1,firstWrites);assertEquals(0,continuations);
    }
    @Test void changedBytesLinksPermissionsAndRootNamespaceNeverReleaseAnotherSlot()throws Exception{
        String id=generationRecord();history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false);Path intent=temporary.resolve("gateway-key-generations").resolve(id+".json");byte[] original=Files.readAllBytes(intent);
        Files.writeString(intent,"{}");assertThrows(Exception.class,()->history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));Files.write(intent,original);
        Path marker=temporary.resolve("gateway-key-archives/GENERATION-"+id+".json");Files.setPosixFilePermissions(marker,PosixFilePermissions.fromString("rw-r-----"));assertThrows(IOException.class,()->history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));
        Files.setPosixFilePermissions(marker,PosixFilePermissions.fromString("rw-------"));Path link=temporary.resolve("linked");Files.createLink(link,marker);assertThrows(IOException.class,()->history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));Files.delete(link);
        realm="f".repeat(64);assertThrows(IOException.class,()->history().archived(GatewayKeyPrivateArchive.Kind.GENERATION,id));assertEquals(1,firstWrites);
    }
    @Test void ordinaryNegativeAdmissionAndNoDispatchReuseOneRootProofWithoutAFenceAlias()throws Exception{
        String id=GatewayKeyProtocolTest.id();JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",id);request.addProperty("passphrase","synthetic-never-sent");
        JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(GatewayKeyWorkflowAdmission.Kind.LEGACY,request,"admin");negativeAdmission(id,metadata);
        var journal=new GatewayKeyNoDispatchJournal(temporary.toRealPath(),new GatewayKeyNoDispatchArchive(temporary.toRealPath()),history());journal.record(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,metadata);
        history().archive(GatewayKeyPrivateArchive.Kind.ADMISSION,id,false);history().archive(GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED,id,false);
        assertTrue(history().archived(GatewayKeyPrivateArchive.Kind.ADMISSION,id));assertTrue(history().archived(GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED,id));assertNotNull(journal.read(id));assertEquals(1,firstWrites);
        correlations.values().stream().filter(c->"ADMISSION".equals(c.get("kind").getAsString())).forEach(c->c.addProperty("kind","PRIVATE_FENCE"));
        assertThrows(IOException.class,()->history().archived(GatewayKeyPrivateArchive.Kind.ADMISSION,id));
    }
    @Test void retainedOwningPreflightNeedsItsExactClosedRootAdmissionAndPrivateBytes()throws Exception{
        String id=GatewayKeyProtocolTest.id();var journal=new GatewayKeyJournal(temporary.resolve("gateway-key-operations"),point->{},history());
        journal.submit(id,"backup-create","admin",null,null,()->{throw new GatewayKeyClient.BeforeDispatch("BUSY");},GatewayKeyJournalTest::absent);
        JsonObject metadata=journal.retainedMetadata(id);String admission=negativeAdmission(id,metadata);JsonObject closed=GatewayKeyProtocol.request("unused");closed.remove("action");closed.addProperty("purpose","yofc.kura.gwt-unconsumed-intent.v1");
        assertEquals("UNRESOLVED_OPERATION",assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.ADMISSION,id,false)).getMessage());
        assertEquals(0,firstWrites);
        closed.addProperty("admissionId",admission);closed.addProperty("kind","LEGACY");closed.addProperty("nativeOperationId",id);closed.addProperty("namespaceSha256",realm);closed.add("files",GatewayKeyRetainedIntent.snapshot(temporary.toRealPath(),GatewayKeyWorkflowAdmission.Kind.LEGACY,id,metadata));
        file(temporary.resolve("gateway-key-admissions").resolve(id).resolve("closed.json"),closed);history().archive(GatewayKeyPrivateArchive.Kind.LEGACY,id,false);
        history().archive(GatewayKeyPrivateArchive.Kind.ADMISSION,id,false);assertEquals(1,firstWrites);assertTrue(history().archived(GatewayKeyPrivateArchive.Kind.LEGACY,id));
    }
    @Test void unavailableRootAndTrueUnknownOutcomeRemainUnarchivedAndDoNotDispatch()throws Exception{
        String id=generationRecord();correlations.remove("operations:"+id);assertThrows(IOException.class,()->history().archive(GatewayKeyPrivateArchive.Kind.GENERATION,id,false));assertEquals(0,firstWrites);
        assertFalse(Files.exists(temporary.resolve("gateway-key-archives")));offline=true;assertThrows(IOException.class,()->history().preview(GatewayKeyPrivateArchive.Kind.GENERATION,id));assertEquals(0,firstWrites);
    }
    @Test void senderAdmissionCapacityUsesPositiveArchiveButOldAttemptStillCannotForward()throws Exception{
        String first=null;
        for(int i=0;i<256;i++){
            String id=GatewayKeyProtocolTest.id();if(first==null)first=id;JsonObject metadata=GatewayKeyProtocol.request("backup-create");metadata.addProperty("operationId",id);metadata.addProperty("operator","admin");negativeAdmission(id,metadata);
        }
        var sender=new GatewayKeySenderAdmission(temporary.toRealPath(),this::endpoint,new GatewayKeySenderNamespace(temporary.toRealPath(),this::endpoint));
        JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",GatewayKeyProtocolTest.id());request.addProperty("passphrase","synthetic-never-forwarded");
        IOException full=assertThrows(IOException.class,()->sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,request.get("operationId").getAsString(),request,"admin",()->{throw new AssertionError("writer");}));assertEquals("CAPACITY",full.getMessage());
        history().archive(GatewayKeyPrivateArchive.Kind.ADMISSION,first,false);
        assertThrows(GatewayKeySenderAdmission.NotAdmitted.class,()->sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,request.get("operationId").getAsString(),request,"admin",()->{throw new AssertionError("writer");}));
        assertEquals(257,sender.list("admin").size());JsonObject old=request.deepCopy();old.addProperty("operationId",first);String oldId=first;
        assertEquals("ADMISSION_PENDING",assertThrows(IOException.class,()->sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,oldId,old,"admin",()->{throw new AssertionError("old writer");})).getMessage());
    }
    @Test void archiveCodecBoundsRemainSeparateFromKeyOperationProtocol()throws Exception{
        JsonObject value=new JsonObject();JsonArray rows=new JsonArray();for(int i=0;i<128;i++)rows.add(i);value.add("entries",rows);
        assertEquals(128,GatewayKeyGenerationProtocol.archiveMetadata(bytes(value)).getAsJsonArray("entries").size());assertThrows(Exception.class,()->GatewayKeyGenerationProtocol.strict(bytes(value)));
        rows.add(128);assertThrows(Exception.class,()->GatewayKeyGenerationProtocol.archiveMetadata(bytes(value)));
        JsonObject paths=new JsonObject();paths.addProperty("gateway-key-generations/"+GatewayKeyProtocolTest.id()+".json","a".repeat(64));assertEquals(paths,GatewayKeyGenerationProtocol.archiveMetadata(bytes(paths)));assertThrows(Exception.class,()->GatewayKeyGenerationProtocol.strict(bytes(paths)));
        assertThrows(Exception.class,()->GatewayKeyGenerationProtocol.archiveMetadata("{\"schema\":1,\"schema\":1}".getBytes(StandardCharsets.UTF_8)));
    }
}
