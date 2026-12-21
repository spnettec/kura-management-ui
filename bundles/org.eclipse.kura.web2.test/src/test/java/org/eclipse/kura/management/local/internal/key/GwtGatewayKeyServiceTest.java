/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import org.eclipse.kura.management.local.*;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.server.GwtGatewayKeyServiceImpl;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GwtGatewayKeyServiceTest {
    @TempDir Path temporary;
    class Servlet extends GwtGatewayKeyServiceImpl {
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyServiceImpl local = new GatewayKeyServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override protected GatewayKeySenderAdmission senderAdmission(Path directory) {
                return GatewayKeySenderAdmissionTest.model(directory);
            }
            @Override protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
                return GatewayKeySenderNamespaceTest.rooted(directory,request,action);
            }
            @Override protected Path dataDirectory() throws Exception { return temporary.toRealPath(); }
            @Override protected GatewayKeyJournal journal(Path directory) throws Exception { journals.incrementAndGet(); return new GatewayKeyJournal(temporary.toRealPath().resolve("gateway-key-operations")); }
            @Override protected GatewayKeyResult call(JsonObject request) throws Exception {
                clients.incrementAndGet(); GatewayKeyProtocol.validateRequest(request); String action = request.get("action").getAsString();
                if (action.equals("status")) {
                    return GatewayKeyProtocol.project(request, "{\"schema\":1,\"keyReady\":true,\"keySha256\":\"" + GatewayKeyProtocolTest.HASH + "\",\"legacyKey\":true,\"agentRequired\":false}");
                }
                String id = request.get("operationId").getAsString();
                if (action.equals("operation-read")) { return root.containsKey(id) ? root.get(id) : GatewayKeyJournalTest.absent(id); }
                writes.incrementAndGet(); var result = GatewayKeyJournalTest.success(id); root.put(id, result);
                if (loseResponse) { throw new Exception("private traceback"); }
                return result;
            }
            @Override protected GatewayKeyWorkflowAdmission admission(Path directory) throws Exception {
                if (generation == null) { return super.admission(directory); }
                return new GatewayKeyWorkflowAdmission(directory,id->call(GatewayKeyProtocolTest.original(id)),generation,r->null);
            }
        };

        GatewayKeyGenerationJournalTest.Root generation;
        boolean token = true, admin = true, secure = true, loseResponse;
        @Override protected boolean isSecureChannel() { return secure; }
        AtomicInteger clients = new AtomicInteger(), journals = new AtomicInteger(), writes = new AtomicInteger(), roles = new AtomicInteger();
        Map<String, GatewayKeyResult> root = new HashMap<>();
        @Override public void checkXSRFToken(GwtXSRFToken ignored) throws GwtKuraException {
            if (!token) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { roles.incrementAndGet(); if (!admin) { throw new SecurityException(); } }
        @Override protected String operator() { return "authenticated-admin"; }
    }
    @Test void everyRpcChecksXsrfAndAdminBeforeJournalClientOrOperatorAccess() throws Exception {
        String id = GatewayKeyProtocolTest.id(); String backup = GatewayKeyProtocolTest.backup(id).toString();
        for (int operation = 0; operation < 12; operation++) {
            final int selected = operation;
            for (boolean denyToken : new boolean[] {true, false}) {
                Servlet servlet = new Servlet(); servlet.token = !denyToken; servlet.admin = denyToken;
                assertThrows(Exception.class, () -> {
                    switch (selected) {
                        case 0: servlet.getStatus(null); break;
                        case 1: servlet.inspectBackup(null, backup, GatewayKeyProtocolTest.PASSWORD); break;
                        case 2: servlet.createBackup(null, id, GatewayKeyProtocolTest.PASSWORD); break;
                        case 3: servlet.restoreBackup(null, id, backup, GatewayKeyProtocolTest.PASSWORD, GatewayKeyProtocolTest.HASH); break;
                        case 4: servlet.getOperation(null, id); break;
                        case 5: servlet.listOperations(null); break;
                        case 6: servlet.listAdmissions(null); break;
                        case 7: servlet.closeAdmission(null,"LEGACY",id); break;
                        case 8: servlet.listArchives(null,""); break;
                        case 9: servlet.getArchive(null,"LEGACY",id); break;
                        case 10: servlet.archiveRecord(null,"LEGACY",id,GatewayKeyProtocolTest.HASH,false); break;
                        default: servlet.archiveRecord(null,"LEGACY",id,GatewayKeyProtocolTest.HASH,true); break;
                    }
                });
                assertEquals(0, servlet.clients.get()); assertEquals(0, servlet.journals.get());
                assertEquals(denyToken ? 0 : 1, servlet.roles.get());
            }
        }
        assertArrayEquals(new String[] {KuraPermission.ADMIN}, GwtGatewayKeyService.class.getAnnotation(RequiredPermissions.class).value());
    }
    @Test void ordinaryStatusNeedsNeitherJournalNorAgent() throws Exception {
        Servlet servlet = new Servlet(); assertEquals("STATUS", servlet.getStatus(null).state);
        assertEquals(1, servlet.clients.get()); assertEquals(0, servlet.journals.get());
    }
    @Test void plainHttpCannotReadOrWriteAnyKeyRpcBeforeJournalOrRootAccess() throws Exception {
        String id = GatewayKeyProtocolTest.id(), backup = GatewayKeyProtocolTest.backup(id).toString();
        for (int operation = 0; operation < 12; operation++) {
            final int selected = operation; Servlet servlet = new Servlet(); servlet.secure = false;
            assertThrows(GwtKuraException.class,() -> {
                switch (selected) {
                    case 0: servlet.getStatus(null); break;
                    case 1: servlet.inspectBackup(null,backup,GatewayKeyProtocolTest.PASSWORD); break;
                    case 2: servlet.createBackup(null,id,GatewayKeyProtocolTest.PASSWORD); break;
                    case 3: servlet.restoreBackup(null,id,backup,GatewayKeyProtocolTest.PASSWORD,GatewayKeyProtocolTest.HASH); break;
                    case 4: servlet.getOperation(null,id); break;
                    case 5: servlet.listOperations(null); break;
                    case 6: servlet.listAdmissions(null); break;
                    case 7: servlet.closeAdmission(null,"LEGACY",id); break;
                    case 8: servlet.listArchives(null,""); break;
                    case 9: servlet.getArchive(null,"LEGACY",id); break;
                    case 10: servlet.archiveRecord(null,"LEGACY",id,GatewayKeyProtocolTest.HASH,false); break;
                    default: servlet.archiveRecord(null,"LEGACY",id,GatewayKeyProtocolTest.HASH,true); break;
                }
            });
            assertEquals(0,servlet.clients.get()); assertEquals(0,servlet.journals.get());
            assertFalse(java.nio.file.Files.exists(temporary.resolve(".gateway-key-admission.lock")));
        }
    }
    @Test void invalidInputsNeverReachTheJournalOrClient() throws Exception {
        Servlet servlet = new Servlet(); String id = GatewayKeyProtocolTest.id();
        assertThrows(GwtKuraException.class, () -> servlet.createBackup(null, "../key", GatewayKeyProtocolTest.PASSWORD));
        assertThrows(GwtKuraException.class, () -> servlet.createBackup(null, id, "short"));
        assertThrows(GwtKuraException.class, () -> servlet.inspectBackup(null, "{}{}", GatewayKeyProtocolTest.PASSWORD));
        assertThrows(GwtKuraException.class, () -> servlet.restoreBackup(null, id, "{}", GatewayKeyProtocolTest.PASSWORD, "bad"));
        assertThrows(GwtKuraException.class, () -> servlet.closeAdmission(null,"../kind",id));
        assertThrows(GwtKuraException.class, () -> servlet.closeAdmission(null,"LEGACY","../key"));
        assertThrows(GwtKuraException.class, () -> servlet.listArchives(null,"../../"));
        assertThrows(GwtKuraException.class, () -> servlet.getArchive(null,"../kind",id));
        assertThrows(GwtKuraException.class, () -> servlet.getArchive(null,"LEGACY","../key"));
        assertThrows(GwtKuraException.class, () -> servlet.archiveRecord(null,"LEGACY",id,"bad",false));
        assertEquals(0, servlet.clients.get()); assertEquals(0, servlet.journals.get());
    }
    @Test void lostWriteResponseUsesOriginalReadAndDuplicateNeverWritesAgain() throws Exception {
        Servlet servlet = new Servlet(); servlet.loseResponse = true; String id = GatewayKeyProtocolTest.id();
        assertEquals("UNKNOWN", servlet.createBackup(null, id, GatewayKeyProtocolTest.PASSWORD).state);
        Map<String, String> before = GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations"));
        assertEquals("SUCCEEDED", servlet.getOperation(null, id).state);
        assertEquals("SUCCEEDED", servlet.createBackup(null, id, "different-but-valid-passphrase").state);
        assertEquals(1, servlet.writes.get()); assertEquals(before, GatewayKeyJournalTest.files(temporary.resolve("gateway-key-operations")));
    }
    @Test void sameSenderBlockedBeforeDispatchKeepsItsDurableLocalRejection() throws Exception {
        Servlet servlet = new Servlet(); servlet.loseResponse = true; String first = GatewayKeyProtocolTest.id();
        assertEquals("UNKNOWN",servlet.createBackup(null,first,GatewayKeyProtocolTest.PASSWORD).state); servlet.root.clear();
        String second = GatewayKeyProtocolTest.id(); var blocked = servlet.createBackup(null,second,GatewayKeyProtocolTest.PASSWORD);
        assertEquals("REJECTED",blocked.state); assertEquals("SERVER_PREFLIGHT",blocked.resultSource); assertEquals(first,blocked.blockingOperationId);
        assertEquals("REJECTED",servlet.getOperation(null,second).state); assertEquals(1,servlet.writes.get());
    }
    @Test void crossSenderDenialCanBeReadAndListedButNeverReachesTheLegacyWriter() throws Exception {
        var generation=new GatewayKeyGenerationJournalTest.Root();generation.lose=true;generation.absent=true;
        new GatewayKeyGenerationJournal(temporary.resolve("gateway-key-generations")).submit(GatewayKeyGenerationProtocolTest.prepare(),"other-admin",generation);
        Servlet servlet = new Servlet(); servlet.generation = generation;
        String id=GatewayKeyProtocolTest.id();var result=servlet.createBackup(null,id,GatewayKeyProtocolTest.PASSWORD);
        assertEquals("NOT_DISPATCHED",result.state);assertEquals("SERVER_NO_DISPATCH",result.resultSource);assertEquals(0,servlet.journals.get());
        assertEquals("NOT_DISPATCHED",servlet.getOperation(null,id).state);assertEquals("NOT_DISPATCHED",servlet.createBackup(null,id,GatewayKeyProtocolTest.PASSWORD).state);
        assertEquals("NOT_DISPATCHED",servlet.listOperations(null).stream().filter(row->id.equals(row.operationId)).findFirst().orElseThrow().state);
        assertEquals(0,servlet.writes.get());
    }
}
