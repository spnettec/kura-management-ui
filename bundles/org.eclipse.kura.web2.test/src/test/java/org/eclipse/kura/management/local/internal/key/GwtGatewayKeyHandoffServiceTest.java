/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import org.eclipse.kura.management.local.*;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.server.GwtGatewayKeyHandoffServiceImpl;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GwtGatewayKeyHandoffServiceTest {
    @TempDir Path temporary;
    private static org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest rpcInput() {
        var source = GatewayKeyHandoffProtocolTest.input();
        var result = new org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest();
        result.handoffId = source.handoffId;
        result.preparationId = source.preparationId;
        result.verificationId = source.verificationId;
        result.publicationId = source.publicationId;
        result.startOperationId = source.startOperationId;
        result.ringSha256 = source.ringSha256;
        result.cohortSha256 = source.cohortSha256;
        return result;
    }
    class Servlet extends GwtGatewayKeyHandoffServiceImpl {
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyHandoffServiceImpl local = new GatewayKeyHandoffServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override protected GatewayKeySenderAdmission senderAdmission(Path directory) {
                return GatewayKeySenderAdmissionTest.model(directory);
            }
            @Override protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
                return GatewayKeySenderNamespaceTest.rooted(directory,request,action);
            }
            @Override protected Path dataDirectory() throws Exception { return temporary.toRealPath(); }
            @Override protected GatewayKeyHandoffJournal journal(Path directory) throws Exception { journals.incrementAndGet(); return new GatewayKeyHandoffJournal(temporary.toRealPath().resolve("gateway-key-handoffs")); }
            @Override protected GatewayKeyHandoff call(JsonObject request) throws Exception {
                clients.incrementAndGet(); GatewayKeyHandoffProtocol.validate(request);
                if (request.get("action").getAsString().equals("generation-handoff-create")) {
                    writes.incrementAndGet(); issued = request.deepCopy(); if (lose) { throw new Exception("private"); }
                }
                if (absent) { return GatewayKeyHandoffProtocol.unknown(request.get("handoffId").getAsString(), null); }
                return GatewayKeyHandoffProtocolTest.reply(issued, request);
            }
        };

        boolean token = true, admin = true, secure = true, lose, absent;
        @Override protected boolean isSecureChannel() { return secure; }
        String user = GatewayKeyHandoffProtocolTest.USER;
        JsonObject issued;
        AtomicInteger clients = new AtomicInteger(), journals = new AtomicInteger(), writes = new AtomicInteger(), roles = new AtomicInteger(), operators = new AtomicInteger();
        @Override public void checkXSRFToken(GwtXSRFToken ignored) throws GwtKuraException {
            if (!token) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { roles.incrementAndGet(); if (!admin) { throw new SecurityException(); } }
        @Override protected String operator() { operators.incrementAndGet(); return user; }
    }
    @Test void everyRpcChecksXsrfThenAdminBeforeClientJournalOrSessionOperator() throws Exception {
        var input = rpcInput();
        for (int operation = 0; operation < 4; operation++) {
            final int selected = operation;
            for (boolean denyToken : new boolean[] {true, false}) {
                Servlet servlet = new Servlet(); servlet.token = !denyToken; servlet.admin = denyToken;
                assertThrows(Exception.class, () -> {
                    switch (selected) {
                        case 0: servlet.createHandoff(null, input); break;
                        case 1: servlet.getHandoff(null, input.handoffId); break;
                        case 2: servlet.getHandoffToken(null, input.handoffId); break;
                        default: servlet.listHandoffs(null); break;
                    }
                });
                assertEquals(0, servlet.clients.get()); assertEquals(0, servlet.journals.get()); assertEquals(0, servlet.operators.get());
                assertEquals(denyToken ? 0 : 1, servlet.roles.get());
            }
        }
        assertArrayEquals(new String[] {KuraPermission.ADMIN}, GwtGatewayKeyHandoffService.class.getAnnotation(RequiredPermissions.class).value());
    }
    @Test void plainHttpCannotReadOrIssueAnyHandoffBeforeJournalClientOrOperatorAccess() throws Exception {
        var input = rpcInput();
        for (int operation = 0; operation < 4; operation++) {
            final int selected = operation; Servlet servlet = new Servlet();
            servlet.secure = false;
            assertThrows(GwtKuraException.class, () -> {
                switch (selected) {
                    case 0: servlet.createHandoff(null, input); break;
                    case 1: servlet.getHandoff(null, input.handoffId); break;
                    case 2: servlet.getHandoffToken(null, input.handoffId); break;
                    default: servlet.listHandoffs(null); break;
                }
            });
            assertEquals(0, servlet.clients.get()); assertEquals(0, servlet.journals.get()); assertEquals(0, servlet.operators.get());
        }
    }
    @Test void invalidIdentitiesAndMalformedRequestsNeverAccessJournalOrRoot() throws Exception {
        Servlet servlet = new Servlet(); var input = rpcInput(); input.publicationId = input.startOperationId;
        assertThrows(GwtKuraException.class, () -> servlet.createHandoff(null, input));
        assertThrows(GwtKuraException.class, () -> servlet.createHandoff(null, null));
        assertThrows(GwtKuraException.class, () -> servlet.getHandoff(null, "../id"));
        assertThrows(GwtKuraException.class, () -> servlet.getHandoffToken(null, "../id"));
        assertEquals(0, servlet.journals.get()); assertEquals(0, servlet.clients.get());
    }
    @Test void authenticatedOperatorAndOriginalIdsRemainBoundAcrossLostResponses() throws Exception {
        Servlet servlet = new Servlet(); servlet.lose = true; var input = rpcInput();
        assertEquals("UNKNOWN", servlet.createHandoff(null, input).state);
        assertEquals(GatewayKeyHandoffProtocolTest.USER, servlet.issued.get("operator").getAsString());
        assertEquals("GRANT_RECORDED", servlet.getHandoff(null, input.handoffId).state);
        assertNull(servlet.createHandoff(null, input).token);
        assertNotNull(servlet.getHandoffToken(null, input.handoffId).token);
        servlet.absent = true;
        assertEquals("UNKNOWN", servlet.createHandoff(null, input).state); assertEquals(1, servlet.writes.get());
        servlet.user = "another-admin"; int before = servlet.clients.get();
        assertNull(servlet.getHandoffToken(null, input.handoffId).token); assertEquals(before, servlet.clients.get());
        assertEquals("UNKNOWN", servlet.createHandoff(null, input).state); assertEquals(before, servlet.clients.get());
        assertEquals(1, servlet.listHandoffs(null).size()); assertEquals(before, servlet.clients.get());
    }
}
