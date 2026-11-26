/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import com.google.gwt.user.client.rpc.IsSerializable;

/** Public metadata and encrypted backup only; never raw key material or passphrases. */
public class GwtGatewayKeyGeneration implements IsSerializable {
    /** Exact missing-original reply only; absence by itself never authorizes a write. */
    public boolean originalNotRecorded;
    public String operationId, action, state, resultSource, error;
    public String preparationId, verificationId, sourceKeySha256, sourceRingSha256;
    public String ringSha256, activeKeySha256, legacyKeySha256, cohortSha256, historySha256;
    public String backupSha256, backupJson;
    public int keyCount;
    public GwtGatewayKeyGeneration() { }
}
