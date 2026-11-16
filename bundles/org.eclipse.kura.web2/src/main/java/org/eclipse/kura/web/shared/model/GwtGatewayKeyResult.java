/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;

/** Public metadata and an encrypted backup only. Never add plaintext key or password fields. */
public class GwtGatewayKeyResult implements Serializable {
    private static final long serialVersionUID = 1L;
    public String state;
    public String action;
    public String operationId;
    public String resultSource;
    public String error;
    public String keySha256;
    public String backupOperationId;
    public String blockingOperationId;
    public String createdAt;
    public String backupJson;
    public boolean keyReady;
    public boolean legacyKey;
    public boolean sameDeviceKey;
    public boolean restoreAllowed;
    public boolean keyChanged;
    /** Exact missing-original reply only; absence by itself never authorizes a write. */
    public boolean originalNotRecorded;

    public GwtGatewayKeyResult() {
    }

    public boolean isTerminal() {
        return "SUCCEEDED".equals(state) || "REJECTED".equals(state);
    }
}
