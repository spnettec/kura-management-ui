/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

/** Public recovery material only; never receives a master key or passphrase. */
final class GatewayRecoveryFiles {
    private GatewayRecoveryFiles() { }

    static final class Info {
        final String certificatePem, certificateSha256;
        Info(String pem, String sha) { certificatePem = pem; certificateSha256 = sha; }
    }
    static Info info(String raw) {
        if (raw == null || raw.length() > 32768) { throw new IllegalArgumentException(); }
        com.google.gwt.json.client.JSONObject value = com.google.gwt.json.client.JSONParser.parseStrict(raw).isObject();
        if (value == null || value.size() != 5 || value.get("schema") == null || value.get("schema").isNumber() == null
                || value.get("schema").isNumber().doubleValue() != 1 || value.get("recoveryPort") == null
                || value.get("recoveryPort").isNumber() == null || value.get("recoveryPort").isNumber().doubleValue() != 9443
                || value.get("agentRequired") == null || value.get("agentRequired").isBoolean() == null
                || value.get("agentRequired").isBoolean().booleanValue() || value.get("certificatePem") == null
                || value.get("certificatePem").isString() == null || value.get("certificateSha256") == null
                || value.get("certificateSha256").isString() == null) { throw new IllegalArgumentException(); }
        String pem = value.get("certificatePem").isString().stringValue(), sha = value.get("certificateSha256").isString().stringValue();
        if (pem.length() > 16384 || !pem.startsWith("-----BEGIN CERTIFICATE-----\n") || pem.contains("PRIVATE KEY")
                || !org.eclipse.kura.web.shared.util.GatewayKeyInputs.digest(sha)) { throw new IllegalArgumentException(); }
        return new Info(pem, sha);
    }

    static String address(String hostname) {
        if (hostname == null || hostname.isEmpty()) { return ""; }
        String host = hostname;
        if (host.startsWith("[") && host.endsWith("]")) { host = host.substring(1, host.length() - 1); }
        if (host.contains(":")) {
            if (!host.matches("[0-9A-Fa-f:]{2,45}")) { return ""; }
            host = "[" + host + "]";
        } else if (!host.matches("[A-Za-z0-9._-]{1,253}")) { return ""; }
        return "https://" + host + ":9443/";
    }

    static boolean certificate(String pem) {
        return pem != null && pem.length() <= 16384 && pem.startsWith("-----BEGIN CERTIFICATE-----\n")
                && !pem.contains("PRIVATE KEY")
                && download(pem, "kura-recovery-certificate.pem", "application/x-pem-file");
    }

    static boolean guide(String text) { return download(text, "kura-recovery-guide.txt", "text/plain;charset=utf-8"); }

    private static native boolean download(String text, String filename, String type) /*-{
        try {
            var blob = new $wnd.Blob([text], {type:type});
            var url = $wnd.URL.createObjectURL(blob), link = $doc.createElement('a');
            link.href = url; link.download = filename; $doc.body.appendChild(link); link.click(); link.remove();
            $wnd.setTimeout(function() { $wnd.URL.revokeObjectURL(url); }, 1000); return true;
        } catch (error) { return false; }
    }-*/;
}
