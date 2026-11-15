/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

/** Public renewal references only; long values stay decimal strings across GWT. */
public class GwtRemoteRenewal extends GwtBaseModel {
    private static final long serialVersionUID=1L;
    public String getField(String key) { return get(key); }
    public String getOperationId() { return get("operationId"); }
    public String getState() { return get("state"); }
    public String getResultSource() { return get("resultSource"); }
    public String getOperator() { return get("operator"); }
    public String getRequestId() { return get("requestId"); }
    public String getStageSha256() { return get("stageSha256"); }
    public String getRevision() { return get("revision"); }
    public String getPreviousReceiptSha256() { return get("previousReceiptSha256"); }
    public boolean canRenew() { return Boolean.TRUE.equals(get("canRenew")); }
    public boolean isRecoveryRequired() { return Boolean.TRUE.equals(get("recoveryRequired")); }
}
