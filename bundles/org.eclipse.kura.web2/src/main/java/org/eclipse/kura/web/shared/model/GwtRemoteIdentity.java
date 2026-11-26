/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

/** Only public enrollment material crosses the browser RPC boundary. */
public class GwtRemoteIdentity extends GwtBaseModel {
    private static final long serialVersionUID = 1L;
    public String getRequestId() { return get("requestId"); }
    public String getRequestContext() { return get("requestContext"); }
    public String getGatewayId() { return get("gatewayId"); }
    public String getCsrPem() { return get("csrPem"); }
    public String getPublicKeySha256() { return get("publicKeySha256"); }
    public String getStageState() { return get("stageState"); }
    public String getCertificateStageSha256() { return get("certificateStageSha256"); }
    public String getClientCertificateSha256() { return get("clientCertificateSha256"); }
    public String getNotAfter() { return get("notAfter"); }
    public String getEndpoint() { return get("endpoint"); }
}
