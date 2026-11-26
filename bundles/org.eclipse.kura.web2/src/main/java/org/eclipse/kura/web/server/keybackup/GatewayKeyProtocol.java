/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Set;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Exact, bounded public protocol for the independent local master-key service. */
public final class GatewayKeyProtocol {
    public static final int MAX_FRAME = 65536;
    public static final int MAX_BACKUP = 49152;
    public static final String FORMAT = "yofc-kura-gateway-master-key-v1";
    static final Set<String> ERRORS = Set.of("INVALID_ARGUMENT", "FORBIDDEN", "BUSY", "MAINTENANCE", "CONFLICT",
            "CAPACITY", "UNRESOLVED_OPERATION", "KEY_MISSING", "BACKUP_REJECTED", "UNSAFE_FILESYSTEM",
            "UNSAFE_JOURNAL", "UNSUPPORTED", "UNAVAILABLE", "PROTOCOL_MISMATCH", "CIPHER_UNAVAILABLE", "UNKNOWN");

    private GatewayKeyProtocol() { }

    public static JsonObject request(String action) {
        JsonObject value = new JsonObject();
        value.addProperty("schema", 1);
        value.addProperty("action", action);
        return value;
    }

    public static void validateRequest(JsonObject value) throws Exception {
        schema(value);
        String action = string(value, "action");
        switch (action) {
            case "status": keys(value, "schema", "action"); break;
            case "operation-read":
                keys(value, "schema", "action", "operationId"); id(string(value, "operationId")); break;
            case "backup-inspect":
                keys(value, "schema", "action", "backup", "passphrase");
                backup(value.getAsJsonObject("backup")); password(string(value, "passphrase")); break;
            case "backup-create":
                keys(value, "schema", "action", "operationId", "passphrase");
                id(string(value, "operationId")); password(string(value, "passphrase")); break;
            case "restore":
                keys(value, "schema", "action", "operationId", "backup", "passphrase", "expectedKeySha256");
                id(string(value, "operationId")); password(string(value, "passphrase"));
                hash(string(value, "expectedKeySha256")); backup(value.getAsJsonObject("backup")); break;
            default: throw invalid();
        }
        if (value.toString().getBytes(StandardCharsets.UTF_8).length > MAX_FRAME) { throw invalid(); }
    }

    public static JsonObject backup(String raw) throws Exception { return backup(strict(raw, MAX_BACKUP)); }

    private static JsonObject backup(JsonObject value) {
        keys(value, "format", "operationId", "encrypted");
        if (!FORMAT.equals(string(value, "format"))) { throw invalid(); }
        id(string(value, "operationId"));
        String encrypted = string(value, "encrypted");
        if (encrypted.length() < 4 || encrypted.length() > 32768 || encrypted.length() % 4 != 0
                || !Base64.getEncoder().encodeToString(Base64.getDecoder().decode(encrypted)).equals(encrypted)) {
            throw invalid();
        }
        return value;
    }

