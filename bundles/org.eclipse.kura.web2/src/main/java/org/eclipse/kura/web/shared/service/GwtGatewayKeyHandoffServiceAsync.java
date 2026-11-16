/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import java.util.List;
import com.google.gwt.user.client.rpc.AsyncCallback;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;

public interface GwtGatewayKeyHandoffServiceAsync {
    void createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest request, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void getHandoff(GwtXSRFToken token, String handoffId, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void getHandoffToken(GwtXSRFToken token, String handoffId, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void listHandoffs(GwtXSRFToken token, AsyncCallback<List<GwtGatewayKeyHandoff>> callback);
}
