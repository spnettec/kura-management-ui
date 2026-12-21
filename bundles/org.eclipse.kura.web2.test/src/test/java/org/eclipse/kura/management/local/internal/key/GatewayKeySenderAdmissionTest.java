/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeySenderAdmissionTest {
    @TempDir Path temporary;
    static final class Root implements GatewayKeySenderAdmission.Endpoint {
        int reservations,reads,closes; boolean lose,existing,denied,loseClose;
        final Map<String,JsonObject> records=new HashMap<>();
        final List<byte[]> buffers=new ArrayList<>();
        @Override public byte[] exchange(byte[] raw) throws Exception {
            buffers.add(raw);JsonObject input=GatewayKeyGenerationProtocol.strict(raw);String action=input.get("action").getAsString();
            if(!"sender-reserve".equals(action)) {
                assertTrue(List.of("sender-admission-read","sender-admission-close").contains(action));
                JsonObject record=records.get(input.get("admissionId").getAsString());assertNotNull(record);
                if("sender-admission-close".equals(action)) {
                    closes++;if(!List.of("RESERVED","NOT_ADMITTED").contains(record.get("state").getAsString())) { throw new IOException("UNRESOLVED_OPERATION"); }
                    record.addProperty("state","NOT_ADMITTED");if(loseClose) { throw new IOException("close response lost"); }
                } else { reads++; }
                JsonObject reply=record.deepCopy();reply.addProperty("newlyReserved",false);byte[] response=reply.toString().getBytes(StandardCharsets.UTF_8);buffers.add(response);return response;
            }
            reservations++;
            JsonObject nativeRequest=input.getAsJsonObject("request").getAsJsonObject("request");
            JsonObject reply=new JsonObject();reply.addProperty("schema",1);reply.add("admissionId",input.get("admissionId"));
            reply.addProperty("state",denied?"NOT_ADMITTED":"RESERVED");reply.addProperty("source","gwt");reply.add("namespaceSha256",input.get("namespaceSha256"));
            reply.add("nativeOperationId",nativeRequest.get(nativeRequest.has("handoffId")?"handoffId":"operationId"));
            reply.add("nativeAction",nativeRequest.get("action"));reply.addProperty("newlyReserved",!existing && !denied);
            records.put(input.get("admissionId").getAsString(),reply.deepCopy());if(lose) { throw new IOException("reservation response lost"); }
            byte[] response=reply.toString().getBytes(StandardCharsets.UTF_8);buffers.add(response);return response;
        }
    }
    static GatewayKeySenderAdmission model(Path data) {
        return new GatewayKeySenderAdmission(data,new Root(),new GatewayKeySenderNamespace(data,new GatewayKeySenderNamespaceTest.Root()));
    }
    private GatewayKeySenderAdmission sender(Root root) throws Exception {
        return new GatewayKeySenderAdmission(temporary.toRealPath(),root,new GatewayKeySenderNamespace(temporary.toRealPath(),new GatewayKeySenderNamespaceTest.Root()));
    }
    private JsonObject request() {
        JsonObject value=GatewayKeyProtocol.request("backup-create");value.addProperty("operationId",GatewayKeySenderNamespaceTest.ID);
        value.addProperty("passphrase","admission-synthetic-secret");return value;
    }
    @Test void rootReservationPrecedesTheKeyIntentAndEveryMutatorGetsTheSingleIntakeEnvelope() throws Exception {
        Root root=new Root();JsonObject request=request();
        byte[] frame=sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request,"admin",()->{
            assertEquals(1,root.reservations);
            assertFalse(Files.exists(temporary.resolve("gateway-key-operations")));
            return GatewayKeySenderNamespace.encode(request);
        });
        JsonObject outer=GatewayKeyGenerationProtocol.strict(frame);assertEquals("sender-command",outer.get("action").getAsString());
        assertEquals("gwt-bound-request",outer.getAsJsonObject("request").get("action").getAsString());
        assertEquals(request,outer.getAsJsonObject("request").getAsJsonObject("request"));
        for(byte[] buffer:root.buffers) { assertArrayEquals(new byte[buffer.length],buffer); }
        try(Stream<Path> files=Files.walk(temporary)) {
            for(Path file:(Iterable<Path>)files::iterator) {
                if(Files.isRegularFile(file)) { assertFalse(Files.readString(file).contains("admission-synthetic-secret")); }
            }
        }
    }
    @Test void reservationLossConsumesTheLocalAttemptAndNeverCreatesOrRepeatsAKeyWriter() throws Exception {
        Root root=new Root();root.lose=true;AtomicInteger callbacks=new AtomicInteger();
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        root.lose=false;
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());assertEquals(1,root.reservations);assertFalse(Files.exists(temporary.resolve("gateway-key-operations")));
    }
    @Test void anExistingRootReservationIsNeverFirstWriterPermission() throws Exception {
        Root root=new Root();root.existing=true;AtomicInteger callbacks=new AtomicInteger();
        assertThrows(Exception.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());
    }
    @Test void scopeClearsAfterWriterFailureAndCannotWrapAChangedRequest() throws Exception {
        Root root=new Root();JsonObject request=request();
        assertThrows(IOException.class,()->sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request,"admin",()->{
            JsonObject changed=request.deepCopy();changed.addProperty("passphrase","another");
            assertThrows(IOException.class,()->GatewayKeySenderNamespace.encode(changed));throw new IOException("writer response lost");
        }));
        assertFalse(GatewayKeySenderAdmission.active());assertEquals(request,GatewayKeyGenerationProtocol.strict(GatewayKeySenderNamespace.encode(request)));
    }
    @Test void originalReadsStayReadOnlyInsideTheReservedScope() throws Exception {
        Root root=new Root();JsonObject read=GatewayKeyProtocol.request("operation-read");read.addProperty("operationId",GatewayKeySenderNamespaceTest.ID);
        byte[] frame=sender(root).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",()->GatewayKeySenderNamespace.encode(read));
        assertEquals("gwt-bound-request",GatewayKeyGenerationProtocol.strict(frame).get("action").getAsString());
    }
    @Test void rootRejectionBecomesAnImmutableLocalNoDispatchReceiptOnlyBeforeTheKeyCallback() throws Exception {
        Root root=new Root();root.denied=true;Path data=temporary.toRealPath();AtomicInteger callbacks=new AtomicInteger();
        GatewayKeyWorkflowAdmission gate=new GatewayKeyWorkflowAdmission(data,GatewayKeyJournalTest::absent,
            request->null,request->null,sender(root));
        var denied=assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,
            GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals("NOT_DISPATCHED",denied.legacyResult().state);assertEquals(0,callbacks.get());
        assertNotNull(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));
        root.denied=false;
        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,
            GatewayKeySenderNamespaceTest.ID,request(),"admin",callbacks::incrementAndGet));
        assertEquals(0,callbacks.get());assertEquals(1,root.reservations);
    }
    private GatewayKeyWorkflowAdmission gate(GatewayKeySenderAdmission sender) throws Exception {
        return new GatewayKeyWorkflowAdmission(temporary.toRealPath(),GatewayKeyJournalTest::absent,r->null,r->null,sender);
    }
    private Path fullNoDispatchHistory() throws Exception {
        Path data = temporary.toRealPath();
        var receipts = new GatewayKeyNoDispatchJournal(data);
        for (int i = 0; i < 64; i++) {
            String id = GatewayKeyProtocolTest.id();
            JsonObject operation = request();
            operation.addProperty("operationId", id);
            var kind = GatewayKeyWorkflowAdmission.Kind.LEGACY;
            receipts.record(kind, id, GatewayKeyNoDispatchJournal.metadata(kind, operation, "admin"));
        }
        return data.resolve("gateway-key-not-dispatched");
    }

    private void blockGenerationSender() throws Exception {
        Path journal = Files.createDirectory(temporary.toRealPath().resolve("gateway-key-generations"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        String id = GatewayKeyProtocolTest.id();
        JsonObject intent = GatewayKeyProtocol.request("generation-prepare");
        intent.addProperty("operationId", id);
        intent.addProperty("operator", "admin");
        JsonObject source = new JsonObject();
        source.addProperty("keySha256", "a".repeat(64));
        source.add("ringSha256", JsonNull.INSTANCE);
        intent.add("expectedSource", source);
        var file = Files.createFile(journal.resolve(id + ".json"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, intent.toString());
    }

    @Test void aFullNoDispatchJournalClosesTheFreshBlockedRequestWithoutAKeyWriter() throws Exception {
        Path history = fullNoDispatchHistory();
        var before = GatewayKeyJournalTest.files(history);
        blockGenerationSender();
        Root root = new Root();
        var kind = GatewayKeyWorkflowAdmission.Kind.LEGACY;
        String id = GatewayKeySenderNamespaceTest.ID;

        var denied = assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,
                () -> gate(sender(root)).submit(kind, id, request(), "admin", () -> fail("unexpected key writer")));
        assertEquals("NOT_ADMITTED", denied.legacyResult().state);
        assertEquals("ROOT_ADMISSION_CLOSED", denied.legacyResult().resultSource);
        assertEquals(1, root.reservations);
        assertEquals(1, root.closes);
        assertEquals(before, GatewayKeyJournalTest.files(history));
        assertEquals("NOT_ADMITTED", gate(sender(root)).originalReceipt(kind, id, "admin").legacyResult().state);
        assertThrows(IOException.class, () -> gate(sender(root)).originalReceipt(kind, id, "other-admin"));
        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,
                () -> gate(sender(root)).submit(kind, id, request(), "admin", () -> fail("old ID became a writer")));
        assertEquals(1, root.reservations);
        assertEquals(1, root.closes);
        assertFalse(Files.exists(temporary.resolve("gateway-key-operations")));
    }

    @Test void positiveRootRejectionAtCapacityNeedsOnlyTheOriginalRead() throws Exception {
        var before = GatewayKeyJournalTest.files(fullNoDispatchHistory());
        Root root = new Root();
        root.denied = true;
        var kind = GatewayKeyWorkflowAdmission.Kind.LEGACY;
        String id = GatewayKeySenderNamespaceTest.ID;

        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,
                () -> gate(sender(root)).submit(kind, id, request(), "admin", () -> fail("unexpected key writer")));
        assertEquals("NOT_ADMITTED", gate(sender(root)).originalReceipt(kind, id, "admin").legacyResult().state);
        assertEquals(1, root.reservations);
        assertEquals(0, root.closes);
        assertEquals(before, GatewayKeyJournalTest.files(temporary.resolve("gateway-key-not-dispatched")));
    }

    @Test void lostCapacityClosureStaysUnknownUntilTheOriginalIsExplicitlyClosed() throws Exception {
        fullNoDispatchHistory();
        blockGenerationSender();
        Root root = new Root();
        root.loseClose = true;
        var kind = GatewayKeyWorkflowAdmission.Kind.LEGACY;
        String id = GatewayKeySenderNamespaceTest.ID;

        assertThrows(IOException.class,
                () -> gate(sender(root)).submit(kind, id, request(), "admin", () -> fail("unexpected key writer")));
        assertEquals(1, root.reservations);
        assertEquals(1, root.closes);
        assertNull(gate(sender(root)).originalReceipt(kind, id, "admin"));
        root.loseClose = false;
        assertTrue(gate(sender(root)).senderAdmissions("admin").get(0).closeAllowed);
        gate(sender(root)).closeSenderAdmission(kind, id, "admin");
        assertEquals("NOT_ADMITTED", gate(sender(root)).originalReceipt(kind, id, "admin").legacyResult().state);
        assertEquals(1, root.reservations);
        assertEquals(2, root.closes);
    }

    private GatewayKeySenderAdmission lostReservation(Root root) throws Exception {
        root.lose=true;var sender=sender(root);
        assertThrows(IOException.class,()->sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,request(),"admin",()->fail("lost permit cannot call writer")));
        root.lose=false;return sender;
    }
    @Test void archiveReadRunsBetweenOriginalReservationLookups() throws Exception {
        Root root = new Root();
        Path data = temporary.toRealPath();
        CountDownLatch first = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        CountDownLatch second = new CountDownLatch(1), releaseSecond = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        var sender = new GatewayKeySenderAdmission(data, raw -> {
            JsonObject input = GatewayKeyGenerationProtocol.strict(raw);
            if ("sender-admission-read".equals(input.get("action").getAsString())) {
                boolean firstRead = reads.incrementAndGet() == 1;
                (firstRead ? first : second).countDown();
                assertTrue((firstRead ? releaseFirst : releaseSecond).await(5, TimeUnit.SECONDS));
            }
            return root.exchange(raw);
        }, new GatewayKeySenderNamespace(data, new GatewayKeySenderNamespaceTest.Root()));
        for (int i = 0; i < 2; i++) {
            String id = GatewayKeyProtocolTest.id();
            JsonObject operation = request();
            operation.addProperty("operationId", id);
            sender.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY, id, operation, "admin", () -> null);
        }
        root.records.values().forEach(row -> row.addProperty("state", "TERMINAL"));
        var gate = gate(sender);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var admissions = executor.submit(() -> gate.senderAdmissions("admin"));
            assertTrue(first.await(5, TimeUnit.SECONDS));
            AtomicReference<Thread> reader = new AtomicReference<>();
            var page = executor.submit(() -> {
                reader.set(Thread.currentThread());
                return gate.listArchives("admin", null);
            });
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(750);
            while (reader.get() == null || reader.get().getState() != Thread.State.TIMED_WAITING) {
                assertTrue(System.nanoTime() < deadline, "archive reader did not queue behind the first lookup");
                Thread.sleep(1);
            }
            releaseFirst.countDown();
            assertTrue(second.await(5, TimeUnit.SECONDS));
            assertEquals(2, page.get(2, TimeUnit.SECONDS).records.size());
            assertFalse(admissions.isDone());
            releaseSecond.countDown();
            assertEquals(2, admissions.get(5, TimeUnit.SECONDS).size());
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            executor.shutdownNow();
        }
    }
    @Test void lostReservationCanBeReadThenExplicitlyClosedAndItsOriginalNeverBecomesAWriter() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);
        var original=GatewayKeyJournalTest.files(temporary.resolve("gateway-key-admissions"));
        var row=gate.senderAdmissions("admin").get(0);assertEquals("RESERVED",row.state);assertTrue(row.closeAllowed);assertEquals(0,root.closes);
        gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin");assertEquals(1,root.closes);
        assertEquals(original,GatewayKeyJournalTest.files(temporary.resolve("gateway-key-admissions")));
        assertEquals("NOT_DISPATCHED",gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin").legacyResult().state);
        assertFalse(gate.senderAdmissions("admin").get(0).closeAllowed);
        AtomicInteger calls=new AtomicInteger();
        assertThrows(GatewayKeyWorkflowAdmission.NotDispatched.class,()->gate.submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,request(),"admin",calls::incrementAndGet));
        assertEquals(0,calls.get());assertEquals(1,root.reservations);
    }
    @Test void lostCloseResponseNeedsFreshOriginalReadAndOnlyRetriesIdempotentMetadataClose() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);root.loseClose=true;
        assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));
        assertNull(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));root.loseClose=false;
        var row=gate.senderAdmissions("admin").get(0);assertEquals("NOT_ADMITTED",row.state);assertTrue(row.closeAllowed);
        gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin");assertNotNull(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin"));
        assertEquals(1,root.reservations);assertEquals(2,root.closes);
    }
    @Test void anotherOperatorCannotQueryOrCloseAndAnIntakeRemainsUnknown() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);
        assertTrue(gate.senderAdmissions("other-admin").isEmpty());
        assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"other-admin"));assertEquals(0,root.closes);
        root.records.values().forEach(r->r.addProperty("state","INTAKE"));
        var row=gate.senderAdmissions("admin").get(0);assertEquals("UNKNOWN",row.state);assertFalse(row.closeAllowed);
        assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin"));assertNull(gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,row.operationId,"admin"));
    }
    @Test void existingPrivateIntentCanOnlyBeRetainedWithPositiveOriginalRootNonAdmission() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);String id=GatewayKeySenderNamespaceTest.ID;
        new GatewayKeyJournal(temporary.resolve("gateway-key-operations")).submit(id,"backup-create","admin",null,null,()->{throw new IOException("uncertain writer");},GatewayKeyJournalTest::absent);
        var before=GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations"));
        assertTrue(gate.senderAdmissions("admin").get(0).closeAllowed);
        gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,"admin");assertEquals(1,root.closes);
        var proof=gate.originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,"admin").legacyResult();
        assertEquals("NOT_ADMITTED",proof.state);assertEquals("ROOT_ADMISSION_CLOSED",proof.resultSource);
        assertEquals(before,GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations")));
        assertFalse(Files.exists(temporary.resolve("gateway-key-not-dispatched")));
    }
    @Test void missingNamespaceOrMalformedRootProofCannotEnableClose() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);
        root.records.values().forEach(r->r.addProperty("nativeAction","restore"));
        assertFalse(gate.senderAdmissions("admin").get(0).closeAllowed);
        assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));
        Files.delete(temporary.resolve("gateway-key-namespace.json"));int before=root.closes;
        assertEquals("UNKNOWN",gate.senderAdmissions("admin").get(0).state);
        assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));assertEquals(before,root.closes);
    }
    @Test void tornAttemptIsPreservedAndNeverRepairedDuringMetadataReadOrClose() throws Exception {
        Root root=new Root();var sender=lostReservation(root);var gate=gate(sender);
        Path complete=temporary.resolve("gateway-key-admissions").resolve(GatewayKeySenderNamespaceTest.ID).resolve("complete");Files.writeString(complete,"0".repeat(64)+"\n");
        var before=GatewayKeyJournalTest.files(temporary.resolve("gateway-key-admissions"));
        assertThrows(IOException.class,()->gate.senderAdmissions("admin"));assertThrows(IOException.class,()->gate.closeSenderAdmission(GatewayKeyWorkflowAdmission.Kind.LEGACY,GatewayKeySenderNamespaceTest.ID,"admin"));
        assertEquals(before,GatewayKeyJournalTest.files(temporary.resolve("gateway-key-admissions")));assertEquals(0,root.closes);
    }
}
