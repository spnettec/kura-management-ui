/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.AsyncCallback;

public interface GwtGatewayRecoveryServiceAsync {
    void getRecoveryInfo(GwtXSRFToken token, AsyncCallback<String> callback);
}
