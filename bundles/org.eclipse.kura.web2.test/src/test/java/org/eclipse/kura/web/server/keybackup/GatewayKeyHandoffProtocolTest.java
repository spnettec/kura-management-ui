/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.junit.jupiter.api.Test;

class GatewayKeyHandoffProtocolTest {
    static final String HASH = "a".repeat(64), OTHER_HASH = "b".repeat(64), USER = "authenticated-admin";
    static String id() { return UUID.randomUUID().toString(); }
    static GwtGatewayKeyHandoffRequest input() {
        var value = new GwtGatewayKeyHandoffRequest(); value.handoffId = id(); value.preparationId = id(); value.verificationId = id();
        value.publicationId = id(); value.startOperationId = id(); value.ringSha256 = HASH; value.cohortSha256 = OTHER_HASH; return value;
    }
    static JsonObject intent() { return GatewayKeyHandoffProtocol.create(input(), USER); }
    static JsonObject grant(JsonObject intent, boolean token) {
        JsonObject value = new JsonObject(); value.addProperty("schema", 1); value.addProperty("state", "GRANT_RECORDED");
        value.addProperty("scope", "ORIGINAL_AUTHORIZATION_ONLY");
        for (String name : new String[] {"handoffId", "preparationId", "verificationId", "publicationId", "startOperationId", "operator"}) {
            value.add(name, intent.get(name).deepCopy());
        }
        value.add("ringSha256", intent.get("expectedRingSha256")); value.add("cohortSha256", intent.get("expectedCohortSha256"));
        value.addProperty("historySha256", HASH); value.addProperty("issuedAt", 2000); value.addProperty("expiresAt", 2900);
        value.addProperty("mutationWindowOpen", true); value.addProperty("startupAuthorized", false);
        if (token) { value.addProperty("token", "KURA-HANDOFF-1." + intent.get("handoffId").getAsString() + "." + HASH); }
        return value;
    }
    static byte[] bytes(JsonObject value) { return value.toString().getBytes(StandardCharsets.UTF_8); }
    static org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff reply(JsonObject intent, JsonObject request) throws Exception {
        boolean token = !request.get("action").getAsString().equals("generation-handoff-read");
        return GatewayKeyHandoffProtocol.project(request, bytes(grant(intent, token)));
    }
    @Test void exactSeventeenFieldTokenReplyAndSixteenFieldMetadataKeepAuthorizationSeparateFromStartup() throws Exception {
        JsonObject intent = intent(); var result = reply(intent, intent);
        assertEquals("GRANT_RECORDED", result.state); assertFalse(result.startupAuthorized); assertNotNull(result.token);
        var read = GatewayKeyHandoffProtocol.read(result.handoffId, false);
        assertNull(reply(intent, read).token);
        assertEquals(result.token, reply(intent, GatewayKeyHandoffProtocol.read(result.handoffId, true)).token);
        assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(intent));
        assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(read));
    }
    @Test void fixedDistinctUuidsHashesAndServerOperatorAreRequired() {
        for (String operator : new String[] {"", " ", "a\nb", "a\u0085b", "密".repeat(43), "\ud800"}) {
            assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.create(input(), operator));
        }
        var duplicate = input(); duplicate.startOperationId = duplicate.publicationId;
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.create(duplicate, USER));
        var unsafe = input(); unsafe.handoffId = "../id";
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.create(unsafe, USER));
        var wrongHash = input(); wrongHash.cohortSha256 = "B".repeat(64);
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.create(wrongHash, USER));
        assertDoesNotThrow(() -> GatewayKeyHandoffProtocol.create(input(), "a".repeat(128)));
        JsonObject request = intent(); request.addProperty("path", "/tmp/caller-controlled");
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.validate(request));
    }
    @Test void revokedAndInterruptedRevocationsAreBoundMetadataWithNoOpenMutationWindow() throws Exception {
        JsonObject intent = intent(), request = GatewayKeyHandoffProtocol.read(intent.get("handoffId").getAsString(),false);
        for (String state : new String[]{"GRANT_REVOKED","GRANT_REVOKING"}) {
            JsonObject value=grant(intent,false);value.addProperty("state",state);value.addProperty("mutationWindowOpen",false);
            var result=GatewayKeyHandoffProtocol.project(request,bytes(value));GatewayKeyHandoffProtocol.binding(intent,result);
            assertEquals(state,result.state);assertFalse(result.mutationWindowOpen);assertNull(result.token);
            value.addProperty("mutationWindowOpen",true);
            assertThrows(Exception.class,()->GatewayKeyHandoffProtocol.project(request,bytes(value)));
        }
    }
    @Test void originalAbsenceAndRootErrorsRemainUnknownAndCannotExposeRootDetails() throws Exception {
        JsonObject intent = intent(); String id = intent.get("handoffId").getAsString();
        String absent = "{\"schema\":1,\"state\":\"NOT_RECORDED\",\"handoffId\":\"" + id + "\",\"scope\":\"ORIGINAL_AUTHORIZATION_ONLY\"}";
        assertEquals("UNKNOWN", GatewayKeyHandoffProtocol.project(GatewayKeyHandoffProtocol.read(id, false), absent.getBytes(StandardCharsets.UTF_8)).state);
        var error = GatewayKeyHandoffProtocol.project(intent, "{\"schema\":1,\"error\":\"private detail\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals("UNKNOWN", error.state); assertEquals("ROOT_UNAVAILABLE", error.error); assertNull(error.token);
    }
    @Test void mismatchedBindingTypesScopeStartupAndBearerAreRejected() throws Exception {
        JsonObject intent = intent();
        for (String key : new String[] {"handoffId", "preparationId", "verificationId", "publicationId", "startOperationId", "operator",
                "ringSha256", "cohortSha256", "historySha256", "scope", "state", "token", "schema", "issuedAt", "expiresAt", "mutationWindowOpen", "startupAuthorized"}) {
            JsonObject value = grant(intent, true);
            switch (key) {
                case "schema": value.addProperty(key, "1"); break;
                case "issuedAt": value.addProperty(key, 2000.5); break;
                case "expiresAt": value.addProperty(key, 2901); break;
                case "mutationWindowOpen": value.addProperty(key, "true"); break;
                case "startupAuthorized": value.addProperty(key, true); break;
                case "historySha256": value.addProperty(key, "invalid"); break;
                default: value.addProperty(key, id()); break;
            }
            assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.project(intent, bytes(value)), key);
        }
        JsonObject metadata = grant(intent, true);
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.project(GatewayKeyHandoffProtocol.read(intent.get("handoffId").getAsString(), false), bytes(metadata)));
        JsonObject noBearer = grant(intent, false);
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.project(intent, bytes(noBearer)));
    }
    @Test void duplicateNamesCoercionNestedValuesOversizeAndMalformedUtf8AreRejected() throws Exception {
        JsonObject intent = intent(); String good = grant(intent, true).toString();
        for (String value : new String[] {good.replaceFirst("\\{", "{\"schema\":1,"), good + "{}", "[]", "null",
                good.replace("\"schema\":1", "\"schema\":1e0"), good.replace("\"issuedAt\":2000", "\"issuedAt\":9223372036854775808"),
                good.replace("\"mutationWindowOpen\":true", "\"mutationWindowOpen\":null"),
                good.replace("\"mutationWindowOpen\":true", "\"mutationWindowOpen\":{}"),
                good.substring(0, good.length()-1) + ",\"extra\":true}", " ".repeat(8193)}) {
            assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.project(intent, value.getBytes(StandardCharsets.UTF_8)));
        }
        assertThrows(Exception.class, () -> GatewayKeyHandoffProtocol.project(intent, new byte[] {(byte)0xff}));
    }
}
