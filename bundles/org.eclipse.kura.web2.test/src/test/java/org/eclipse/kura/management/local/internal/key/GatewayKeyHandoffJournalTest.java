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
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayKeyHandoffJournalTest {
    @TempDir Path temporary;
    Path root() throws Exception { return temporary.toRealPath().resolve("handoffs"); }
    static class Root implements GatewayKeyHandoffJournal.Caller {
        final JsonObject intent;
        final AtomicInteger creates = new AtomicInteger(), reads = new AtomicInteger();
        boolean lose, absent, foreign;
        Root(JsonObject intent) { this.intent = intent; }
        @Override public org.eclipse.kura.management.local.GatewayKeyHandoff call(JsonObject request) throws Exception {
            if (request.get("action").getAsString().equals("generation-handoff-create")) {
                creates.incrementAndGet(); if (lose) { throw new IOException("private"); }
            } else { reads.incrementAndGet(); }
            if (absent) { return GatewayKeyHandoffProtocol.unknown(intent.get("handoffId").getAsString(), null); }
            JsonObject value = intent.deepCopy(); if (foreign) { value.addProperty("operator", "another-admin"); }
            return GatewayKeyHandoffProtocolTest.reply(value, request);
        }
    }
    static Map<String, String> files(Path root) throws Exception {
        Map<String, String> result = new HashMap<>();
        try (var paths = Files.list(root)) { for (Path path : paths.toList()) { result.put(path.getFileName().toString(), Files.readString(path)); } }
        return result;
    }
    @Test void intentIsDurableBeforeDispatchAndNeitherListNorOriginalReadPersistsBearer() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent); Path root = root();
        var journal = new GatewayKeyHandoffJournal(root, point -> {
            assertEquals(intent, GatewayKeyHandoffProtocol.strict(Files.readAllBytes(root.resolve(intent.get("handoffId").getAsString()+".json"))));
        });
        var issued = journal.submit(intent, caller); assertNotNull(issued.token);
        var before = files(root); var listed = journal.list();
        assertEquals(1, listed.size()); assertEquals("UNKNOWN", listed.get(0).state); assertNull(listed.get(0).token);
        assertNull(journal.original(issued.handoffId, caller).token);
        assertEquals(issued.token, journal.token(issued.handoffId, GatewayKeyHandoffProtocolTest.USER, caller).token);
        assertEquals(before, files(root)); assertTrue(before.values().stream().noneMatch(value -> value.contains("KURA-HANDOFF-1")));
        assertEquals(1, caller.creates.get());
    }
    @Test void lostResponseAndNewJournalInstanceOnlyReadOriginalEvenWhenRootRecordIsAbsent() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent); caller.lose = true;
        var journal = new GatewayKeyHandoffJournal(root());
        assertEquals("UNKNOWN", journal.submit(intent, caller).state); var before = files(root());
        assertEquals("GRANT_RECORDED", new GatewayKeyHandoffJournal(root()).submit(intent, caller).state);
        caller.absent = true;
        assertEquals("UNKNOWN", new GatewayKeyHandoffJournal(root()).submit(intent, caller).state);
        assertEquals("UNKNOWN", journal.original(intent.get("handoffId").getAsString(), caller).state);
        assertEquals(1, caller.creates.get()); assertEquals(3, caller.reads.get()); assertEquals(before, files(root()));
    }
    @Test void crashesAtEitherIntentDurabilityBoundaryNeverSendOrBecomeRetryPermission() throws Exception {
        for (String boundary : new String[] {"intent-forced", "intent-synced"}) {
            Path directory = temporary.toRealPath().resolve(boundary); var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent);
            var journal = new GatewayKeyHandoffJournal(directory, point -> { if (point.equals(boundary)) { throw new IOException(); } });
            assertThrows(IOException.class, () -> journal.submit(intent, caller)); assertEquals(0, caller.creates.get());
            caller.absent = true;
            assertEquals("UNKNOWN", new GatewayKeyHandoffJournal(directory).submit(intent, caller).state);
            assertEquals(0, caller.creates.get()); assertEquals(1, caller.reads.get());
        }
    }
    @Test void changingIdsOrOperatorCannotBypassPriorPreparationOrFixedOperationIntent() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent); caller.lose = true;
        var journal = new GatewayKeyHandoffJournal(root()); journal.submit(intent, caller); var before = files(root());
        JsonObject changed = intent.deepCopy(); changed.addProperty("operator", "another-admin");
        assertThrows(Exception.class, () -> journal.submit(changed, caller));
        for (String field : new String[] {"preparationId", "publicationId", "startOperationId"}) {
            JsonObject next = GatewayKeyHandoffProtocolTest.intent(); next.add(field, intent.get(field));
            assertThrows(Exception.class, () -> journal.submit(next, caller));
        }
        JsonObject next = GatewayKeyHandoffProtocolTest.intent(); next.add("publicationId", intent.get("startOperationId"));
        assertThrows(Exception.class, () -> journal.submit(next, caller));
        assertThrows(Exception.class, () -> journal.token(intent.get("handoffId").getAsString(), "another-admin", caller));
        assertEquals(1, caller.creates.get()); assertEquals(1, caller.reads.get()); assertEquals(before, files(root()));
    }
    @Test void corruptUnsafeOrForeignOriginalNeverBecomesAValidAuthorization() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent); var journal = new GatewayKeyHandoffJournal(root());
        journal.submit(intent, caller); caller.foreign = true;
        var mismatch = journal.original(intent.get("handoffId").getAsString(), caller);
        assertEquals("UNKNOWN", mismatch.state); assertNull(mismatch.token);
        Path file = root().resolve(intent.get("handoffId").getAsString()+".json");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(Exception.class, () -> journal.submit(intent, caller));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")); Files.writeString(file, "{");
        assertThrows(Exception.class, () -> journal.submit(intent, caller)); assertEquals(1, caller.creates.get());
    }
    @Test void concurrentDuplicateFailsBusyWithoutASecondSend() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent);
        CountDownLatch admitted = new CountDownLatch(1), finish = new CountDownLatch(1); ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> running = executor.submit(() -> new GatewayKeyHandoffJournal(root()).submit(intent, request -> {
                admitted.countDown(); assertTrue(finish.await(3, TimeUnit.SECONDS)); return caller.call(request);
            }));
            assertTrue(admitted.await(3, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> new GatewayKeyHandoffJournal(root()).submit(intent, caller));
            finish.countDown(); running.get(3, TimeUnit.SECONDS); assertEquals(1, caller.creates.get());
        } finally { finish.countDown(); executor.shutdownNow(); }
    }
    @Test void unknownGrantCannotBeBypassedWithNewPreparationAndOperationIds() throws Exception {
        var intent = GatewayKeyHandoffProtocolTest.intent(); Root caller = new Root(intent); caller.lose = true; caller.absent = true;
        var journal = new GatewayKeyHandoffJournal(root()); assertEquals("UNKNOWN",journal.submit(intent,caller).state);
        var before = files(root());
        assertThrows(IOException.class,() -> journal.submit(GatewayKeyHandoffProtocolTest.intent(),caller));
        assertEquals(1,caller.creates.get()); assertEquals(before,files(root()));
    }
    @Test void onlyPositiveUnusedRevocationAllowsReissueAndRetainsEveryOriginalIntent() throws Exception {
        JsonObject first=GatewayKeyHandoffProtocolTest.intent();Root original=new Root(first);
        var journal=new GatewayKeyHandoffJournal(root());journal.submit(first,original);var before=files(root());
        JsonObject next=first.deepCopy();
        for(String key:new String[]{"handoffId","publicationId","startOperationId"})next.addProperty(key,GatewayKeyHandoffProtocolTest.id());
        Root replacement=new Root(next);
        GatewayKeyHandoffJournal.Caller revoked=request->{
            if("generation-handoff-create".equals(request.get("action").getAsString()))return replacement.call(request);
            JsonObject value=GatewayKeyHandoffProtocolTest.grant(first,false);value.addProperty("state","GRANT_REVOKED");value.addProperty("mutationWindowOpen",false);
            return GatewayKeyHandoffProtocol.project(request,GatewayKeyHandoffProtocolTest.bytes(value));
        };
        assertThrows(IOException.class,()->journal.submit(next,original));assertEquals(1,original.creates.get());
        assertEquals("GRANT_RECORDED",journal.submit(next,revoked).state);assertEquals(1,replacement.creates.get());
        for(var item:before.entrySet())assertEquals(item.getValue(),files(root()).get(item.getKey()));
        assertEquals(first.get("preparationId"),next.get("preparationId"));assertEquals(first.get("verificationId"),next.get("verificationId"));
        assertEquals(2,journal.list().size());
    }
}
