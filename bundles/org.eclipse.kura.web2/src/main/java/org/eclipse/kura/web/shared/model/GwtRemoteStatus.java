/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

public class GwtRemoteStatus extends GwtBaseModel {
    private static final long serialVersionUID = 1L;
    public boolean isEnabled() { return Boolean.TRUE.equals(get("enabled")); }
    public boolean isBound() { return Boolean.TRUE.equals(get("bound")); }
    public boolean canControl() { return Boolean.TRUE.equals(get("canControl")); }
    public boolean isRecoveryRequired() { return Boolean.TRUE.equals(get("recoveryRequired")); }
    public String getRevision() { return get("revision"); }
    public String getConnectionState() { return get("connectionState"); }
    public String getEndpoint() { return get("endpoint"); }
    public String getGatewayId() { return get("gatewayId"); }
    public int getActiveRequests() { Integer n = get("activeRequests"); return n == null ? 0 : n; }
}
