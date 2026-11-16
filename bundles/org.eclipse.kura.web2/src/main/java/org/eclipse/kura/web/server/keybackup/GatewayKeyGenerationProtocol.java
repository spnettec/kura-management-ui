/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;

/** Separate generation codec. The legacy v1 backup and handoff codecs remain strict. */
public final class GatewayKeyGenerationProtocol {
    public static final String FORMAT = "yofc-kura-gateway-key-generations-v1";
    private GatewayKeyGenerationProtocol() { }

    public static void validate(JsonObject r) {
        schema(r); String action = text(r, "action");
        switch (action) {
            case "core-validation-info": keys(r, "schema", "action"); break;
            case "operation-read": keys(r, "schema", "action", "operationId"); id(text(r, "operationId")); break;
            case "generation-prepare":
                keys(r, "schema", "action", "operationId", "passphrase", "expectedSource");
                id(text(r, "operationId")); GatewayKeyProtocol.password(text(r, "passphrase")); source(object(r, "expectedSource")); break;
            case "generation-backup-verify":
                keys(r, "schema", "action", "operationId", "passphrase", "preparationId", "expectedRingSha256", "backup");
                id(text(r, "operationId")); id(text(r, "preparationId"));
                if (text(r, "operationId").equals(text(r, "preparationId"))) { throw invalid(); }
                GatewayKeyProtocol.password(text(r, "passphrase")); hash(text(r, "expectedRingSha256"));
                JsonObject b = backup(object(r, "backup"));
                if (!text(r, "preparationId").equals(text(b, "operationId"))) { throw invalid(); } break;
            case "generation-publication-plan":
                keys(r, "schema", "action", "preparationId", "verificationId", "expectedRingSha256");
                id(text(r, "preparationId")); id(text(r, "verificationId")); hash(text(r, "expectedRingSha256"));
                if (text(r, "preparationId").equals(text(r, "verificationId"))) { throw invalid(); } break;
            default: throw invalid();
        }
        if (r.toString().getBytes(StandardCharsets.UTF_8).length > GatewayKeyRootTransport.MAX_FRAME) { throw invalid(); }
    }

    public static JsonObject backup(String raw) throws Exception { return backup(strict(raw.getBytes(StandardCharsets.UTF_8))); }
    private static JsonObject backup(JsonObject b) {
        keys(b, "format", "operationId", "encrypted"); id(text(b, "operationId"));
        if (!FORMAT.equals(text(b, "format"))) { throw invalid(); }
        String data = text(b, "encrypted");
        if (data.length() < 4 || data.length() > 32768 || data.length() % 4 != 0
                || !Base64.getEncoder().encodeToString(Base64.getDecoder().decode(data)).equals(data)) { throw invalid(); }
        return b;
    }
    static JsonObject source(JsonObject s) {
        keys(s, "keySha256", "ringSha256"); hash(text(s, "keySha256")); nullableHash(s, "ringSha256"); return s;
    }
    static JsonObject read(String id) {
        id(id); JsonObject r = GatewayKeyProtocol.request("operation-read"); r.addProperty("operationId", id); return r;
    }

