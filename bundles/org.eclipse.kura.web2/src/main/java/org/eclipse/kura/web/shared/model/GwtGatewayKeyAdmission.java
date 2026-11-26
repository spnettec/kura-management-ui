/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;

/** Public metadata for an original admission attempt. It never authorizes a key writer. */
public class GwtGatewayKeyAdmission implements Serializable {
    private static final long serialVersionUID = 1L;
    public String kind, operationId, state;
    public boolean closeAllowed;
}
