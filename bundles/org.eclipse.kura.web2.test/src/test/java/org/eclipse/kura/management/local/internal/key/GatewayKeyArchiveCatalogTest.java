/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.GatewayKeyArchive;
import org.eclipse.kura.management.local.internal.key.GatewayKeyArchiveInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Actual private files and framing; all Root outcomes and Core/systemd are models. */
class GatewayKeyArchiveCatalogTest {
    @TempDir Path temporary;
    GatewayKeyPrivateArchiveTest fixture()throws Exception{
        var f=new GatewayKeyPrivateArchiveTest();f.temporary=temporary.toRealPath();f.bind();return f;
    }
    GatewayKeyNoDispatchArchiveTest unsent()throws Exception{
        var f=new GatewayKeyNoDispatchArchiveTest();f.temporary=temporary.toRealPath();return f;
    }
    GatewayKeyWorkflowAdmission workflow(GatewayKeyArchiveCatalog catalog)throws Exception{
        return new GatewayKeyWorkflowAdmission(temporary.toRealPath(),id->null,request->null,request->null,
            GatewayKeySenderAdmissionTest.model(temporary.toRealPath()),catalog);
    }
    @Test void ownedPhysicalHistoryIsPagedWithoutRootReadsOrLeakingAnotherOperator()throws Exception{
        var f=fixture();for(int i=0;i<23;i++)f.legacyRecord();String foreign=GatewayKeyProtocolTest.id();
        new GatewayKeyJournal(temporary.resolve("gateway-key-operations")).submit(foreign,"backup-create","other-admin",null,null,
            ()->GatewayKeyJournalTest.success(foreign),id->f.legacy.getOrDefault(id,GatewayKeyJournalTest.absent(id)));
        AtomicInteger rootReads=new AtomicInteger();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),raw->{rootReads.incrementAndGet();return f.endpoint(raw);});
        var before=GatewayKeyJournalTest.files(temporary);var first=catalog.list("admin",null);assertEquals(20,first.records.size());assertNotNull(first.nextCursor);
        var second=catalog.list("admin",first.nextCursor);assertEquals(3,second.records.size());assertNull(second.nextCursor);
        var ids=new HashSet<String>();for(var page:new org.eclipse.kura.management.local.GatewayKeyArchivePage[]{first,second})for(var row:page.records){
            assertTrue(ids.add(row.operationId));assertNotEquals(foreign,row.operationId);assertEquals("LOCAL",row.state);assertFalse(row.archiveAllowed);assertNull(row.reviewSha256);
        }
        assertEquals(23,ids.size());assertEquals(0,rootReads.get());assertEquals(before,GatewayKeyJournalTest.files(temporary));
        assertThrows(IOException.class,()->catalog.review("LEGACY",foreign,"admin"));assertEquals(0,rootReads.get());
    }
    @Test void previewIsReadOnlyAndConfirmedArchiveRetainsEveryOriginalAndOldId()throws Exception{
        var f=fixture();String id=f.legacyRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var before=GatewayKeyJournalTest.files(temporary);var view=catalog.review("LEGACY",id,"admin");
        assertTrue(view.archiveAllowed);assertFalse(view.privateAttempt);assertFalse(view.continueAllowed);assertNull(view.archiveId);
        assertEquals(before,GatewayKeyJournalTest.files(temporary));assertEquals(0,f.firstWrites);
        var done=catalog.archive("LEGACY",id,"admin",view.reviewSha256,false);assertTrue(done.archived);assertTrue(done.privateAttempt);assertNotNull(done.archiveId);
        assertEquals(1,f.firstWrites);assertFalse(done.archiveAllowed);assertFalse(done.continueAllowed);
        for(var entry:before.entrySet())assertEquals(entry.getValue(),GatewayKeyJournalTest.files(temporary).get(entry.getKey()));
        assertTrue(catalog.archive("LEGACY",id,"admin",view.reviewSha256,false).archived);assertEquals(1,f.firstWrites);
        assertTrue(catalog.list("admin",null).records.stream().anyMatch(row->id.equals(row.operationId)));
    }
    @Test void generationAndHandoffUseTheSameOwnedReadAndMetadataOnlyArchivePath()throws Exception{
        var f=fixture();String generation=f.generationRecord(),handoff=f.handoffRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        String[] kinds={"GENERATION","HANDOFF"},ids={generation,handoff},users={"admin",GatewayKeyHandoffProtocolTest.USER};
        for(int i=0;i<kinds.length;i++){
            var view=catalog.review(kinds[i],ids[i],users[i]);assertTrue(view.archiveAllowed);
            assertTrue(catalog.archive(kinds[i],ids[i],users[i],view.reviewSha256,false).archived);
        }
        assertEquals(2,f.firstWrites);assertEquals(0,f.continuations);
    }
    @Test void senderAndOrdinaryNoDispatchViewsAdoptOneOriginalRootProofWithoutAnotherWriter()throws Exception{
        var f=fixture();String id=GatewayKeyProtocolTest.id();JsonObject request=GatewayKeyProtocol.request("backup-create");request.addProperty("operationId",id);request.addProperty("passphrase","temporary-model-password");
        JsonObject metadata=GatewayKeyNoDispatchJournal.metadata(GatewayKeyWorkflowAdmission.Kind.LEGACY,request,"admin");f.negativeAdmission(id,metadata);
        new GatewayKeyNoDispatchJournal(temporary.toRealPath(),new GatewayKeyNoDispatchArchive(temporary.toRealPath(),f::endpoint),f.history()).record(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,metadata);
        var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var admission=catalog.review("ADMISSION",id,"admin");var first=catalog.archive("ADMISSION",id,"admin",admission.reviewSha256,false);assertTrue(first.archived);
        var receipt=catalog.review("NOT_DISPATCHED",id,"admin");assertTrue(receipt.archiveAllowed);assertFalse(receipt.archived);assertEquals(first.archiveId,receipt.archiveId);
        var adopted=workflow(catalog).archiveRecord("NOT_DISPATCHED",id,"admin",receipt.reviewSha256,false);
        assertTrue(adopted.archived);assertEquals(first.archiveId,adopted.archiveId);assertEquals(1,f.firstWrites);
    }
    @Test void stalePreviewDoesNotCreatePrivateIntentOrDispatchMetadata()throws Exception{
        var f=fixture();String id=f.legacyRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var view=catalog.review("LEGACY",id,"admin");JsonObject correlation=f.correlations.get("operations:"+id);correlation.addProperty("responseSha256","f".repeat(64));
        var result=catalog.archive("LEGACY",id,"admin",view.reviewSha256,false);
        assertEquals("STALE_REVIEW",result.error);assertFalse(result.archiveAllowed);assertEquals(0,f.firstWrites);
        assertFalse(Files.exists(temporary.resolve("gateway-key-archives")));
    }
    @Test void lostReplyBeforeRootOriginalKeepsItsOriginalIdAndCannotBecomeALateFirstSend()throws Exception{
        var f=fixture();String id=f.legacyRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var view=catalog.review("LEGACY",id,"admin");f.loseBeforeIntent=true;
        var pending=catalog.archive("LEGACY",id,"admin",view.reviewSha256,false);
        assertEquals("UNKNOWN",pending.state);assertTrue(pending.privateAttempt);assertFalse(pending.archiveAllowed);assertFalse(pending.continueAllowed);
        String original=pending.archiveId;assertNotNull(original);f.loseBeforeIntent=false;
        var next=catalog.archive("LEGACY",id,"admin",pending.reviewSha256,false);
        assertEquals("ARCHIVE_NOT_ALLOWED",next.error);assertEquals(original,next.archiveId);assertEquals(1,f.firstWrites);assertEquals(0,f.continuations);
    }
    @Test void onlyExplicitOriginalMetadataContinuationCanFinishAnExistingRootIntent()throws Exception{
        var f=fixture();String id=f.legacyRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var view=catalog.review("LEGACY",id,"admin");f.loseAfterIntent=true;
        var pending=catalog.archive("LEGACY",id,"admin",view.reviewSha256,false);assertTrue(pending.continueAllowed);assertFalse(pending.archived);
        assertEquals(1,f.firstWrites);assertEquals(0,f.continuations);String original=pending.archiveId;
        var queried=catalog.review("LEGACY",id,"admin");assertEquals(original,queried.archiveId);assertEquals(0,f.continuations);
        f.loseAfterIntent=false;var done=catalog.archive("LEGACY",id,"admin",queried.reviewSha256,true);
        assertTrue(done.archived);assertEquals(original,done.archiveId);assertEquals(1,f.firstWrites);assertEquals(1,f.continuations);
    }
    @Test void savedArchiveIdRemainsVisibleOfflineWithoutAnyWritePermission()throws Exception{
        var f=fixture();String id=f.legacyRecord();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var view=catalog.review("LEGACY",id,"admin");f.loseBeforeIntent=true;var pending=catalog.archive("LEGACY",id,"admin",view.reviewSha256,false);
        f.offline=true;var offline=catalog.review("LEGACY",id,"admin");assertEquals(pending.archiveId,offline.archiveId);
        assertEquals("UNAVAILABLE",offline.state);assertFalse(offline.archiveAllowed);assertFalse(offline.continueAllowed);assertNull(offline.reviewSha256);assertEquals(1,f.firstWrites);
    }
    @Test void noDispatchPreviewNeedsNoNamespaceBindingAndConfirmationOnlyCreatesThePermanentFence()throws Exception{
        var f=unsent();String id=f.record();AtomicInteger calls=new AtomicInteger();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),raw->{calls.incrementAndGet();return f.endpoint(raw);});
        var before=GatewayKeyJournalTest.files(temporary);var view=catalog.review("NOT_DISPATCHED",id,"管理员");
        assertEquals("LOCAL_RECEIPT",view.state);assertTrue(view.archiveAllowed);assertEquals(0,calls.get());assertEquals(before,GatewayKeyJournalTest.files(temporary));
        var done=workflow(catalog).archiveRecord("NOT_DISPATCHED",id,"管理员",view.reviewSha256,false);assertTrue(done.archived);assertFalse(done.continueAllowed);assertEquals(1,f.writes);
        assertTrue(catalog.archive("NOT_DISPATCHED",id,"管理员",view.reviewSha256,false).archived);assertEquals(1,f.writes);
    }
    @Test void noDispatchRootAbsenceAndPartialLocalIntentNeverEnableMetadataResend()throws Exception{
        var f=unsent();String id=f.record();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        var view=catalog.review("NOT_DISPATCHED",id,"管理员");f.loseBefore=true;var pending=catalog.archive("NOT_DISPATCHED",id,"管理员",view.reviewSha256,false);
        assertEquals("UNKNOWN",pending.state);assertNotNull(pending.archiveId);assertFalse(pending.continueAllowed);f.loseBefore=false;
        assertEquals("ARCHIVE_NOT_ALLOWED",catalog.archive("NOT_DISPATCHED",id,"管理员",pending.reviewSha256,false).error);assertEquals(1,f.writes);
    }
    @Test void noDispatchCannotConcealAnOwningIntentEvenThroughTheNewWorkflowApi()throws Exception{
        var f=unsent();String id=f.record();var catalog=new GatewayKeyArchiveCatalog(temporary.toRealPath(),f::endpoint);
        Path owning=temporary.resolve("gateway-key-operations");Files.createDirectory(owning);Files.setPosixFilePermissions(owning,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Files.createDirectory(owning.resolve(id));assertThrows(IOException.class,()->workflow(catalog).reviewArchive("NOT_DISPATCHED",id,"管理员"));assertEquals(0,f.writes);
    }
    @Test void selectorAndCursorAreBoundedIdentifiersRatherThanPathsOrRootActions(){
        assertTrue(GatewayKeyArchiveInputs.cursor(null));assertTrue(GatewayKeyArchiveInputs.cursor(""));
        assertTrue(GatewayKeyArchiveInputs.cursor("ADMISSION:"+GatewayKeyProtocolTest.id()));
        for(String value:new String[]{"../path","restore","ADMISSION:../key","HANDOFF:"+GatewayKeyProtocolTest.id()+":x"})assertFalse(GatewayKeyArchiveInputs.cursor(value));
        assertFalse(GatewayKeyArchiveInputs.kind("journal-archive"));
    }
}