    public static GwtGatewayKeyGeneration project(JsonObject r, byte[] raw) throws Exception {
        validate(r); JsonObject v = strict(raw); schema(v);
        String action = text(r, "action"), operation = r.has("operationId") ? text(r, "operationId") : null;
        GwtGatewayKeyGeneration result = unknown(operation, action, null); result.resultSource = "ROOT_READ";
        if (v.has("error")) {
            keys(v, "schema", "error"); text(v, "error");
            // Root's error cannot prove that a mutating original was never admitted.
            result.error = "ROOT_UNAVAILABLE"; result.state = operation == null ? "UNAVAILABLE" : "UNKNOWN"; return result;
        }
        if ("core-validation-info".equals(action)) {
            keys(v, "schema", "state", "binding", "bindingSha256");
            if (!"CORE_CREDENTIALS_READY".equals(text(v, "state"))) { throw invalid(); }
            JsonObject b = object(v, "binding"); keys(b, "schema", "purpose", "activeKeySha256", "ringSha256", "cohortSha256"); schema(b);
            if (!"yofc-kura-core-credential-validation-v1".equals(text(b, "purpose"))) { throw invalid(); }
            result.sourceKeySha256 = text(b, "activeKeySha256"); hash(result.sourceKeySha256);
            result.sourceRingSha256 = nullableHash(b, "ringSha256"); result.cohortSha256 = text(b, "cohortSha256"); hash(result.cohortSha256);
            hash(text(v, "bindingSha256"));
            if (!sha(b).equals(text(v, "bindingSha256"))) { throw invalid(); }
            result.state = "SOURCE_RECORDED"; return result;
        }
        if ("generation-publication-plan".equals(action)) {
            keys(v, "schema", "state", "preparationId", "verificationId", "ringSha256", "cohortSha256", "corePid", "requiresExplicitCommit");
            if (!"PUBLICATION_PLAN".equals(text(v, "state")) || !bool(v, "requiresExplicitCommit") || number(v, "corePid") <= 0
                    || !text(r, "preparationId").equals(text(v, "preparationId"))
                    || !text(r, "verificationId").equals(text(v, "verificationId"))
                    || !text(r, "expectedRingSha256").equals(text(v, "ringSha256"))) { throw invalid(); }
            result.preparationId = text(v, "preparationId"); result.verificationId = text(v, "verificationId");
            result.ringSha256 = text(v, "ringSha256"); result.cohortSha256 = text(v, "cohortSha256"); hash(result.cohortSha256);
            result.state = "PUBLICATION_PLAN"; return result;
        }
        String state = text(v, "state");
        if ("operation-read".equals(action) && "NOT_FOUND".equals(state)) {
            keys(v, "schema", "state"); result.error = "NOT_FOUND"; result.originalNotRecorded=true; return result;
        }
        if (!operation.equals(text(v, "operationId"))) { throw invalid(); }
        if ("UNKNOWN".equals(state)) { keys(v, "schema", "operationId", "state"); return result; }
        String actual = text(v, "action");
        if (!"SUCCEEDED".equals(state) || (!"operation-read".equals(action) && !action.equals(actual))) { throw invalid(); }
        result.action = actual;
        if ("generation-prepare".equals(actual)) {
            keys(v, "schema", "operationId", "state", "action", "source", "generation", "historySha256", "backup", "published", "requiresExplicitCommit");
            JsonObject s = source(object(v, "source")), g = object(v, "generation");
            keys(g, "ringSha256", "activeKeySha256", "legacyKeySha256", "keySha256s");
            result.sourceKeySha256 = text(s, "keySha256"); result.sourceRingSha256 = nullableHash(s, "ringSha256");
            result.ringSha256 = text(g, "ringSha256"); result.activeKeySha256 = text(g, "activeKeySha256");
            result.legacyKeySha256 = text(g, "legacyKeySha256");
            hash(result.ringSha256); hash(result.activeKeySha256); hash(result.legacyKeySha256);
            if (!g.get("keySha256s").isJsonArray()) { throw invalid(); }
            JsonArray ids = g.getAsJsonArray("keySha256s"); Set<String> seen = new HashSet<>();
            for (JsonElement item : ids) {
                if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) { throw invalid(); }
                String digest = item.getAsString(); hash(digest); if (!seen.add(digest)) { throw invalid(); }
            }
            if (seen.size() < 2 || seen.size() > 8 || !seen.contains(result.activeKeySha256) || !seen.contains(result.legacyKeySha256)
                    || !seen.contains(result.sourceKeySha256) || result.activeKeySha256.equals(result.sourceKeySha256)) { throw invalid(); }
            result.keyCount = seen.size(); result.historySha256 = text(v, "historySha256"); hash(result.historySha256);
            JsonObject b = backup(object(v, "backup")); if (!operation.equals(text(b, "operationId"))) { throw invalid(); }
            result.backupJson = canonical(b).toString(); result.backupSha256 = sha(b); result.preparationId = operation;
            if ("generation-prepare".equals(action)) {
                if (!object(r, "expectedSource").equals(s)) { throw invalid(); }
            }
        } else if ("generation-backup-verify".equals(actual)) {
            keys(v, "schema", "operationId", "state", "action", "preparationId", "ringSha256", "backupSha256", "published", "requiresExplicitCommit");
            result.preparationId = text(v, "preparationId"); id(result.preparationId); result.verificationId = operation;
            result.ringSha256 = text(v, "ringSha256"); result.backupSha256 = text(v, "backupSha256"); hash(result.ringSha256); hash(result.backupSha256);
            if ("generation-backup-verify".equals(action) && (!text(r, "preparationId").equals(result.preparationId)
                    || !text(r, "expectedRingSha256").equals(result.ringSha256) || !sha(object(r, "backup")).equals(result.backupSha256))) { throw invalid(); }
        } else { throw invalid(); }
        if (bool(v, "published") || !bool(v, "requiresExplicitCommit")) { throw invalid(); }
        result.state = "SUCCEEDED"; result.resultSource = "ROOT_ORIGINAL"; return result;
    }

    static GwtGatewayKeyGeneration unknown(String id, String action, String error) {
        GwtGatewayKeyGeneration r = new GwtGatewayKeyGeneration(); r.operationId = id; r.action = action;
        r.state = "UNKNOWN"; r.resultSource = "SENDER_INTENT"; r.error = error; return r;
    }
    static String sha(JsonObject value) throws Exception { return sha((JsonElement)value); }
    static String sha(JsonElement value) throws Exception { return GatewayKeyJournal.hash(canonical(value).toString().getBytes(StandardCharsets.UTF_8)); }
    private static JsonElement canonical(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject result = new JsonObject();
            for (String key : new TreeSet<>(value.getAsJsonObject().keySet())) { result.add(key, canonical(value.getAsJsonObject().get(key))); }
            return result;
        }
        if (value.isJsonArray()) { JsonArray result = new JsonArray(); for (JsonElement item : value.getAsJsonArray()) { result.add(canonical(item)); } return result; }
        return value;
    }
    static JsonObject strict(byte[] raw) throws Exception {
        return strict(raw,4,8,16,64);
    }
    /** Archive metadata has up to 128 Root references and private relative-path hash keys. */
    static JsonObject archiveMetadata(byte[] raw) throws Exception {
        return strict(raw,8,128,32,128);
    }
    private static JsonObject strict(byte[] raw,int maxDepth,int maxArray,int maxFields,int maxKey) throws Exception {
        if (raw == null || raw.length == 0 || raw.length > 65536) { throw invalid(); }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT); JsonElement result = element(reader,0,maxDepth,maxArray,maxFields,maxKey);
            if (!result.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) { throw invalid(); } return result.getAsJsonObject();
        }
    }
    private static JsonElement element(JsonReader r,int depth,int maxDepth,int maxArray,int maxFields,int maxKey) throws Exception {
        if (depth > maxDepth) { throw invalid(); }
        switch (r.peek()) {
            case BEGIN_OBJECT:
                JsonObject object = new JsonObject(); r.beginObject();
                while (r.hasNext()) { String key = r.nextName(); if (key.length() > maxKey || object.size() >= maxFields || object.has(key)) { throw invalid(); } object.add(key,element(r,depth+1,maxDepth,maxArray,maxFields,maxKey)); }
                r.endObject(); return object;
            case BEGIN_ARRAY:
                JsonArray array = new JsonArray(); r.beginArray();
                while (r.hasNext()) { if (array.size() >= maxArray) { throw invalid(); } array.add(element(r,depth+1,maxDepth,maxArray,maxFields,maxKey)); }
                r.endArray(); return array;
            case STRING: return new com.google.gson.JsonPrimitive(r.nextString());
            case BOOLEAN: return new com.google.gson.JsonPrimitive(r.nextBoolean());
            case NULL: r.nextNull(); return JsonNull.INSTANCE;
            case NUMBER:
                String n = r.nextString(); if (!n.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
                return new com.google.gson.JsonPrimitive(Long.parseLong(n));
            default: throw invalid();
        }
    }
    static String text(JsonObject v, String name) { return GatewayKeyProtocol.string(v, name); }
    static JsonObject object(JsonObject v, String name) { JsonElement e = v.get(name); if (e == null || !e.isJsonObject()) { throw invalid(); } return e.getAsJsonObject(); }
    static String nullableHash(JsonObject v, String name) {
        JsonElement e = v.get(name); if (e == null) { throw invalid(); } if (e.isJsonNull()) { return null; }
        String value = text(v, name); hash(value); return value;
    }
    private static boolean bool(JsonObject v, String name) {
        JsonElement e = v.get(name); if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) { throw invalid(); } return e.getAsBoolean();
    }
    private static long number(JsonObject v, String name) {
        JsonElement e = v.get(name); if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()
                || !e.getAsString().matches("0|[1-9][0-9]{0,18}")) { throw invalid(); } return e.getAsLong();
    }
    private static void schema(JsonObject v) { if (v == null || number(v, "schema") != 1) { throw invalid(); } }
    static void keys(JsonObject v, String... names) { GatewayKeyProtocol.keys(v, names); }
    static void hash(String v) { GatewayKeyProtocol.hash(v); }
    static void id(String v) { GatewayKeyProtocol.id(v); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("PROTOCOL_MISMATCH"); }
}
