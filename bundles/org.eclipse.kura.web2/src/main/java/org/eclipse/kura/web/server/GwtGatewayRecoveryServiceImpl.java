/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import org.eclipse.kura.web.server.keybackup.GatewayRecoveryClient;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayRecoveryService;

/** Public certificate metadata, with independent RPC and unchanged key-writer types. */
public class GwtGatewayRecoveryServiceImpl extends OsgiRemoteServiceServlet implements GwtGatewayRecoveryService {
    private static final long serialVersionUID = 1L;
    protected void requireAdmin() {
        requirePermissions(getThreadLocalRequest(), RequiredPermissions.Mode.ALL, new String[] {KuraPermission.ADMIN});
    }
    protected String readInfo() throws Exception { return new GatewayRecoveryClient().call(); }
    @Override public String getRecoveryInfo(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token); requireAdmin();
        try { return readInfo(); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
}
