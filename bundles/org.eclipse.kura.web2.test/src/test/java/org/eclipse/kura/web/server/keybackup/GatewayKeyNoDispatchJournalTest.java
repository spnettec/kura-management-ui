/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyNoDispatchJournalTest {
    @TempDir Path temporary;
    final Map<String,GwtGatewayKeyResult> legacy=new HashMap<>();
    final GatewayKeyGenerationJournalTest.Root generation=new GatewayKeyGenerationJournalTest.Root();
    boolean rootUnavailable;
    GatewayKeyWorkflowAdmission admission() throws Exception {
        return new GatewayKeyWorkflowAdmission(temporary.toRealPath(),id->legacy.getOrDefault(id,GatewayKeyJournalTest.absent(id)),generation,r->{
            if(rootUnavailable) { throw new IOException(); }
            return GatewayKeyHandoffProtocol.project(r,("{\"schema\":1,\"handoffId\":\""+r.get("handoffId").getAsString()+"\",\"state\":\"NOT_RECORDED\",\"scope\":\"ORIGINAL_AUTHORIZATION_ONLY\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        });
    }
    String blocker() throws Exception {
        String id=GatewayKeyProtocolTest.id();
        new GatewayKeyJournal(temporary.resolve("gateway-key-operations")).submit(id,"backup-create","other-admin",null,null,()->{throw new IOException();},GatewayKeyJournalTest::absent);
        return id;
    }
    String id(GatewayKeyWorkflowAdmission.Kind kind,JsonObject request) { return request.get(kind==GatewayKeyWorkflowAdmission.Kind.HANDOFF?"handoffId":"operationId").getAsString(); }
    GatewayKeyWorkflowAdmission.NotDispatched deny(GatewayKeyWorkflowAdmission.Kind kind,JsonObject request) throws Exception {
        return assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->admission().submit(kind,id(kind,request),request,"admin",()->{throw new AssertionError("must not dispatch");}));
    }
    @Test void generationDenialSurvivesRestartAndNeverDispatchesEvenAfterTheBlockerSettles() throws Exception {
        String blocking=blocker(); JsonObject request=GatewayKeyGenerationProtocolTest.prepare();
        var first=deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request); assertEquals("NOT_DISPATCHED",first.generationResult().state);
        Path slot=temporary.resolve("gateway-key-not-dispatched").resolve(id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request));
        var before=GatewayKeyJournalTest.files(slot); legacy.put(blocking,GatewayKeyJournalTest.success(blocking));
        var again=deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        assertEquals("SERVER_NO_DISPATCH",again.generationResult().resultSource);
        assertEquals(before,GatewayKeyJournalTest.files(slot));
        assertEquals("NOT_DISPATCHED",admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),"admin").generationResult().state);
        assertFalse(Files.exists(temporary.resolve("gateway-key-generations")));
        assertEquals(1,admission().receipts(GatewayKeyWorkflowAdmission.Kind.GENERATION,"admin").size());
        assertEquals(0,admission().receipts(GatewayKeyWorkflowAdmission.Kind.GENERATION,"other-admin").size());
    }
    @Test void handoffDenialContainsOnlyOriginalMetadataAndNeverABearer() throws Exception {
        blocker(); JsonObject request=GatewayKeyHandoffProtocolTest.intent();
        GwtGatewayKeyHandoff result=deny(GatewayKeyWorkflowAdmission.Kind.HANDOFF,request).handoffResult();
        assertEquals("NOT_DISPATCHED",result.state); assertNull(result.token); assertFalse(result.startupAuthorized);
        assertEquals(request.get("publicationId").getAsString(),result.publicationId);
        assertEquals(1,admission().receipts(GatewayKeyWorkflowAdmission.Kind.HANDOFF,null).size());
    }
    @Test void legacyDenialIsDurableAndDoesNotBecomeARootRejection() throws Exception {
        var p=GatewayKeyGenerationProtocolTest.prepare(); generation.lose=true; generation.absent=true;
        new GatewayKeyGenerationJournal(temporary.resolve("gateway-key-generations")).submit(p,"other-admin",generation);
        JsonObject request=GatewayKeyProtocol.request("backup-create"); request.addProperty("operationId",GatewayKeyProtocolTest.id());request.addProperty("passphrase","synthetic-password");
        var result=deny(GatewayKeyWorkflowAdmission.Kind.LEGACY,request).legacyResult();
        assertEquals("NOT_DISPATCHED",result.state);assertEquals("SERVER_NO_DISPATCH",result.resultSource);assertNull(result.backupJson);
        try(var paths=Files.walk(temporary.resolve("gateway-key-not-dispatched"))) {
            for(Path path:paths.filter(Files::isRegularFile).toList()) { String raw=Files.readString(path);assertFalse(raw.contains("synthetic-password"));assertFalse(raw.contains("passphrase"));assertFalse(raw.contains("token")); }
        }
    }
    @Test void changedOperatorOrRequestAndCrossKindUuidCannotReuseTheReceipt() throws Exception {
        blocker(); JsonObject request=GatewayKeyGenerationProtocolTest.prepare(); deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        String id=id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,request,"another-admin",()->null));
        JsonObject changed=request.deepCopy(); changed.getAsJsonObject("expectedSource").addProperty("keySha256","9".repeat(64));
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,changed,"admin",()->null));
        assertThrows(IOException.class,()->admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,"other-admin"));
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,()->null));
    }
    @Test void aPartialSlotNeverAllowsAnOriginalOrDifferentNewWriter() throws Exception {
        blocker(); JsonObject request=GatewayKeyGenerationProtocolTest.prepare(); deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        Path root=temporary.resolve("gateway-key-not-dispatched"), slot=root.resolve(id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request));Files.delete(slot.resolve("complete"));
        assertThrows(IOException.class,()->admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,slot.getFileName().toString(),"admin"));
        AtomicInteger writes=new AtomicInteger(); assertThrows(Exception.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyProtocolTest.id(),()->writes.incrementAndGet()));
        assertEquals(0,writes.get());assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),request,"admin",()->null));
    }
    @Test void aReceiptNeverConcealsAnOwningIntent() throws Exception {
        blocker(); JsonObject request=GatewayKeyGenerationProtocolTest.prepare(); deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        Path root=temporary.resolve("gateway-key-generations"); Files.createDirectory(root); Files.createFile(root.resolve(id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request)+".json"));
        assertThrows(IOException.class,()->admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),"admin"));
    }
    @Test void movedDataDirectoryAndLinkedOrPublicReceiptsAreRefused() throws Exception {
        blocker();JsonObject request=GatewayKeyGenerationProtocolTest.prepare();deny(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        String id=id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);Path receipt=temporary.resolve("gateway-key-not-dispatched").resolve(id).resolve("receipt.json");
        Files.setPosixFilePermissions(receipt,PosixFilePermissions.fromString("rw-r-----"));assertThrows(IOException.class,()->admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,"admin"));
        Files.setPosixFilePermissions(receipt,PosixFilePermissions.fromString("rw-------"));Path linked=temporary.resolve("linked");Files.createLink(linked,receipt);
        assertThrows(IOException.class,()->admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,"admin"));Files.delete(linked);
        Path moved=temporary.getParent().resolve(temporary.getFileName()+"-moved");Files.move(temporary,moved);
        try { assertThrows(IOException.class,()->new GatewayKeyNoDispatchJournal(moved.toRealPath()).read(id)); } finally { Files.move(moved,temporary); }
    }
    @Test void aRootOriginalPredatingTheLocalInventoryCannotBeLabeledUnsent() throws Exception {
        blocker();JsonObject request=GatewayKeyGenerationProtocolTest.prepare();generation.call(request);
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),request,"admin",()->null));
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
    }
    @Test void afterCallbackOrRootUncertaintyIsNeverConvertedIntoADenialReceipt() throws Exception {
        JsonObject request=GatewayKeyGenerationProtocolTest.prepare();
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),request,"admin",()->{throw new IOException();}));
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
        blocker();rootUnavailable=true;JsonObject handoff=GatewayKeyHandoffProtocolTest.intent();
        assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id(GatewayKeyWorkflowAdmission.Kind.HANDOFF,handoff),handoff,"admin",()->null));
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
    }
    @Test void missingLookingErrorWithoutAnExactOriginalReplyIsNotNonDispatchProof() throws Exception {
        blocker();JsonObject request=GatewayKeyGenerationProtocolTest.prepare();
        var gate=new GatewayKeyWorkflowAdmission(temporary.toRealPath(),id->GatewayKeyJournalTest.absent(id),r->{
            var result=GatewayKeyGenerationProtocol.unknown(r.get("operationId").getAsString(),"operation-read","NOT_FOUND");return result;
        },r->null);
        assertThrows(IOException.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),request,"admin",()->null));
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
    }
    @Test void independentProcessCannotAcquireTheGlobalLockDuringNoDispatchAdmission() throws Exception {
        blocker();AtomicInteger probes=new AtomicInteger();JsonObject request=GatewayKeyGenerationProtocolTest.prepare();
        var gate=new GatewayKeyWorkflowAdmission(temporary.toRealPath(),id->{
            GatewayKeyKernelLockTest.assertOtherProcessIsBlocked(temporary.resolve(".gateway-key-admission.lock"));probes.incrementAndGet();return GatewayKeyJournalTest.absent(id);
        },r->{
            GatewayKeyKernelLockTest.assertOtherProcessIsBlocked(temporary.resolve(".gateway-key-admission.lock"));probes.incrementAndGet();return generation.call(r);
        },r->null);
        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request),request,"admin",()->null));
        assertEquals(2,probes.get());
    }
    @Test void anOriginalUuidAlreadyOwnedByAnotherSenderCannotGetANoDispatchReceipt() throws Exception {
        JsonObject request=GatewayKeyGenerationProtocolTest.prepare();String id=id(GatewayKeyWorkflowAdmission.Kind.GENERATION,request);
        new GatewayKeyJournal(temporary.resolve("gateway-key-operations")).submit(id,"backup-create","other-admin",null,null,()->{throw new IOException();},GatewayKeyJournalTest::absent);
        var failure=assertThrows(IOException.class,()->admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,request,"admin",()->null));
        assertFalse(failure instanceof GatewayKeyWorkflowAdmission.NotDispatched);
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
    }
    /** Isolated Linux runner; only synthetic replies and temporary metadata, never native key operations. */
    public static void main(String[] args) throws Exception {
        int count=0;
        for (var method:GatewayKeyNoDispatchJournalTest.class.getDeclaredMethods()) {
            if (!method.isAnnotationPresent(Test.class)) { continue; }
            GatewayKeyNoDispatchJournalTest test=new GatewayKeyNoDispatchJournalTest();test.temporary=Files.createTempDirectory("gwt-no-dispatch-").toRealPath();
            try { method.invoke(test);count++; }
            catch (java.lang.reflect.InvocationTargetException failure) { throw new AssertionError(method.getName(),failure.getCause()); }
            finally {
                try (var paths=Files.walk(test.temporary)) { for (Path path:paths.sorted(java.util.Comparator.reverseOrder()).toList()) { Files.delete(path); } }
            }
        }
        System.out.println("GWT_NO_DISPATCH_NATIVE_OK tests="+count+" nativeKeyOperations=0");
    }
}
