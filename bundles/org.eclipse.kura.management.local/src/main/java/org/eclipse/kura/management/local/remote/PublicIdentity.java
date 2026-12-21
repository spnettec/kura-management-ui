// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.remote;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Public CSR and certificate metadata shared by the two local transports. */
public final class PublicIdentity {
    private static final Set<String> FIELDS = Set.of("requestId","gatewayId","csrPem","publicKeySha256","stageState",
            "certificateStageSha256","clientCertificateSha256","notAfter","endpoint","consoleCaSha256","issuerCaSha256");
    private final Map<String,String> values = new LinkedHashMap<>();

    void set(String key, String value) {
        if (!FIELDS.contains(key) || value == null) throw new IllegalArgumentException();
        values.put(key,value);
    }
    public Map<String,String> getProperties() { return Map.copyOf(values); }
    public String getRequestId() { return values.get("requestId"); }
    public String getGatewayId() { return values.get("gatewayId"); }
    public String getCsrPem() { return values.get("csrPem"); }
    public String getPublicKeySha256() { return values.get("publicKeySha256"); }
    public String getStageState() { return values.get("stageState"); }
    public String getCertificateStageSha256() { return values.get("certificateStageSha256"); }
    public String getClientCertificateSha256() { return values.get("clientCertificateSha256"); }
    public String getNotAfter() { return values.get("notAfter"); }
    public String getEndpoint() { return values.get("endpoint"); }
}
