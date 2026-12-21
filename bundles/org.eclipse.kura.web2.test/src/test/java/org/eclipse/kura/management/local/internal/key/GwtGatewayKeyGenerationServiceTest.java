/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import org.eclipse.kura.management.local.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.eclipse.kura.management.local.internal.key.GatewayKeyGenerationProtocolTest.*;
import java.nio.file.Path;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.server.GwtGatewayKeyHandoffServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GwtGatewayKeyGenerationServiceTest {
    @TempDir Path temporary;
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
            @Override protected GatewayKeyGenerationJournal generationJournal(Path directory) throws Exception {
                journals++; return new GatewayKeyGenerationJournal(temporary.toRealPath().resolve("gateway-key-generations"));
            }
            @Override protected GatewayKeyGeneration callGeneration(JsonObject request) throws Exception {
                calls++; last = request; return root.call(request);
            }
        };

        boolean token = true, admin = true, secure = true;
        int calls, journals, operators;
        String user = USER; JsonObject last;
        final GatewayKeyGenerationJournalTest.Root root = new GatewayKeyGenerationJournalTest.Root();
        @Override public void checkXSRFToken(GwtXSRFToken ignored) throws GwtKuraException {
            if (!token) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { if (!admin) { throw new SecurityException(); } }
        @Override protected boolean isSecureChannel() { return secure; }
        @Override protected String operator() { operators++; return user; }
    }
    @Test void allSixRpcsRequireXsrfAdminAndHttpsBeforeClientJournalOrOperator() throws Exception {
        String id = uuid(), other = uuid();
        for (int rpc = 0; rpc < 6; rpc++) {
            final int selected = rpc;
            for (int failure = 0; failure < 3; failure++) {
                Servlet s = new Servlet(); s.token = failure != 0; s.admin = failure != 1; s.secure = failure != 2;
                assertThrows(Exception.class, () -> {
                    switch (selected) {
                        case 0: s.getGenerationSource(null); break;
                        case 1: s.prepareGeneration(null, id, OLD, null, PASSWORD); break;
                        case 2: s.verifyGenerationBackup(null, other, id, RING, backup(id).toString(), PASSWORD); break;
                        case 3: s.getGenerationOperation(null, id); break;
                        case 4: s.listGenerationOperations(null); break;
                        default: s.getPublicationPlan(null, id, other, RING); break;
                    }
                });
                assertEquals(0, s.calls); assertEquals(0, s.journals); assertEquals(0, s.operators);
            }
        }
    }
    @Test void malformedIdsBackupsSourcesAndPassphrasesNeverAccessRootOrJournal() {
        Servlet s = new Servlet(); String id = uuid();
        assertThrows(GwtKuraException.class, () -> s.prepareGeneration(null, "../key", OLD, null, PASSWORD));
        assertThrows(GwtKuraException.class, () -> s.prepareGeneration(null, id, "bad", null, PASSWORD));
        assertThrows(GwtKuraException.class, () -> s.prepareGeneration(null, id, OLD, null, "short"));
        assertThrows(GwtKuraException.class, () -> s.verifyGenerationBackup(null, uuid(), id, RING, "{}", PASSWORD));
        assertThrows(GwtKuraException.class, () -> s.getPublicationPlan(null, id, id, RING));
        assertEquals(0, s.calls); assertEquals(0, s.journals);
    }
    @Test void actualSenderJournalSurvivesLostRepliesAndWipesTransientRequestFields() throws Exception {
        Servlet s = new Servlet(); String id = uuid(); s.root.lose = true;
        assertEquals("UNKNOWN", s.prepareGeneration(null, id, OLD, null, PASSWORD).state);
        assertFalse(s.last.has("passphrase")); assertFalse(s.last.has("backup"));
        s.root.lose = false;
        var original = s.getGenerationOperation(null, id); assertEquals("SUCCEEDED", original.state); assertNotNull(original.backupJson);
        assertEquals("SUCCEEDED", s.prepareGeneration(null, id, OLD, null, PASSWORD).state); assertEquals(1, s.root.writes.get());
        s.root.absent = true; assertEquals("UNKNOWN", s.prepareGeneration(null, id, OLD, null, PASSWORD).state); assertEquals(1, s.root.writes.get());
        assertEquals(1, s.listGenerationOperations(null).size()); assertNull(s.listGenerationOperations(null).get(0).backupJson);
        s.user = "another-admin"; int before = s.calls;
        assertEquals("UNKNOWN", s.getGenerationOperation(null, id).state); assertEquals(before, s.calls);
        assertEquals(0, s.listGenerationOperations(null).size());
    }
    @Test void ownedPrepareUploadVerificationAndReadOnlyPlanUseTheSameFixedIds() throws Exception {
        Servlet s = new Servlet(); String p = uuid(), v = uuid();
        var prepared = s.prepareGeneration(null, p, OLD, null, PASSWORD);
        var verified = s.verifyGenerationBackup(null, v, p, prepared.ringSha256, prepared.backupJson, PASSWORD);
        assertEquals("SUCCEEDED", verified.state); assertFalse(s.last.has("passphrase")); assertFalse(s.last.has("backup"));
        var plan = s.getPublicationPlan(null, p, v, prepared.ringSha256);
        assertEquals("PUBLICATION_PLAN", plan.state); assertEquals(p, plan.preparationId); assertEquals(v, plan.verificationId);
        assertEquals(2, s.root.writes.get());
    }
}
