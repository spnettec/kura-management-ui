/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;

/** A separate, bounded flat protocol; the existing v1 backup codec is unchanged. */
public final class GatewayKeyHandoffProtocol {
    private static final int MAX_BYTES = 8192;
    static final String SCOPE = "ORIGINAL_AUTHORIZATION_ONLY";
    private static final String[] IDS = {"handoffId", "preparationId", "verificationId", "publicationId", "startOperationId"};
    private GatewayKeyHandoffProtocol() { }

    public static JsonObject create(GwtGatewayKeyHandoffRequest input, String operator) {
        if (input == null) { throw invalid(); }
        JsonObject value = GatewayKeyProtocol.request("generation-handoff-create");
        value.addProperty("handoffId", input.handoffId); value.addProperty("preparationId", input.preparationId);
        value.addProperty("verificationId", input.verificationId); value.addProperty("publicationId", input.publicationId);
        value.addProperty("startOperationId", input.startOperationId); value.addProperty("expectedRingSha256", input.ringSha256);
        value.addProperty("expectedCohortSha256", input.cohortSha256); value.addProperty("operator", operator);
        validate(value); return value;
    }

    public static JsonObject read(String id, boolean token) {
        GatewayKeyProtocol.id(id);
        JsonObject value = GatewayKeyProtocol.request(token ? "generation-handoff-token-read" : "generation-handoff-read");
        value.addProperty("handoffId", id); return value;
    }

    public static void validate(JsonObject value) {
        if (value == null || number(value, "schema") != 1) { throw invalid(); }
        String action = text(value, "action");
        if ("generation-handoff-create".equals(action)) {
            GatewayKeyProtocol.keys(value, "schema", "action", "handoffId", "preparationId", "verificationId", "publicationId",
                    "startOperationId", "expectedRingSha256", "expectedCohortSha256", "operator");
            Set<String> seen = new HashSet<>();
            for (String name : IDS) { String id = text(value, name); GatewayKeyProtocol.id(id); if (!seen.add(id)) { throw invalid(); } }
            GatewayKeyProtocol.hash(text(value, "expectedRingSha256")); GatewayKeyProtocol.hash(text(value, "expectedCohortSha256"));
            operator(text(value, "operator"));
        } else if ("generation-handoff-read".equals(action) || "generation-handoff-token-read".equals(action)) {
            GatewayKeyProtocol.keys(value, "schema", "action", "handoffId"); GatewayKeyProtocol.id(text(value, "handoffId"));
        } else { throw invalid(); }
        if (value.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) { throw invalid(); }
    }

    public static GwtGatewayKeyHandoff project(JsonObject request, byte[] raw) throws Exception {
        validate(request); JsonObject value = strict(raw);
        if (number(value, "schema") != 1) { throw invalid(); }
        String id = text(request, "handoffId");
        if (value.has("error")) {
            GatewayKeyProtocol.keys(value, "schema", "error");
            // Root can reject before or after an earlier admission; this reply cannot settle the sender intent.
            text(value, "error"); return unknown(id, "ROOT_UNAVAILABLE");
        }
        GwtGatewayKeyHandoff result = unknown(id, null); result.resultSource = "ROOT_ORIGINAL";
        if (!id.equals(text(value, "handoffId")) || !SCOPE.equals(text(value, "scope"))) { throw invalid(); }
        String state = text(value, "state");
        if ("NOT_RECORDED".equals(state)) {
            GatewayKeyProtocol.keys(value, "schema", "handoffId", "state", "scope");
            // Missing authority is not permission to send the original create again.
            result.originalNotRecorded=true; return result;
        }
        if (!Set.of("GRANT_RECORDED", "GRANT_REVOKING", "GRANT_REVOKED").contains(state)) { throw invalid(); }
        boolean withToken = !"generation-handoff-read".equals(text(request, "action"));
        if (withToken) {
            GatewayKeyProtocol.keys(value, "schema", "state", "scope", "handoffId", "operator", "preparationId", "verificationId",
                    "publicationId", "startOperationId", "ringSha256", "cohortSha256", "historySha256", "issuedAt", "expiresAt",
                    "mutationWindowOpen", "startupAuthorized", "token");
            String token = text(value, "token");
            if (!token.matches("KURA-HANDOFF-1\\." + id + "\\.[0-9a-f]{64}")) { throw invalid(); }
            result.token = token;
        } else {
            GatewayKeyProtocol.keys(value, "schema", "state", "scope", "handoffId", "operator", "preparationId", "verificationId",
                    "publicationId", "startOperationId", "ringSha256", "cohortSha256", "historySha256", "issuedAt", "expiresAt",
                    "mutationWindowOpen", "startupAuthorized");
        }
        Set<String> seen = new HashSet<>();
        for (String name : IDS) { String identity = text(value, name); GatewayKeyProtocol.id(identity); if (!seen.add(identity)) { throw invalid(); } }
        result.operator = text(value, "operator"); operator(result.operator);
        result.preparationId = text(value, "preparationId"); result.verificationId = text(value, "verificationId");
        result.publicationId = text(value, "publicationId"); result.startOperationId = text(value, "startOperationId");
        result.ringSha256 = text(value, "ringSha256"); result.cohortSha256 = text(value, "cohortSha256"); result.historySha256 = text(value, "historySha256");
        GatewayKeyProtocol.hash(result.ringSha256); GatewayKeyProtocol.hash(result.cohortSha256); GatewayKeyProtocol.hash(result.historySha256);
        result.issuedAt = number(value, "issuedAt"); result.expiresAt = number(value, "expiresAt");
        if (result.expiresAt < result.issuedAt || result.expiresAt - result.issuedAt != 900 || bool(value, "startupAuthorized")) { throw invalid(); }
        result.mutationWindowOpen = bool(value, "mutationWindowOpen"); result.state = state;
        if (!"GRANT_RECORDED".equals(state) && result.mutationWindowOpen) { throw invalid(); }
        if ("generation-handoff-create".equals(text(request, "action"))) { binding(request, result); }
        return result;
    }

