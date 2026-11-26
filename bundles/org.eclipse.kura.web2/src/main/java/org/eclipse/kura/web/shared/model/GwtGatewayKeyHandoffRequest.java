/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;

/** Fixed operation identities. The operator is obtained from the authenticated server session. */
public class GwtGatewayKeyHandoffRequest implements Serializable {
    private static final long serialVersionUID = 1L;
    public String handoffId;
    public String preparationId;
    public String verificationId;
    public String publicationId;
    public String startOperationId;
    public String ringSha256;
    public String cohortSha256;

    public GwtGatewayKeyHandoffRequest() { }
}
