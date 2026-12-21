/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.kura.management.local.GatewayKeyResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyWorkflowAdmissionTest {
    @TempDir Path temporary;
    final Map<String,GatewayKeyResult> legacy = new HashMap<>();
    final GatewayKeyGenerationJournalTest.Root generation = new GatewayKeyGenerationJournalTest.Root();
    GatewayKeyHandoffJournalTest.Root handoff;
    Path data() throws Exception { return temporary.toRealPath(); }
    GatewayKeyWorkflowAdmission admission() throws Exception {
        return new GatewayKeyWorkflowAdmission(data(),id -> legacy.containsKey(id) ? legacy.get(id) : GatewayKeyJournalTest.absent(id),
                generation,request -> { if (handoff == null) { throw new AssertionError("no handoff exists"); } return handoff.call(request); });
    }
    GatewayKeyJournal legacyJournal() throws Exception { return new GatewayKeyJournal(data().resolve("gateway-key-operations")); }
    void blocked(GatewayKeyWorkflowAdmission.Kind... kinds) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        for (var kind : kinds) {
            assertThrows(Exception.class, () -> admission().submit(kind,GatewayKeyProtocolTest.id(),() -> { calls.incrementAndGet(); return null; }));
        }
        assertEquals(0,calls.get());
    }
    @Test void unknownLegacyBlocksGenerationAndHandoffEvenWhenRootReportsAbsence() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        legacyJournal().submit(id,"backup-create","admin",null,null,() -> { throw new IOException(); },GatewayKeyJournalTest::absent);
        blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyWorkflowAdmission.Kind.HANDOFF);
    }
    @Test void unknownGenerationFromAnotherOperatorBlocksLegacyAndHandoff() throws Exception {
        var request = GatewayKeyGenerationProtocolTest.prepare(); generation.lose = true; generation.absent = true;
        new GatewayKeyGenerationJournal(data().resolve("gateway-key-generations")).submit(request,"another-admin",generation);
        blocked(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyWorkflowAdmission.Kind.HANDOFF);
    }
    @Test void unknownHandoffBlocksLegacyAndGeneration() throws Exception {
        var request = GatewayKeyHandoffProtocolTest.intent(); handoff = new GatewayKeyHandoffJournalTest.Root(request); handoff.lose = true; handoff.absent = true;
        new GatewayKeyHandoffJournal(data().resolve("gateway-key-handoffs")).submit(request,handoff);
        blocked(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyWorkflowAdmission.Kind.GENERATION);
    }
    @Test void cachedLegacySuccessCannotAdmitAnotherSenderWhenCurrentRootOriginalIsMissing() throws Exception {
        String id = GatewayKeyProtocolTest.id(); legacyJournal().submit(id,"backup-create","admin",null,null,() -> GatewayKeyJournalTest.success(id),GatewayKeyJournalTest::absent);
        assertEquals("SUCCEEDED",legacyJournal().list().get(0).state);
        blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyWorkflowAdmission.Kind.HANDOFF);
    }
    @Test void damagedHistoryDoesNotGetBackfilledFromAnAvailableRootSuccess() throws Exception {
        String id = GatewayKeyProtocolTest.id(); var result = GatewayKeyJournalTest.success(id); legacy.put(id,result);
        legacyJournal().submit(id,"backup-create","admin",null,null,() -> result,GatewayKeyJournalTest::absent);
        Path slot = data().resolve("gateway-key-operations").resolve(id); Files.delete(slot.resolve("result-complete"));
        var before = GatewayKeyJournalTest.files(slot); blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION);
        assertEquals(before,GatewayKeyJournalTest.files(slot));
    }
    @Test void provenLocalBeforeDispatchRejectionDoesNotBecomeAFalseGlobalUnknown() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        legacyJournal().submit(id,"backup-create","admin",null,null,() -> { throw new GatewayKeyClient.BeforeDispatch("UNAVAILABLE"); },GatewayKeyJournalTest::absent);
        assertEquals("allowed",admission().submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyProtocolTest.id(),() -> "allowed"));
    }
    @Test void eachMatchingRootOriginalAllowsTheNextSenderWithoutPersistingRootResults() throws Exception {
        String id = GatewayKeyProtocolTest.id(); legacy.put(id,GatewayKeyJournalTest.success(id));
        legacyJournal().submit(id,"backup-create","admin",null,null,() -> legacy.get(id),GatewayKeyJournalTest::absent);
        var p = GatewayKeyGenerationProtocolTest.prepare(); new GatewayKeyGenerationJournal(data().resolve("gateway-key-generations")).submit(p,"admin",generation);
        var h = GatewayKeyHandoffProtocolTest.intent(); handoff = new GatewayKeyHandoffJournalTest.Root(h);
        new GatewayKeyHandoffJournal(data().resolve("gateway-key-handoffs")).submit(h,handoff);
        var before = GatewayKeyJournalTest.files(data().resolve("gateway-key-operations"));
        assertEquals("allowed",admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyProtocolTest.id(),() -> {
            GatewayKeyKernelLockTest.assertOtherProcessIsBlocked(data().resolve(".gateway-key-admission.lock")); return "allowed";
        }));
        assertEquals(before,GatewayKeyJournalTest.files(data().resolve("gateway-key-operations")));
    }
    @Test void duplicateOriginalRemainsQueryableWhenAnotherSenderIsUncertain() throws Exception {
        String id = GatewayKeyProtocolTest.id(); legacy.put(id,GatewayKeyJournalTest.success(id));
        legacyJournal().submit(id,"backup-create","admin",null,null,() -> legacy.get(id),GatewayKeyJournalTest::absent);
        var p = GatewayKeyGenerationProtocolTest.prepare(); generation.lose = true; generation.absent = true;
        new GatewayKeyGenerationJournal(data().resolve("gateway-key-generations")).submit(p,"admin",generation);
        var result = admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,() -> legacyJournal().submit(id,"backup-create","admin",null,null,
                () -> { throw new AssertionError("duplicate must not write"); },GatewayKeyJournalTest::success));
        assertEquals("SUCCEEDED",result.state);
    }
    @Test void concurrentSenderInstancesCannotEnterTheSecondMutation() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1); ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> first = executor.submit(() -> admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyProtocolTest.id(),() -> {
                entered.countDown(); assertTrue(finish.await(5,TimeUnit.SECONDS));
                GatewayKeyKernelLockTest.assertOtherProcessIsBlocked(data().resolve(".gateway-key-admission.lock")); return null;
            }));
            assertTrue(entered.await(5,TimeUnit.SECONDS)); blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyWorkflowAdmission.Kind.HANDOFF);
            finish.countDown(); first.get(5,TimeUnit.SECONDS);
        } finally { finish.countDown(); executor.shutdownNow(); }
    }
    @Test void unsafeGlobalLockNeverAllowsTheCallback() throws Exception {
        Path lock = data().resolve(".gateway-key-admission.lock"), outside = data().resolve("outside"); Files.createFile(outside); Files.createSymbolicLink(lock,outside);
        blocked(GatewayKeyWorkflowAdmission.Kind.LEGACY); Files.delete(lock);
        Files.createFile(lock); Files.setPosixFilePermissions(lock,PosixFilePermissions.fromString("rw-r-----")); blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION);
        Files.setPosixFilePermissions(lock,PosixFilePermissions.fromString("rw-------")); Path extra = data().resolve("extra"); Files.createLink(extra,lock);
        blocked(GatewayKeyWorkflowAdmission.Kind.HANDOFF); Files.delete(extra);
    }
    @Test void historyReadWaitsForLocalOwnerWhileAnotherMutationRemainsBlocked() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),finish=new CountDownLatch(1),reading=new CountDownLatch(2);
        ExecutorService executor=Executors.newFixedThreadPool(3);AtomicInteger writes=new AtomicInteger();
        try {
            Future<?> writer=executor.submit(()->admission().submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeyProtocolTest.id(),()->{
                writes.incrementAndGet();entered.countDown();assertTrue(finish.await(5,TimeUnit.SECONDS));return null;
            }));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            Future<?> reader=executor.submit(()->{reading.countDown();return admission().receipts(GatewayKeyWorkflowAdmission.Kind.LEGACY,null);});
            String originalId = GatewayKeyProtocolTest.id();
            Future<?> original = executor.submit(() -> {
                reading.countDown();
                return admission().originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION, originalId, "admin");
            });
            assertTrue(reading.await(5,TimeUnit.SECONDS));
            assertThrows(TimeoutException.class,()->reader.get(50,TimeUnit.MILLISECONDS));
            assertThrows(TimeoutException.class, () -> original.get(50, TimeUnit.MILLISECONDS));
            blocked(GatewayKeyWorkflowAdmission.Kind.GENERATION,GatewayKeyWorkflowAdmission.Kind.HANDOFF);
            finish.countDown();writer.get(5,TimeUnit.SECONDS);assertEquals(java.util.List.of(),reader.get(5,TimeUnit.SECONDS));
            assertNull(original.get(5, TimeUnit.SECONDS));
            assertEquals(1,writes.get());
        } finally {finish.countDown();executor.shutdownNow();}
    }
}