    /** Root errors are never terminal write rejections without an original-ID admission check. */
    public static GwtGatewayKeyResult project(JsonObject request, String raw) throws Exception {
        validateRequest(request);
        JsonObject value = strict(raw, MAX_FRAME);
        schema(value);
        String action = string(request, "action");
        GwtGatewayKeyResult result = new GwtGatewayKeyResult();
        result.action = action;
        result.operationId = request.has("operationId") ? string(request, "operationId") : null;
        result.resultSource = "ROOT_READ";
        if (value.has("error")) {
            keys(value, "schema", "error");
            result.error = string(value, "error");
            if (!ERRORS.contains(result.error)) { throw invalid(); }
            result.state = result.operationId == null ? "REJECTED" : "UNKNOWN";
            return result;
        }
        if ("status".equals(action)) {
            keys(value, "schema", "keyReady", "keySha256", "legacyKey", "agentRequired");
            if (bool(value, "agentRequired")) { throw invalid(); }
            result.keyReady = bool(value, "keyReady"); result.legacyKey = bool(value, "legacyKey");
            result.keySha256 = string(value, "keySha256"); hash(result.keySha256);
            result.state = "STATUS";
            return result;
        }
        if ("backup-inspect".equals(action)) {
            keys(value, "schema", "backupOperationId", "keySha256", "createdAt", "sameDeviceKey", "keyReady", "restoreAllowed");
            result.backupOperationId = string(value, "backupOperationId"); id(result.backupOperationId);
            if (!result.backupOperationId.equals(string(request.getAsJsonObject("backup"), "operationId"))) { throw invalid(); }
            result.keySha256 = string(value, "keySha256"); hash(result.keySha256);
            result.createdAt = string(value, "createdAt");
            if (result.createdAt.length() > 64) { throw invalid(); }
            OffsetDateTime.parse(result.createdAt);
            result.sameDeviceKey = bool(value, "sameDeviceKey"); result.keyReady = bool(value, "keyReady");
            result.restoreAllowed = bool(value, "restoreAllowed");
            if (result.restoreAllowed && !result.sameDeviceKey) { throw invalid(); }
            result.state = "INSPECTED";
            return result;
        }
        String state = string(value, "state");
        if ("operation-read".equals(action) && "NOT_FOUND".equals(state)) {
            keys(value, "schema", "state"); result.state = "UNKNOWN"; result.error = "NOT_FOUND"; result.originalNotRecorded=true; return result;
        }
        if ("UNKNOWN".equals(state)) {
            keys(value, "schema", "operationId", "state");
            if (!result.operationId.equals(string(value, "operationId"))) { throw invalid(); }
            result.state = "UNKNOWN"; return result;
        }
        if (!"SUCCEEDED".equals(state) || !result.operationId.equals(string(value, "operationId"))) { throw invalid(); }
        String actualAction = string(value, "action");
        if (!"operation-read".equals(action) && !action.equals(actualAction)) { throw invalid(); }
        result.action = actualAction;
        if ("backup-create".equals(actualAction)) {
            keys(value, "schema", "operationId", "state", "action", "backup");
            JsonObject encrypted = backup(value.getAsJsonObject("backup"));
            if (!result.operationId.equals(string(encrypted, "operationId"))) { throw invalid(); }
            result.backupOperationId = result.operationId; result.backupJson = encrypted.toString();
        } else if ("restore".equals(actualAction)) {
            keys(value, "schema", "operationId", "state", "action", "keySha256", "keyChanged", "existingReceiptPreserved");
            if (!bool(value, "existingReceiptPreserved")) { throw invalid(); }
            result.keySha256 = string(value, "keySha256"); hash(result.keySha256);
            if ("restore".equals(action) && !result.keySha256.equals(string(request, "expectedKeySha256"))) { throw invalid(); }
            result.keyChanged = bool(value, "keyChanged");
        } else { throw invalid(); }
        result.state = "SUCCEEDED"; result.resultSource = "ROOT_ORIGINAL";
        return result;
    }

    static JsonObject strict(String raw, int limit) throws Exception {
        if (raw == null || raw.length() > limit || raw.getBytes(StandardCharsets.UTF_8).length > limit) { throw invalid(); }
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            JsonObject value = object(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) { throw invalid(); }
            return value;
        }
    }

    private static JsonObject object(JsonReader reader, int depth) throws Exception {
        if (depth > 4 || reader.peek() != JsonToken.BEGIN_OBJECT) { throw invalid(); }
        reader.beginObject(); JsonObject value = new JsonObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (name.length() > 64 || value.has(name) || value.size() >= 16) { throw invalid(); }
            switch (reader.peek()) {
                case STRING: value.addProperty(name, reader.nextString()); break;
                case NUMBER:
                    String number = reader.nextString();
                    if (!number.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
                    value.addProperty(name, Long.parseLong(number)); break;
                case BOOLEAN: value.addProperty(name, reader.nextBoolean()); break;
                case BEGIN_OBJECT: value.add(name, object(reader, depth + 1)); break;
                default: throw invalid();
            }
        }
        reader.endObject(); return value;
    }

    static void keys(JsonObject value, String... keys) {
        if (value == null || !value.keySet().equals(Set.of(keys))) { throw invalid(); }
    }
    static String string(JsonObject value, String key) {
        JsonElement item = value.get(key);
        if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) { throw invalid(); }
        return item.getAsString();
    }
    private static boolean bool(JsonObject value, String key) {
        JsonElement item = value.get(key);
        if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isBoolean()) { throw invalid(); }
        return item.getAsBoolean();
    }
    private static void schema(JsonObject value) {
        JsonElement item = value.get("schema");
        if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isNumber() || !"1".equals(item.getAsString())) { throw invalid(); }
    }
    static void id(String value) { if (!GatewayKeyInputs.id(value)) { throw invalid(); } }
    static void hash(String value) { if (!GatewayKeyInputs.digest(value)) { throw invalid(); } }
    static void password(String value) { if (!GatewayKeyInputs.password(value)) { throw invalid(); } }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("PROTOCOL_MISMATCH"); }
}