    static void binding(JsonObject intent, GwtGatewayKeyHandoff result) {
        if (!Set.of("GRANT_RECORDED", "GRANT_REVOKING", "GRANT_REVOKED").contains(result.state)) { return; }
        if (!text(intent, "handoffId").equals(result.handoffId) || !text(intent, "operator").equals(result.operator)
                || !text(intent, "preparationId").equals(result.preparationId) || !text(intent, "verificationId").equals(result.verificationId)
                || !text(intent, "publicationId").equals(result.publicationId) || !text(intent, "startOperationId").equals(result.startOperationId)
                || !text(intent, "expectedRingSha256").equals(result.ringSha256) || !text(intent, "expectedCohortSha256").equals(result.cohortSha256)
                || result.startupAuthorized) { throw invalid(); }
    }

    static GwtGatewayKeyHandoff unknown(String id, String error) {
        GwtGatewayKeyHandoff result = new GwtGatewayKeyHandoff(); result.state = "UNKNOWN"; result.scope = SCOPE;
        result.handoffId = id; result.resultSource = "SENDER_INTENT"; result.error = error; return result;
    }

    static JsonObject strict(byte[] raw) throws Exception {
        if (raw == null || raw.length == 0 || raw.length > MAX_BYTES) { throw invalid(); }
        String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT); JsonObject result = new JsonObject(); reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName(); if (result.size() >= 17 || result.has(name)) { throw invalid(); }
                switch (reader.peek()) {
                    case STRING: result.addProperty(name, reader.nextString()); break;
                    case BOOLEAN: result.addProperty(name, reader.nextBoolean()); break;
                    case NUMBER:
                        String numeric = reader.nextString(); if (!numeric.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
                        result.addProperty(name, Long.parseLong(numeric)); break;
                    default: throw invalid();
                }
            }
            reader.endObject(); if (reader.peek() != JsonToken.END_DOCUMENT) { throw invalid(); } return result;
        }
    }
    private static String text(JsonObject value, String key) { return GatewayKeyProtocol.string(value, key); }
    private static long number(JsonObject value, String key) {
        if (!value.has(key) || !value.get(key).isJsonPrimitive() || !value.getAsJsonPrimitive(key).isNumber()
                || !value.get(key).getAsString().matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
        return Long.parseLong(value.get(key).getAsString());
    }
    private static boolean bool(JsonObject value, String key) {
        if (!value.has(key) || !value.get(key).isJsonPrimitive() || !value.getAsJsonPrimitive(key).isBoolean()) { throw invalid(); }
        return value.get(key).getAsBoolean();
    }
    private static void operator(String value) {
        if (value.isBlank() || value.chars().anyMatch(Character::isISOControl)) { throw invalid(); }
        try {
            if (StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value)).remaining() > 128) { throw invalid(); }
        } catch (java.nio.charset.CharacterCodingException failure) { throw invalid(); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_ARGUMENT"); }
}
