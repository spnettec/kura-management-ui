/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client;
import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.user.client.ui.RootPanel;
import org.eclipse.kura.web.client.ui.security.GatewayKeyAdmissionUi;
/** New metadata-only fixture. Human session and Root authority are synthetic. */
public final class AdmissionUiFixture implements EntryPoint {
    @Override public void onModuleLoad() { GatewayKeyAdmissionUi widget=new GatewayKeyAdmissionUi();RootPanel.get().add(widget);widget.enableForAdmin();widget.refresh(); }
}
