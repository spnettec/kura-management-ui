/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client;

import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import com.google.gwt.user.client.rpc.AsyncCallback;

/** Only the test module binds this local callback. The fixture makes no RPC calls. */
public final class FixtureToken implements GwtSecurityTokenServiceAsync {
    @Override public void generateSecurityToken(AsyncCallback<GwtXSRFToken> callback) {
        callback.onSuccess(new GwtXSRFToken("fixture-only"));
    }
}
