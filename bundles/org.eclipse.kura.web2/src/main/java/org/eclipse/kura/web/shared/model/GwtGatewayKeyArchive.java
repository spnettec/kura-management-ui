/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;

/** Redacted archive metadata. Contains no backup, credential, passphrase or authority bearer. */
public class GwtGatewayKeyArchive implements Serializable {
    private static final long serialVersionUID = 1L;
    public String kind, operationId, action, state, archiveId, reviewSha256, error;
    public boolean privateAttempt, archiveAllowed, continueAllowed, archived;
    public GwtGatewayKeyArchive() { }
}
