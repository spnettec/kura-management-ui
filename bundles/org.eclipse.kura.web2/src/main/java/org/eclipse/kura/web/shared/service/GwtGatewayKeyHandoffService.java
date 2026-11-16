/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import java.util.List;
import com.google.gwt.user.client.rpc.RemoteService;
import com.google.gwt.user.client.rpc.RemoteServiceRelativePath;
import org.eclipse.kura.web.server.Audit;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;

@RequiredPermissions(KuraPermission.ADMIN)
@RemoteServiceRelativePath("gatewayKeyHandoff")
public interface GwtGatewayKeyHandoffService extends RemoteService {
    @Audit(componentName = "UI Gateway Key", description = "Issue fixed-operation handoff authorization")
    GwtGatewayKeyHandoff createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest request) throws GwtKuraException;
    GwtGatewayKeyHandoff getHandoff(GwtXSRFToken token, String handoffId) throws GwtKuraException;
    @Audit(componentName = "UI Gateway Key", description = "Read original handoff credential")
    GwtGatewayKeyHandoff getHandoffToken(GwtXSRFToken token, String handoffId) throws GwtKuraException;
    List<GwtGatewayKeyHandoff> listHandoffs(GwtXSRFToken token) throws GwtKuraException;
}
