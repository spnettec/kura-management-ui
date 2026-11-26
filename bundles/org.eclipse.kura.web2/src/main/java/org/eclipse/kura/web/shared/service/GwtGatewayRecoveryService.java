/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.RemoteService;
import com.google.gwt.user.client.rpc.RemoteServiceRelativePath;

@RequiredPermissions(KuraPermission.ADMIN)
@RemoteServiceRelativePath("gatewayRecovery")
public interface GwtGatewayRecoveryService extends RemoteService {
    String getRecoveryInfo(GwtXSRFToken token) throws GwtKuraException;
}
