/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;

/** Authorization metadata only; GRANT_RECORDED does not authorize ordinary Core startup.
 * The optional bearer is returned only by explicit authenticated issuance/token reads.
 * Never persist it in the UI, logs, URLs or the sender journal.
 */
public class GwtGatewayKeyHandoff implements Serializable {
    /** Exact missing-original reply only; absence by itself never authorizes a write. */
    public boolean originalNotRecorded;
    private static final long serialVersionUID = 1L;
    public String state;
    public String scope;
    public String resultSource;
    public String error;
    public String handoffId;
    public String operator;
    public String preparationId;
    public String verificationId;
    public String publicationId;
    public String startOperationId;
    public String ringSha256;
    public String cohortSha256;
    public String historySha256;
    public long issuedAt;
    public long expiresAt;
    public boolean mutationWindowOpen;
    public boolean startupAuthorized;
    public String token;

    public GwtGatewayKeyHandoff() { }
}
