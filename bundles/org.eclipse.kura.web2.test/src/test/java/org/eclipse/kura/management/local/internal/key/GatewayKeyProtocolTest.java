/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.internal.key.GatewayKeyInputs;
import org.junit.jupiter.api.Test;

class GatewayKeyProtocolTest {
    static final String PASSWORD = "local-test-secret-only";
    static final String HASH = "a".repeat(64);
    static String id() { return UUID.randomUUID().toString(); }
    static JsonObject backup(String id) {
        JsonObject value = new JsonObject(); value.addProperty("format", GatewayKeyProtocol.FORMAT);
        value.addProperty("operationId", id); value.addProperty("encrypted", "YWJjZA=="); return value;
    }
    static JsonObject create(String id) {
        JsonObject value = GatewayKeyProtocol.request("backup-create"); value.addProperty("operationId", id);
        value.addProperty("passphrase", PASSWORD); return value;
    }
    static JsonObject original(String id) {
        JsonObject value = GatewayKeyProtocol.request("operation-read"); value.addProperty("operationId", id); return value;
    }
    static JsonObject success(String id) {
        JsonObject value = new JsonObject(); value.addProperty("schema", 1); value.addProperty("state", "SUCCEEDED");
        value.addProperty("operationId", id); value.addProperty("action", "backup-create"); value.add("backup", backup(id)); return value;
    }

    @Test void passwordLimitsUseCodePointsAndUtf8RatherThanUtf16() {
        assertTrue(GatewayKeyInputs.password("a".repeat(12))); assertTrue(GatewayKeyInputs.password("a".repeat(256)));
        assertFalse(GatewayKeyInputs.password("a".repeat(11))); assertFalse(GatewayKeyInputs.password("a".repeat(257)));
        assertTrue(GatewayKeyInputs.password("\ud83d\udd11".repeat(256)));
        assertFalse(GatewayKeyInputs.password("\ud83d\udd11".repeat(257)));
        assertFalse(GatewayKeyInputs.password("a".repeat(12) + '\ud800'));
        assertFalse(GatewayKeyInputs.password("a".repeat(12) + '\udc00'));
        assertFalse(GatewayKeyInputs.password("a".repeat(12) + '\0'));
    }
    @Test void requestsAcceptOnlyFixedOperationsAndExactFields() throws Exception {
        GatewayKeyProtocol.validateRequest(GatewayKeyProtocol.request("status"));
        JsonObject request = create(id()); GatewayKeyProtocol.validateRequest(request);
        request.addProperty("path", "/tmp/key"); assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(request));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(GatewayKeyProtocol.request("generate")));
        request.remove("path"); request.addProperty("operationId", "../key");
        assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(request));
    }
    @Test void encryptedUploadsRejectDuplicateKeysArraysTrailingJsonAndNoncanonicalBase64() throws Exception {
        String raw = backup(id()).toString(); assertEquals(raw, GatewayKeyProtocol.backup(raw).toString());
        for (String malformed : new String[] {raw + "{}", raw.replace("{", "{\"format\":\"x\","),
                raw.replace("YWJjZA==", "YWJjZA"), raw.replace("YWJjZA==", "YWJjZB=="), "[]", "{\"a\":null}",
                "{\"a\":[]}", "{\"a\":1e0}", raw.replace("}", ",\"key\":\"secret\"}")}) {
            assertThrows(Exception.class, () -> GatewayKeyProtocol.backup(malformed));
        }
        assertThrows(Exception.class, () -> GatewayKeyProtocol.backup(" ".repeat(GatewayKeyProtocol.MAX_BACKUP + 1)));
    }
    @Test void statusIsPublicMetadataAndCannotClaimAnAgentDependency() throws Exception {
        JsonObject request = GatewayKeyProtocol.request("status");
        String reply = "{\"schema\":1,\"keyReady\":true,\"keySha256\":\"" + HASH + "\",\"legacyKey\":true,\"agentRequired\":false}";
        var result = GatewayKeyProtocol.project(request, reply);
        assertEquals("STATUS", result.state); assertTrue(result.legacyKey); assertTrue(result.keyReady); assertEquals(HASH, result.keySha256);
        assertNull(result.backupJson); assertNull(result.operationId);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace("\"agentRequired\":false", "\"agentRequired\":true")));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace("\"schema\":1", "\"schema\":\"1\"")));
    }
    @Test void createAndOriginalReadBindBothOuterAndInnerOperationIds() throws Exception {
        String id = id(); JsonObject reply = success(id);
        var result = GatewayKeyProtocol.project(create(id), reply.toString());
        assertEquals("SUCCEEDED", result.state); assertEquals("ROOT_ORIGINAL", result.resultSource);
        assertEquals(backup(id).toString(), result.backupJson); assertNull(result.keySha256);
        assertEquals(result.backupJson, GatewayKeyProtocol.project(original(id), reply.toString()).backupJson);
        reply.getAsJsonObject("backup").addProperty("operationId", id());
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(create(id), reply.toString()));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(original(id()), success(id).toString()));
    }
    @Test void readAbsenceAndEveryWriteErrorRemainUnknown() throws Exception {
        String id = id();
        for (String reason : GatewayKeyProtocol.ERRORS) {
            var result = GatewayKeyProtocol.project(create(id), "{\"schema\":1,\"error\":\"" + reason + "\"}");
            assertEquals("UNKNOWN", result.state); assertFalse(result.isTerminal()); assertEquals(id, result.operationId);
        }
        var absent = GatewayKeyProtocol.project(original(id), "{\"schema\":1,\"state\":\"NOT_FOUND\"}");
        assertEquals("UNKNOWN", absent.state); assertEquals("NOT_FOUND", absent.error);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(create(id), "{\"schema\":1,\"state\":\"NOT_FOUND\"}"));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(create(id), "{\"schema\":1,\"error\":\"secret traceback\"}"));
    }
    @Test void restoreSuccessRequiresMatchingHashAndPreservedReceipt() throws Exception {
        String id = id(); JsonObject request = GatewayKeyProtocol.request("restore");
        request.addProperty("operationId", id); request.addProperty("passphrase", PASSWORD);
        request.addProperty("expectedKeySha256", HASH); request.add("backup", backup(id()));
        String reply = "{\"schema\":1,\"operationId\":\"" + id + "\",\"state\":\"SUCCEEDED\",\"action\":\"restore\",\"keySha256\":\""
                + HASH + "\",\"keyChanged\":false,\"existingReceiptPreserved\":true}";
        var result = GatewayKeyProtocol.project(request, reply); assertEquals("SUCCEEDED", result.state); assertFalse(result.keyChanged);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace(HASH, "b".repeat(64))));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace("\"existingReceiptPreserved\":true", "\"existingReceiptPreserved\":false")));
    }
    @Test void inspectBindsUploadedBackupAndRefusesContradictoryEligibility() throws Exception {
        String id = id(); JsonObject request = GatewayKeyProtocol.request("backup-inspect");
        request.add("backup", backup(id)); request.addProperty("passphrase", PASSWORD);
        String reply = "{\"schema\":1,\"backupOperationId\":\"" + id + "\",\"keySha256\":\"" + HASH
                + "\",\"createdAt\":\"2026-11-15T10:20:30.123+00:00\",\"sameDeviceKey\":true,\"keyReady\":true,\"restoreAllowed\":true}";
        assertTrue(GatewayKeyProtocol.project(request, reply).restoreAllowed);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace(id, id())));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.project(request, reply.replace("\"sameDeviceKey\":true", "\"sameDeviceKey\":false")));
    }
}
