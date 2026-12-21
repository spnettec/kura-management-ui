/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.util.Set;
import com.google.gson.JsonObject;

/** The read-only service returns a string so the established key RPC DTO stays unchanged. */
public final class GatewayRecoveryProtocol {
    private GatewayRecoveryProtocol() { }

    public static String project(String raw) throws Exception {
        JsonObject value = GatewayKeyProtocol.strict(raw, GatewayKeyProtocol.MAX_FRAME);
        if (!value.keySet().equals(Set.of("schema", "recoveryPort", "certificatePem", "certificateSha256", "agentRequired"))
                || !"1".equals(value.get("schema").toString()) || !"9443".equals(value.get("recoveryPort").toString())
                || !"false".equals(value.get("agentRequired").toString())) { throw new IllegalArgumentException(); }
        String pem = GatewayKeyProtocol.string(value, "certificatePem");
        String fingerprint = GatewayKeyProtocol.string(value, "certificateSha256");
        if (!fingerprint.matches("[0-9a-f]{64}") || pem.length() > 16384
                || !pem.matches("-----BEGIN CERTIFICATE-----\\n[A-Za-z0-9+/=\\n]+-----END CERTIFICATE-----\\n?")) {
            throw new IllegalArgumentException();
        }
        var certificate = CertificateFactory.getInstance("X.509").generateCertificate(
                new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        if (!fingerprint.equals(GatewayKeyJournal.hash(certificate.getEncoded()))) { throw new IllegalArgumentException(); }
        return value.toString();
    }
}
