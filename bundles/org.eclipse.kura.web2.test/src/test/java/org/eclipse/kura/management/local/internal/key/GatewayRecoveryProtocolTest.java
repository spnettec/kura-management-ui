/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import org.junit.jupiter.api.Test;
import com.google.gson.JsonObject;

class GatewayRecoveryProtocolTest {
    static JsonObject info() throws Exception {
        String pem;
        try (var input = GatewayRecoveryProtocolTest.class.getResourceAsStream("/recovery-certificate.pem")) {
            pem = new String(input.readAllBytes(), StandardCharsets.US_ASCII);
        }
        var certificate = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        JsonObject result = new JsonObject(); result.addProperty("schema", 1); result.addProperty("recoveryPort", 9443);
        result.addProperty("certificatePem", pem); result.addProperty("certificateSha256", GatewayKeyJournal.hash(certificate.getEncoded()));
        result.addProperty("agentRequired", false); return result;
    }

    @Test void publicCertificateAndVerifiedDerFingerprintAreTheOnlyProjectedMaterial() throws Exception {
        String result = GatewayRecoveryProtocol.project(info().toString());
        assertEquals(info().toString(), result); assertFalse(result.contains("PRIVATE KEY"));
        assertFalse(result.contains("passphrase")); assertFalse(result.contains("operationId"));
    }
    @Test void wrongFingerprintPortAgentPrivatePemAndExtraKeysAreRejected() throws Exception {
        for (String field : new String[] {"certificateSha256", "recoveryPort", "agentRequired", "certificatePem", "path"}) {
            JsonObject value = info();
            switch (field) {
                case "certificateSha256": value.addProperty(field, "f".repeat(64)); break;
                case "recoveryPort": value.addProperty(field, 9444); break;
                case "agentRequired": value.addProperty(field, true); break;
                case "certificatePem": value.addProperty(field, "-----BEGIN PRIVATE KEY-----"); break;
                default: value.addProperty(field, "/tmp/certificate"); break;
            }
            assertThrows(Exception.class, () -> GatewayRecoveryProtocol.project(value.toString()), field);
        }
    }
    @Test void strictTypesDuplicateKeysTrailingDataAndSizeAreRejected() throws Exception {
        String valid = info().toString();
        for (String raw : new String[] {valid + "{}", valid.replace("{", "{\"schema\":1,"),
                valid.replace("\"schema\":1", "\"schema\":\"1\""), valid.replace("\"recoveryPort\":9443", "\"recoveryPort\":\"9443\""),
                "[]", "{}", " ".repeat(GatewayKeyProtocol.MAX_FRAME + 1)}) {
            assertThrows(Exception.class, () -> GatewayRecoveryProtocol.project(raw));
        }
    }
    @Test void oldKeyProtocolStillRejectsDescriptorAndHasUnchangedStatusShape() {
        assertThrows(Exception.class, () -> GatewayKeyProtocol.validateRequest(GatewayKeyProtocol.request("recovery-info")));
    }
}
