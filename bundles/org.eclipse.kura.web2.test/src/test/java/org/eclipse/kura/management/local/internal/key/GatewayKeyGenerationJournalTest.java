/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import static org.eclipse.kura.management.local.internal.key.GatewayKeyGenerationProtocolTest.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.GatewayKeyGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyGenerationJournalTest {
    @TempDir Path temporary;
    Path root() throws Exception { return temporary.toRealPath().resolve("generation"); }
    static class Root implements GatewayKeyGenerationJournal.Caller {
        final Map<String,JsonObject> records = new HashMap<>(); final AtomicInteger writes = new AtomicInteger(), reads = new AtomicInteger();
        boolean lose, absent;
        @Override public GatewayKeyGeneration call(JsonObject request) throws Exception {
            GatewayKeyGenerationProtocol.validate(request); String action = request.get("action").getAsString();
            if (action.equals("operation-read")) {
                reads.incrementAndGet(); JsonObject v = records.get(request.get("operationId").getAsString());
                if (absent || v == null) { v = new JsonObject(); v.addProperty("schema", 1); v.addProperty("state", "NOT_FOUND"); }
                return GatewayKeyGenerationProtocol.project(request, bytes(v));
            }
            if (action.equals("generation-publication-plan")) {
                reads.incrementAndGet(); JsonObject v = new JsonObject(); v.addProperty("schema", 1); v.addProperty("state", "PUBLICATION_PLAN");
                v.add("preparationId", request.get("preparationId")); v.add("verificationId", request.get("verificationId"));
                v.add("ringSha256", request.get("expectedRingSha256")); v.addProperty("cohortSha256", COHORT); v.addProperty("corePid", 123);
                v.addProperty("requiresExplicitCommit", true); return GatewayKeyGenerationProtocol.project(request, bytes(v));
            }
            writes.incrementAndGet(); JsonObject v = action.equals("generation-prepare") ? prepared(request) : verified(request);
            records.put(request.get("operationId").getAsString(), v); if (lose) { throw new IOException("private"); }
            return GatewayKeyGenerationProtocol.project(request, bytes(v));
        }
    }
    @Test void metadataIntentIsSyncedBeforeDispatchWithoutPasswordOrEncryptedArchive() throws Exception {
        var p = prepare(); Root caller = new Root(); AtomicInteger boundaries = new AtomicInteger(); Path root = root();
        var journal = new GatewayKeyGenerationJournal(root, point -> { assertTrue(Files.exists(root.resolve(p.get("operationId").getAsString()+".json"))); boundaries.incrementAndGet(); });
        assertEquals("SUCCEEDED", journal.submit(p, USER, request -> { assertEquals(2, boundaries.get()); return caller.call(request); }).state);
        String stored = Files.readString(root.resolve(p.get("operationId").getAsString()+".json"));
        assertFalse(stored.contains(PASSWORD)); assertFalse(stored.contains("encrypted"));
        assertEquals(1, journal.list(USER).size()); assertEquals("UNKNOWN", journal.list(USER).get(0).state);
        assertNull(journal.list(USER).get(0).backupJson); assertEquals(0, journal.list("another").size());
    }
    @Test void lostResponseReopenedJournalAndAbsentRootNeverDispatchAgain() throws Exception {
        var p = prepare(); Root caller = new Root(); caller.lose = true; var journal = new GatewayKeyGenerationJournal(root());
        assertEquals("UNKNOWN", journal.submit(p, USER, caller).state); caller.lose = false;
        assertEquals("SUCCEEDED", new GatewayKeyGenerationJournal(root()).submit(p, USER, caller).state);
        caller.absent = true; assertEquals("UNKNOWN", journal.submit(p, USER, caller).state); assertEquals(1, caller.writes.get());
        assertThrows(Exception.class, () -> journal.submit(prepare(), USER, caller)); assertEquals(1, caller.writes.get());
    }
    @Test void crashAtEachDurabilityBoundaryCannotAuthorizeRetry() throws Exception {
        for (String point : new String[] {"intent-forced", "intent-synced"}) {
            Path root = temporary.toRealPath().resolve(point); Root caller = new Root(); var p = prepare();
            var journal = new GatewayKeyGenerationJournal(root, here -> { if (point.equals(here)) { throw new IOException(); } });
            assertThrows(IOException.class, () -> journal.submit(p, USER, caller)); assertEquals(0, caller.writes.get());
            assertEquals("UNKNOWN", new GatewayKeyGenerationJournal(root).submit(p, USER, caller).state); assertEquals(0, caller.writes.get());
        }
    }
    @Test void differentOperatorCannotFetchOrReuseAnOriginalEncryptedBackup() throws Exception {
        var p = prepare(); Root caller = new Root(); var journal = new GatewayKeyGenerationJournal(root()); journal.submit(p, USER, caller);
        int before = caller.reads.get(); assertThrows(Exception.class, () -> journal.original(p.get("operationId").getAsString(), "another", caller));
        assertThrows(Exception.class, () -> journal.submit(p, "another", caller)); assertEquals(before, caller.reads.get()); assertEquals(1, caller.writes.get());
    }
    @Test void verificationAndPlanRequireBothOwnedOriginalResultsAndSameArchive() throws Exception {
        var p = prepare(); var v = verify(p); Root caller = new Root(); var journal = new GatewayKeyGenerationJournal(root());
        journal.submit(p, USER, caller); assertEquals("SUCCEEDED", journal.submit(v, USER, caller).state);
        String id = v.get("operationId").getAsString(); assertEquals("SUCCEEDED", journal.submit(v, USER, caller).state); assertEquals(2, caller.writes.get());
        assertEquals("PUBLICATION_PLAN", journal.plan(p.get("operationId").getAsString(), id, RING, USER, caller).state);
        assertThrows(Exception.class, () -> journal.submit(verify(p), USER, caller)); assertEquals(2, caller.writes.get());
        caller.records.get(id).addProperty("backupSha256", OLD);
        assertThrows(Exception.class, () -> journal.plan(p.get("operationId").getAsString(), id, RING, USER, caller));
        String stored = Files.readString(root().resolve(id+".json")); assertFalse(stored.contains(PASSWORD)); assertFalse(stored.contains("encrypted"));
    }
    @Test void wrongUploadIsRejectedBeforeCreatingAnIntentOrForwardingToRoot() throws Exception {
        var p = prepare(); var v = verify(p); Root caller = new Root(); var journal = new GatewayKeyGenerationJournal(root()); journal.submit(p, USER, caller);
        v.getAsJsonObject("backup").addProperty("encrypted", "YW5vdGhlcg==");
        assertThrows(Exception.class, () -> journal.submit(v, USER, caller)); assertEquals(1, caller.writes.get());
        assertFalse(Files.exists(root().resolve(v.get("operationId").getAsString()+".json")));
    }
    @Test void tornUnsafeOrHardLinkedIntentCannotBecomeRetryPermission() throws Exception {
        var p = prepare(); Root caller = new Root(); var journal = new GatewayKeyGenerationJournal(root()); journal.submit(p, USER, caller);
        Path file = root().resolve(p.get("operationId").getAsString()+".json"); Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(Exception.class, () -> journal.submit(p, USER, caller)); Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        Path link = temporary.resolve("other-link"); Files.createLink(link, file); assertThrows(Exception.class, () -> journal.submit(p, USER, caller)); Files.delete(link);
        Files.writeString(file, "{"); assertThrows(Exception.class, () -> journal.submit(p, USER, caller)); assertEquals(1, caller.writes.get());
    }
    @Test void concurrentServletInstancesCannotSendTwice() throws Exception {
        var p = prepare(); Root caller = new Root(); Path root = root(); CountDownLatch admitted = new CountDownLatch(1), done = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> running = executor.submit(() -> new GatewayKeyGenerationJournal(root).submit(p, USER, request -> {
                admitted.countDown(); assertTrue(done.await(3, TimeUnit.SECONDS)); return caller.call(request);
            }));
            assertTrue(admitted.await(3, TimeUnit.SECONDS)); assertThrows(IOException.class, () -> new GatewayKeyGenerationJournal(root).submit(p, USER, caller));
            done.countDown(); running.get(3, TimeUnit.SECONDS); assertEquals(1, caller.writes.get());
        } finally { done.countDown(); executor.shutdownNow(); }
    }
}
