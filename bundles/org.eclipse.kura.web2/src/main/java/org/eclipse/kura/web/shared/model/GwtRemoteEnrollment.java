/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

/** Public status and accepted material digests only. */
public class GwtRemoteEnrollment extends GwtBaseModel {
    private static final long serialVersionUID=1L;
    public boolean isBound() { return Boolean.TRUE.equals(get("bound")); }
    public boolean isLegacyIdentity() { return Boolean.TRUE.equals(get("legacyIdentity")); }
    public boolean isRecoveryRequired() { return Boolean.TRUE.equals(get("recoveryRequired")); }
    public boolean canEnroll() { return Boolean.TRUE.equals(get("canEnroll")); }
    public String getAcceptedRequestId() { return get("acceptedRequestId"); }
    public String getAcceptedStageSha256() { return get("acceptedStageSha256"); }
    public String getClientCertificateSha256() { return get("clientCertificateSha256"); }
}
