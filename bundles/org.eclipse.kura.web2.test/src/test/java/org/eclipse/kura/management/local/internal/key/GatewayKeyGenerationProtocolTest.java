/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

class GatewayKeyGenerationProtocolTest {
    static final String OLD = "1".repeat(64), ACTIVE = "2".repeat(64), RING = "3".repeat(64), COHORT = "4".repeat(64);
    static final String PASSWORD = "correct horse battery fixture", USER = "管理员😀";
    static String uuid() { return UUID.randomUUID().toString(); }
    static JsonObject prepare() {
        JsonObject r = GatewayKeyProtocol.request("generation-prepare"); r.addProperty("operationId", uuid()); r.addProperty("passphrase", PASSWORD);
        JsonObject source = new JsonObject(); source.addProperty("keySha256", OLD); source.add("ringSha256", com.google.gson.JsonNull.INSTANCE);
        r.add("expectedSource", source); return r;
    }
    static JsonObject backup(String id) {
        JsonObject b = new JsonObject(); b.addProperty("format", GatewayKeyGenerationProtocol.FORMAT);
        b.addProperty("operationId", id); b.addProperty("encrypted", "ZmFrZS1lbmNyeXB0ZWQtZml4dHVyZQ=="); return b;
    }
    static JsonObject prepared(JsonObject r) {
        String id = r.get("operationId").getAsString(); JsonObject v = GatewayKeyProtocol.request("generation-prepare");
        v.addProperty("operationId", id); v.addProperty("state", "SUCCEEDED"); v.add("source", r.get("expectedSource").deepCopy());
        JsonObject g = new JsonObject(); g.addProperty("ringSha256", RING); g.addProperty("activeKeySha256", ACTIVE); g.addProperty("legacyKeySha256", OLD);
        JsonArray ids = new JsonArray(); ids.add(OLD); ids.add(ACTIVE); g.add("keySha256s", ids); v.add("generation", g);
        v.addProperty("historySha256", "5".repeat(64)); v.add("backup", backup(id));
        v.addProperty("published", false); v.addProperty("requiresExplicitCommit", true); return v;
    }
    static JsonObject verify(JsonObject p) {
        JsonObject r = GatewayKeyProtocol.request("generation-backup-verify"); r.addProperty("operationId", uuid());
        r.addProperty("preparationId", p.get("operationId").getAsString()); r.addProperty("expectedRingSha256", RING);
        r.add("backup", backup(p.get("operationId").getAsString())); r.addProperty("passphrase", PASSWORD); return r;
    }
    static JsonObject verified(JsonObject r) throws Exception {
        JsonObject v = GatewayKeyProtocol.request("generation-backup-verify"); v.add("operationId", r.get("operationId"));
        v.addProperty("state", "SUCCEEDED"); v.add("preparationId", r.get("preparationId")); v.add("ringSha256", r.get("expectedRingSha256"));
        v.addProperty("backupSha256", GatewayKeyGenerationProtocol.sha(r.getAsJsonObject("backup")));
        v.addProperty("published", false); v.addProperty("requiresExplicitCommit", true); return v;
    }
    static byte[] bytes(JsonObject v) { return v.toString().getBytes(StandardCharsets.UTF_8); }
    @Test void currentSourceUsesExistingBindingAndVerifiesItsCanonicalDigest() throws Exception {
        JsonObject r = GatewayKeyProtocol.request("core-validation-info"), b = new JsonObject(); b.addProperty("schema", 1);
        b.addProperty("purpose", "yofc-kura-core-credential-validation-v1"); b.addProperty("activeKeySha256", OLD);
        b.add("ringSha256", com.google.gson.JsonNull.INSTANCE); b.addProperty("cohortSha256", COHORT);
        JsonObject v = new JsonObject(); v.addProperty("schema", 1); v.addProperty("state", "CORE_CREDENTIALS_READY");
        assertEquals("ae1bb80f994ee1c33b1c46869603320e6d91f12f515bf9e65fa2a55a3a8f0d72", GatewayKeyGenerationProtocol.sha(b));
        v.add("binding", b); v.addProperty("bindingSha256", GatewayKeyGenerationProtocol.sha(b));
        var result = GatewayKeyGenerationProtocol.project(r, bytes(v));
        assertEquals("SOURCE_RECORDED", result.state); assertEquals(OLD, result.sourceKeySha256); assertNull(result.sourceRingSha256);
        v.addProperty("bindingSha256", OLD); assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
    }
    @Test void generationPreparationReturnsOnlyPublicMetadataAndEncryptedBackup() throws Exception {
        var r = prepare(); var result = GatewayKeyGenerationProtocol.project(r, bytes(prepared(r)));
        assertEquals("SUCCEEDED", result.state); assertEquals("ROOT_ORIGINAL", result.resultSource); assertEquals(2, result.keyCount);
        assertEquals(ACTIVE, result.activeKeySha256); assertEquals(OLD, result.sourceKeySha256);
        assertEquals(GatewayKeyGenerationProtocol.sha(backup(result.operationId)), result.backupSha256);
        assertFalse(result.backupJson.contains(PASSWORD));
    }
    @Test void sourceAndOperationBindingsCannotBeSubstituted() throws Exception {
        var r = prepare(); var v = prepared(r); v.getAsJsonObject("source").addProperty("keySha256", ACTIVE);
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
        var changed = prepared(r); changed.addProperty("operationId", uuid());
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(changed)));
    }
    @Test void generationSetMustBeUniqueBoundedAndRetainTheCurrentKey() throws Exception {
        var r = prepare();
        for (int mode = 0; mode < 4; mode++) {
            var v = prepared(r); var g = v.getAsJsonObject("generation"); var ids = g.getAsJsonArray("keySha256s");
            if (mode == 0) { ids.add(OLD); } else if (mode == 1) { ids.remove(0); }
            else if (mode == 2) { g.addProperty("activeKeySha256", OLD); } else { g.addProperty("legacyKeySha256", COHORT); }
            assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
        }
    }
    @Test void verifyBindsTheOriginalPreparationRingAndCanonicalEncryptedArchive() throws Exception {
        var r = verify(prepare()); var v = verified(r);
        assertEquals("SUCCEEDED", GatewayKeyGenerationProtocol.project(r, bytes(v)).state);
        v.addProperty("backupSha256", OLD); assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
        var wrong = verified(r); wrong.addProperty("preparationId", uuid());
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(wrong)));
    }
    @Test void backupFormatsCannotCrossTheLegacyBoundaryOrSelectAnotherPreparation() throws Exception {
        var p = prepare(); var r = verify(p); GatewayKeyGenerationProtocol.validate(r);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.backup(r.getAsJsonObject("backup").toString()));
        r.getAsJsonObject("backup").addProperty("operationId", uuid()); assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.validate(r));
        var old = backup(uuid()); old.addProperty("format", GatewayKeyProtocol.FORMAT);
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.backup(old.toString()));
    }
    @Test void strictDecoderRejectsDuplicateKeysBrokenUtf8TrailingValuesAndUnboundedData() throws Exception {
        for (byte[] bad : new byte[][] {"{\"schema\":1,\"schema\":1}".getBytes(), "{} {}".getBytes(),
                new byte[] {(byte)0xff}, new byte[65537], "{\"x\":1.0}".getBytes(), "{\"x\":[1,2,3,4,5,6,7,8,9]}".getBytes()}) {
            assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.strict(bad));
        }
    }
    @Test void thisCodecCannotPublishStartRestoreOrExecuteCallerCommands() {
        for (String action : new String[] {"generation-publish", "generation-core-start", "generation-handoff-command", "restore", "exec"}) {
            assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.validate(GatewayKeyProtocol.request(action)));
        }
        var r = prepare(); r.addProperty("path", "/tmp/key"); assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.validate(r));
    }
    @Test void rootErrorsAndMissingOriginalsRemainUnknown() throws Exception {
        var r = prepare(); JsonObject error = new JsonObject(); error.addProperty("schema", 1); error.addProperty("error", "BACKUP_REJECTED");
        assertEquals("UNKNOWN", GatewayKeyGenerationProtocol.project(r, bytes(error)).state);
        JsonObject missing = new JsonObject(); missing.addProperty("schema", 1); missing.addProperty("state", "NOT_FOUND");
        assertEquals("UNKNOWN", GatewayKeyGenerationProtocol.project(GatewayKeyGenerationProtocol.read(r.get("operationId").getAsString()), bytes(missing)).state);
    }
    @Test void successfulPreparationIsNotPublicationOrAnImplicitStartAuthorization() {
        var r = prepare(); var v = prepared(r); v.addProperty("published", true);
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
        v.addProperty("published", false); v.addProperty("requiresExplicitCommit", false);
        assertThrows(Exception.class, () -> GatewayKeyGenerationProtocol.project(r, bytes(v)));
    }
}
