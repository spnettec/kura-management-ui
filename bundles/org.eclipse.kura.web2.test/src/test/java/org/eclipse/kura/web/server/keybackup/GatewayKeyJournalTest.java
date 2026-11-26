/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyJournalTest {
    @TempDir Path temporary;
    Path root() throws Exception { return temporary.toRealPath().resolve("operations"); }
    GatewayKeyJournal journal() throws Exception { return new GatewayKeyJournal(root()); }
    static GwtGatewayKeyResult absent(String id) throws Exception {
        return GatewayKeyProtocol.project(GatewayKeyProtocolTest.original(id), "{\"schema\":1,\"state\":\"NOT_FOUND\"}");
    }
    static GwtGatewayKeyResult success(String id) throws Exception {
        return GatewayKeyProtocol.project(GatewayKeyProtocolTest.original(id), GatewayKeyProtocolTest.success(id).toString());
    }
    static Map<String, String> files(Path root) throws Exception {
        Map<String, String> result = new HashMap<>();
        if (!Files.exists(root)) { return result; }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(root.relativize(path).toString(), GatewayKeyJournal.hash(Files.readAllBytes(path)));
            }
        }
        return result;
    }
    @Test void successfulBackupIsCachedWithoutSecretsAndDuplicateNeverCallsWriter() throws Exception {
        String id = GatewayKeyProtocolTest.id(); AtomicInteger writes = new AtomicInteger();
        var result = journal().submit(id, "backup-create", "admin", null, null, () -> { writes.incrementAndGet(); return success(id); }, GatewayKeyJournalTest::absent);
        assertEquals("SUCCEEDED", result.state); Map<String, String> before = files(root());
        assertEquals(result.backupJson, journal().original(id, ignored -> { throw new AssertionError("cached original only"); }).backupJson);
        assertEquals("SUCCEEDED", journal().submit(id, "backup-create", "admin", null, null,
                () -> { throw new AssertionError("never repeat"); }, ignored -> { throw new AssertionError(); }).state);
        assertEquals(before, files(root())); assertEquals(1, writes.get());
        var rows = journal().list(); assertEquals(1, rows.size()); assertNull(rows.get(0).backupJson); assertNotNull(rows.get(0).createdAt);
        try (var paths = Files.walk(root())) {
            for (Path path : paths.toList()) {
                assertEquals(Files.isDirectory(path) ? "rwx------" : "rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
                if (Files.isRegularFile(path)) { assertFalse(Files.readString(path).contains(GatewayKeyProtocolTest.PASSWORD)); }
            }
        }
    }
    @Test void lostResponseResolvesOnlyTheOriginalUuidWithoutBackfillOrRetry() throws Exception {
        String id = GatewayKeyProtocolTest.id(); AtomicInteger writes = new AtomicInteger();
        var result = journal().submit(id, "backup-create", "admin", null, null, () -> { writes.incrementAndGet(); throw new IOException(); }, GatewayKeyJournalTest::absent);
        assertEquals("UNKNOWN", result.state); Map<String, String> before = files(root());
        var resolved = journal().original(id, query -> { assertEquals(id, query); return success(query); });
        assertEquals("SUCCEEDED", resolved.state); assertEquals(before, files(root()));
        assertEquals("SUCCEEDED", journal().submit(id, "backup-create", "admin", null, null,
                () -> { throw new AssertionError(); }, GatewayKeyJournalTest::success).state);
        assertEquals(1, writes.get()); assertEquals(before, files(root())); assertFalse(Files.exists(root().resolve(id).resolve("result.json")));
    }
    @Test void unknownFencesNewOperationsButAuthoritativeOriginalCanAdmitANewRequest() throws Exception {
        String first = GatewayKeyProtocolTest.id(), blocked = GatewayKeyProtocolTest.id(), next = GatewayKeyProtocolTest.id();
        journal().submit(first, "backup-create", "admin", null, null, () -> { throw new IOException(); }, GatewayKeyJournalTest::absent);
        var denial = journal().submit(blocked, "backup-create", "admin", null, null, () -> { throw new AssertionError(); }, GatewayKeyJournalTest::absent);
        assertEquals("REJECTED", denial.state); assertEquals(first, denial.blockingOperationId); assertEquals("SERVER_PREFLIGHT", denial.resultSource);
        Map<String, String> before = files(root().resolve(first));
        var accepted = journal().submit(next, "backup-create", "admin", null, null, () -> success(next),
                query -> query.equals(first) ? success(first) : absent(query));
        assertEquals("SUCCEEDED", accepted.state); assertEquals(before, files(root().resolve(first)));
    }
    @Test void rootNotFoundNeverSettlesAnUncertainWrite() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        journal().submit(id, "backup-create", "admin", null, null, () -> { throw new IOException(); }, GatewayKeyJournalTest::absent);
        var view = journal().original(id, GatewayKeyJournalTest::absent);
        assertEquals("UNKNOWN", view.state); assertFalse(view.isTerminal());
    }
    @Test void provenLocalBeforeDispatchRejectionSurvivesReload() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        var result = journal().submit(id, "backup-create", "admin", null, null,
                () -> { throw new GatewayKeyClient.BeforeDispatch("UNAVAILABLE"); }, GatewayKeyJournalTest::absent);
        assertEquals("REJECTED", result.state); assertEquals("SERVER_PREFLIGHT", result.resultSource);
        assertEquals(result.resultSource, journal().original(id, ignored -> { throw new AssertionError(); }).resultSource);
    }
    @Test void genericRootErrorAndMissingOriginalNeverSettleOrRedispatch() throws Exception {
        for (String code : List.of("CONFLICT", "INVALID_ARGUMENT", "BUSY", "BACKUP_REJECTED", "UNSAFE_JOURNAL")) {
            Path root = temporary.toRealPath().resolve(code); var journal = new GatewayKeyJournal(root);
            String id = GatewayKeyProtocolTest.id(); AtomicInteger writes = new AtomicInteger();
            var result = journal.submit(id, "backup-create", "admin", null, null, () -> {
                writes.incrementAndGet(); return GatewayKeyProtocol.project(GatewayKeyProtocolTest.create(id), "{\"schema\":1,\"error\":\""+code+"\"}");
            }, GatewayKeyJournalTest::absent);
            assertEquals("UNKNOWN", result.state, code); assertFalse(result.isTerminal()); Map<String,String> before = files(root);
            assertEquals("UNKNOWN", journal.submit(id, "backup-create", "admin", null, null,
                    () -> { throw new AssertionError("no redispatch after a generic error"); }, GatewayKeyJournalTest::absent).state);
            assertEquals(1, writes.get()); assertEquals(before, files(root));
        }
    }
    @Test void historicalRootPreflightRejectionNeedsOriginalEvidenceWithoutRewritingItsFiles() throws Exception {
        String id = GatewayKeyProtocolTest.id(); var journal = journal();
        journal.submit(id, "backup-create", "admin", null, null,
                () -> { throw new GatewayKeyClient.BeforeDispatch("CONFLICT"); }, GatewayKeyJournalTest::absent);
        Path slot = root().resolve(id), result = slot.resolve("result.json");
        String historical = Files.readString(result).replace("SERVER_PREFLIGHT", "ROOT_PREFLIGHT");
        Files.writeString(result, historical); Files.writeString(slot.resolve("result-complete"), GatewayKeyJournal.hash(historical.getBytes(StandardCharsets.UTF_8))+"\n");
        Map<String,String> before = files(slot);
        assertEquals("UNKNOWN", journal.original(id, GatewayKeyJournalTest::absent).state);
        assertEquals("UNKNOWN", journal.list().get(0).state);
        assertEquals("SUCCEEDED", journal.original(id, GatewayKeyJournalTest::success).state);
        assertEquals(before, files(slot));
    }
    @Test void cachedSuccessCannotAdmitANewRequestWithoutCurrentOriginalProof() throws Exception {
        String first = GatewayKeyProtocolTest.id(), next = GatewayKeyProtocolTest.id(); var journal = journal();
        journal.submit(first,"backup-create","admin",null,null,() -> success(first),GatewayKeyJournalTest::absent);
        var result = journal.submit(next,"backup-create","admin",null,null,() -> { throw new AssertionError("no next writer"); },GatewayKeyJournalTest::absent);
        assertEquals("REJECTED",result.state); assertEquals("SERVER_PREFLIGHT",result.resultSource); assertEquals(first,result.blockingOperationId);
    }
    @Test void existingRootOperationWinsOverAConflictingSubmission() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        assertEquals("SUCCEEDED", journal().submit(id, "backup-create", "admin", null, null,
                () -> { throw new AssertionError("original already exists"); }, GatewayKeyJournalTest::success).state);
        String race = GatewayKeyProtocolTest.id(); AtomicInteger reads = new AtomicInteger();
        var result = journal().submit(race, "backup-create", "admin", null, null,
                () -> GatewayKeyProtocol.project(GatewayKeyProtocolTest.create(race), "{\"schema\":1,\"error\":\"CONFLICT\"}"),
                query -> query.equals(id) ? success(id) : (reads.getAndIncrement() == 0 ? absent(query) : success(query)));
        assertEquals("SUCCEEDED", result.state); assertEquals("ROOT_ORIGINAL", result.resultSource);
    }
    @Test void everyDurabilityBoundaryConsumesItsUuidAndNeverResumesTheWriter() throws Exception {
        for (String boundary : List.of("operation-created", "request", "request-complete", "submitted", "writer-returned", "result", "result-complete")) {
            Path root = temporary.toRealPath().resolve(boundary); String id = GatewayKeyProtocolTest.id(); AtomicInteger writes = new AtomicInteger();
            var journal = new GatewayKeyJournal(root, at -> { if (boundary.equals(at)) { throw new IOException("INJECTED"); } });
            assertThrows(IOException.class, () -> journal.submit(id, "backup-create", "admin", null, null,
                    () -> { writes.incrementAndGet(); return success(id); }, GatewayKeyJournalTest::absent));
            var clean = new GatewayKeyJournal(root); Map<String, String> before = files(root);
            var result = clean.original(id, query -> writes.get() == 1 ? success(query) : absent(query));
            boolean settled = boundary.equals("writer-returned") || boundary.equals("result-complete");
            assertEquals(settled ? "SUCCEEDED" : "UNKNOWN", result.state, boundary);
            assertEquals(before, files(root), boundary); assertTrue(writes.get() <= 1);
            clean.submit(id, "backup-create", "admin", null, null, () -> { throw new AssertionError("no resumed writer"); }, GatewayKeyJournalTest::absent);
            assertEquals(before, files(root), boundary);
        }
    }
    @Test void missingOrDamagedLocalRecordsNeverGetRepairedFromRoot() throws Exception {
        String id = GatewayKeyProtocolTest.id(); journal().submit(id, "backup-create", "admin", null, null, () -> success(id), GatewayKeyJournalTest::absent);
        Path marker = root().resolve(id).resolve("result-complete"); Files.move(marker, temporary.resolve("retained-marker"));
        Map<String, String> before = files(root());
        assertEquals("UNKNOWN", journal().original(id, ignored -> { throw new AssertionError("do not reconstruct damaged evidence"); }).state);
        assertEquals(before, files(root())); assertFalse(Files.exists(marker));
    }
    @Test void manualOriginalAndEmptyInventoryDoNotCreateLocalHistory() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        assertEquals("SUCCEEDED", journal().original(id, GatewayKeyJournalTest::success).state);
        assertFalse(Files.exists(root())); assertTrue(journal().list().isEmpty()); assertFalse(Files.exists(root()));
        assertThrows(Exception.class, () -> journal().original("../key", ignored -> { throw new AssertionError(); }));
    }
    @Test void unsafePathsAndHardLinkedFilesFailClosed() throws Exception {
        Path outside = temporary.toRealPath().resolve("outside"); Files.createDirectory(outside); Files.createSymbolicLink(root(), outside);
        assertThrows(Exception.class, () -> journal().submit(GatewayKeyProtocolTest.id(), "backup-create", "admin", null, null,
                () -> { throw new AssertionError(); }, ignored -> { throw new AssertionError(); }));
        Files.delete(root());
        String id = GatewayKeyProtocolTest.id(); journal().submit(id, "backup-create", "admin", null, null, () -> success(id), GatewayKeyJournalTest::absent);
        Files.createLink(temporary.resolve("retained-linked-request"), root().resolve(id).resolve("request.json"));
        assertEquals("UNKNOWN", journal().original(id, ignored -> { throw new AssertionError(); }).state);
    }
    @Test void concurrentJournalInstancesDispatchOnlyOnce() throws Exception {
        String id = GatewayKeyProtocolTest.id(); AtomicInteger writes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1); var threads = Executors.newFixedThreadPool(2);
        try {
            var first = threads.submit(() -> journal().submit(id, "backup-create", "admin", null, null, () -> {
                writes.incrementAndGet(); entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return success(id);
            }, GatewayKeyJournalTest::absent));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var duplicate = threads.submit(() -> journal().submit(id, "backup-create", "admin", null, null,
                    () -> { throw new AssertionError(); }, GatewayKeyJournalTest::absent));
            release.countDown(); assertEquals("SUCCEEDED", first.get(5, TimeUnit.SECONDS).state);
            assertEquals("SUCCEEDED", duplicate.get(5, TimeUnit.SECONDS).state); assertEquals(1, writes.get());
        } finally { release.countDown(); threads.shutdownNow(); assertTrue(threads.awaitTermination(5, TimeUnit.SECONDS)); }
    }
    @Test void restoreJournalContainsOnlyPublicHashesAndChecksOriginalKeyBinding() throws Exception {
        String id = GatewayKeyProtocolTest.id();
        assertThrows(Exception.class, () -> journal().submit(id, "restore", "admin", GatewayKeyProtocolTest.HASH, GatewayKeyProtocolTest.HASH,
                () -> success(id), GatewayKeyJournalTest::absent));
        // An original backup result cannot be accepted as a restore result, even for the same UUID.
        assertEquals("UNKNOWN", journal().original(id, GatewayKeyJournalTest::success).state);
        String request = Files.readString(root().resolve(id).resolve("request.json"), StandardCharsets.UTF_8);
        assertTrue(request.contains("expectedKeySha256")); assertFalse(request.contains("passphrase")); assertFalse(request.contains("encrypted"));
    }
}
