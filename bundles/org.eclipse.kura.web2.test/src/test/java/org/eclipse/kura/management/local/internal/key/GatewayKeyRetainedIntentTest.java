/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.google.gson.JsonObject;

/** Production journals/coordinator, explicit Root/Main authority model, no native key write. */
class GatewayKeyRetainedIntentTest {
    @TempDir Path temporary;
    static final String USER="original-admin", HASH="a".repeat(64);
    static String id(){return UUID.randomUUID().toString();}
    static void write(Path path,String raw)throws Exception{
        Files.writeString(path,raw,StandardOpenOption.CREATE_NEW);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    final class Fixture {
        final Path data;final GatewayKeySenderAdmissionTest.Root root=new GatewayKeySenderAdmissionTest.Root();
        final GatewayKeySenderAdmission sender;final GatewayKeyWorkflowAdmission gate;final JsonObject request;
        final GatewayKeyWorkflowAdmission.Kind kind;final String identity;
        Fixture(String action)throws Exception{
            data=temporary.toRealPath().resolve(id());Files.createDirectory(data,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            kind=action.equals("generation-handoff-create")?GatewayKeyWorkflowAdmission.Kind.HANDOFF:action.startsWith("generation-")?GatewayKeyWorkflowAdmission.Kind.GENERATION:GatewayKeyWorkflowAdmission.Kind.LEGACY;
            request=GatewayKeyProtocol.request(action);identity=id();request.addProperty(kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId",identity);
            if(kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF){
                for(String key:new String[]{"preparationId","verificationId","publicationId","startOperationId"})request.addProperty(key,id());
                request.addProperty("expectedRingSha256",HASH);request.addProperty("expectedCohortSha256",HASH);request.addProperty("operator",USER);
            }else{
                request.addProperty("passphrase","only a synthetic retained-intent passphrase");
                if(action.equals("generation-prepare")){JsonObject source=new JsonObject();source.addProperty("keySha256",HASH);source.add("ringSha256",com.google.gson.JsonNull.INSTANCE);request.add("expectedSource",source);}
                if(action.equals("generation-backup-verify")){
                    request.addProperty("preparationId",id());request.addProperty("expectedRingSha256",HASH);
                    JsonObject backup=new JsonObject();backup.addProperty("format","yofc-kura-gateway-key-generations-v1");backup.add("operationId",request.get("preparationId"));backup.addProperty("encrypted","YQ==");request.add("backup",backup);
                }
            }
            sender=new GatewayKeySenderAdmission(data,root,new GatewayKeySenderNamespace(data,new GatewayKeySenderNamespaceTest.Root()));
            gate=new GatewayKeyWorkflowAdmission(data,GatewayKeyJournalTest::absent,this::generationRead,this::handoffRead,sender);
        }
        org.eclipse.kura.management.local.GatewayKeyGeneration generationRead(JsonObject read)throws Exception{
            return GatewayKeyGenerationProtocol.project(read,"{\"schema\":1,\"state\":\"NOT_FOUND\"}".getBytes(StandardCharsets.UTF_8));
        }
        org.eclipse.kura.management.local.GatewayKeyHandoff handoffRead(JsonObject read)throws Exception{
            JsonObject value=new JsonObject();value.addProperty("schema",1);value.addProperty("handoffId",read.get("handoffId").getAsString());value.addProperty("state","NOT_RECORDED");value.addProperty("scope","ORIGINAL_AUTHORIZATION_ONLY");
            return GatewayKeyHandoffProtocol.project(read,value.toString().getBytes(StandardCharsets.UTF_8));
        }
        void seed()throws Exception{
            assertThrows(IOException.class,()->gate.submit(kind,identity,request,USER,()->{
                JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(kind,request,USER);
                Path path=GatewayKeyRetainedIntent.path(data,kind,identity),parent=path.getParent();
                Files.createDirectories(parent);Files.setPosixFilePermissions(parent,PosixFilePermissions.fromString("rwx------"));
                if(kind==GatewayKeyWorkflowAdmission.Kind.LEGACY){
                    Files.createDirectory(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                    JsonObject saved=metadata.deepCopy();saved.addProperty("schema","yofc.kura.gateway-key.request.v1");saved.addProperty("createdAtUnixMs",1);
                    String raw=saved.toString();write(path.resolve("request.json"),raw);write(path.resolve("request-complete"),GatewayKeyJournal.hash(raw.getBytes(StandardCharsets.UTF_8))+"\n");
                    write(path.resolve("submitted"),GatewayKeyJournal.hash(raw.getBytes(StandardCharsets.UTF_8))+"\n");
                }else write(path,metadata.toString());
                throw new IOException("interrupted after private intention, before original Root intake");
            }));
        }
        Path closed(){return data.resolve("gateway-key-admissions").resolve(identity).resolve("closed.json");}
        JsonObject snapshot()throws Exception{return GatewayKeyRetainedIntent.snapshot(data,kind,identity,GatewayKeyNoDispatchJournal.metadata(kind,request,USER));}
        void close()throws Exception{gate.closeSenderAdmission(kind,identity,USER);}
    }
    @Test void allFourOriginalIntentsRequireExplicitRootClosureRetainTheirBytesAndNeverRedispatch()throws Exception{
        for(String action:new String[]{"backup-create","generation-prepare","generation-backup-verify","generation-handoff-create"}){
            Fixture f=new Fixture(action);f.seed();JsonObject before=f.snapshot();assertFalse(Files.exists(f.closed()));
            assertTrue(f.gate.senderAdmissions(USER).get(0).closeAllowed);assertEquals(0,f.root.closes);assertFalse(Files.exists(f.closed()));
            f.close();assertEquals(before,f.snapshot());assertTrue(Files.exists(f.closed()));assertFalse(f.gate.senderAdmissions(USER).get(0).closeAllowed);
            var proof=f.gate.originalReceipt(f.kind,f.identity,USER);assertNotNull(proof);
            if(f.kind==GatewayKeyWorkflowAdmission.Kind.LEGACY)assertEquals("ROOT_ADMISSION_CLOSED",proof.legacyResult().resultSource);
            if(f.kind==GatewayKeyWorkflowAdmission.Kind.GENERATION)assertEquals("NOT_ADMITTED",proof.generationResult().state);
            if(f.kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF)assertEquals("NOT_ADMITTED",proof.handoffResult().state);
            AtomicInteger writes=new AtomicInteger();assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->f.gate.submit(f.kind,f.identity,f.request,USER,writes::incrementAndGet));assertEquals(0,writes.get());
            assertEquals(1,f.root.reservations);assertEquals(1,f.gate.receipts(f.kind,USER).size());assertEquals(before,f.snapshot());
        }
    }
    @Test void intakeAndAChangedActionCannotConvertAnOriginalIntentionIntoAClosedReceipt()throws Exception{
        for(String change:new String[]{"intake","action"}){
            Fixture f=new Fixture("generation-handoff-create");f.seed();
            f.root.records.values().forEach(row->row.addProperty(change.equals("intake")?"state":"nativeAction",change.equals("intake")?"INTAKE":"backup-create"));
            assertFalse(f.gate.senderAdmissions(USER).get(0).closeAllowed);assertThrows(Exception.class,f::close);assertFalse(Files.exists(f.closed()));
        }
    }
    @Test void aNewExplicitReservationCanFollowClosedHistoryWhileReadsNeverReserveOrForward()throws Exception{
        for(String action:new String[]{"backup-create","generation-prepare","generation-backup-verify","generation-handoff-create"}){
            Fixture f=new Fixture(action);f.seed();f.close();JsonObject next=f.request.deepCopy();String identity=id();
            next.addProperty(f.kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId",identity);
            if(f.kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF)for(String key:new String[]{"publicationId","startOperationId"})next.addProperty(key,id());
            AtomicInteger writes=new AtomicInteger();f.gate.originalReceipt(f.kind,f.identity,USER);f.gate.receipts(f.kind,USER);assertEquals(1,f.root.reservations);assertEquals(0,writes.get());
            assertEquals(1,f.gate.submit(f.kind,identity,next,USER,writes::incrementAndGet));assertEquals(1,writes.get());assertEquals(2,f.root.reservations);
        }
    }
    @Test void lostRootCloseResponseLeavesIntentUnsettledUntilExplicitMetadataCompletion()throws Exception{
        Fixture f=new Fixture("generation-prepare");f.seed();JsonObject before=f.snapshot();f.root.loseClose=true;
        assertThrows(IOException.class,f::close);assertFalse(Files.exists(f.closed()));assertNull(f.gate.originalReceipt(f.kind,f.identity,USER));
        assertTrue(f.gate.senderAdmissions(USER).get(0).closeAllowed);f.root.loseClose=false;f.close();assertEquals(before,f.snapshot());assertNotNull(f.gate.originalReceipt(f.kind,f.identity,USER));
    }
    @Test void changedRetainedBytesAndTornClosureRemainPreservedAndBlockHistorySettlement()throws Exception{
        for(String damage:new String[]{"intent","closed"}){
            Fixture f=new Fixture("generation-handoff-create");f.seed();f.close();
            Path path=damage.equals("closed")?f.closed():GatewayKeyRetainedIntent.path(f.data,f.kind,f.identity);Files.writeString(path,"{");String before=Files.readString(path);
            assertThrows(Exception.class,()->f.gate.originalReceipt(f.kind,f.identity,USER));assertThrows(Exception.class,f::close);assertEquals(before,Files.readString(path));
        }
    }
    @Test void anotherOperatorAndCopiedNamespaceNeverAuthorizeClosingRetainedIntents()throws Exception{
        Fixture f=new Fixture("backup-create");f.seed();assertThrows(Exception.class,()->f.gate.closeSenderAdmission(f.kind,f.identity,"other-admin"));assertEquals(0,f.root.closes);
        Files.delete(f.data.resolve("gateway-key-namespace.json"));assertThrows(Exception.class,f::close);assertFalse(Files.exists(f.closed()));
    }
}
