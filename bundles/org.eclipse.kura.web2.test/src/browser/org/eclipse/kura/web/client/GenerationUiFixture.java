/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client;

import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.user.client.ui.RootPanel;
import org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi;

/** Browser fixture only: production widget, actual GWT RPC; server supplies synthetic Root replies. */
public final class GenerationUiFixture implements EntryPoint {
    @Override public void onModuleLoad() {
        GatewayKeyGenerationUi widget = new GatewayKeyGenerationUi(); RootPanel.get().add(widget);
        widget.enableForAdmin(); widget.refresh(); widget.recoveryAvailable(true);
    }
}
