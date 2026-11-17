package org.eclipse.kura.web.client;

import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.user.client.ui.RootPanel;
import org.eclipse.kura.web.client.ui.settings.RemoteManagementTabUi;

/** Production widget and RPC contract; isolated fixture data, no native gateway. */
public final class CsrUiFixture implements EntryPoint {
    @Override public void onModuleLoad() { RootPanel.get().add(new RemoteManagementTabUi()); }
}
