/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client;

import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.user.client.ui.RootPanel;
import org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveUi;

/** Production widget. Only this isolated test entrypoint exposes lifecycle controls. */
public final class ArchiveUiFixture implements EntryPoint {
    @Override public void onModuleLoad(){GatewayKeyArchiveUi widget=new GatewayKeyArchiveUi();RootPanel.get().add(widget);widget.enableForAdmin();widget.refresh();controls(widget);}
    private static native void controls(GatewayKeyArchiveUi widget) /*-{
        $wnd.archiveFixtureHide=function(){widget.@org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveUi::setVisible(Z)(false);};
        $wnd.archiveFixtureShow=function(){widget.@org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveUi::setVisible(Z)(true);widget.@org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveUi::refresh()();};
    }-*/;
}
