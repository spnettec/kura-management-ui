/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import org.eclipse.kura.management.local.GatewayKeyService;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayRecoveryService;

public class GwtGatewayRecoveryServiceImpl extends GatewayKeyRpc implements GwtGatewayRecoveryService {
    private static final long serialVersionUID = 1L;
    @Override public String getRecoveryInfo(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class, GatewayKeyService::getRecoveryInfo);
    }
}
