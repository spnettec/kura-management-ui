/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client;

import java.util.ArrayList;
import java.util.Collections;

import org.eclipse.kura.web.client.ui.ServicesUi;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;

import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.event.dom.client.ClickHandler;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Button;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.RootPanel;

/** A real ServicesUi backed only by this page's in-memory component. */
public final class ServicesBrowser implements EntryPoint, ServicesUi.Backend {
    private final FlowPanel panel = new FlowPanel();
    private final Label status = new Label();
    private final Label failure = new Label();
    private String value = "initial";
    private int revision = 1;
    private int attempts;
    private int accepted;
    private boolean loseReply;

    // RequestQueue uses the shell's shared wait dialog even for a local provider.
    private static native void initWaitDialog() /*-{
        @org.eclipse.kura.web.client.ui.EntryClassUi::initWaitModal()();
    }-*/;

    @Override public void onModuleLoad() {
        initWaitDialog();
        FailureHandler.setBackend((title, message, stackTrace) -> this.failure.setText(message));
        RootPanel page = RootPanel.get();
        page.add(new Button("Remote update", (ClickHandler) e -> {
            this.value = "remote-value";
            this.revision++;
        }));
        page.add(new Button("Reload configuration", (ClickHandler) e -> reload()));
        page.add(new Button("Next result unknown", (ClickHandler) e -> this.loseReply = true));
        page.add(this.status);
        page.add(this.failure);
        page.add(this.panel);
        refreshCounts();
        reload();
    }

    private void refreshCounts() {
        this.status.setText("attempts=" + this.attempts + " accepted=" + this.accepted);
    }

    private void reload() {
        this.failure.setText("");
        this.panel.clear();
        ServicesUi editor = new ServicesUi(current());
        editor.setBackend(this);
        this.panel.add(editor);
    }

    private GwtConfigComponent current() {
        GwtConfigComponent component = new GwtConfigComponent();
        component.setComponentId("fixture.pid");
        component.setComponentName("Fixture");
        component.setComponentDescription("Fixture");
        String id = "0000000000000000000000000000000000000000000000000000000000000000"
                + Integer.toHexString(this.revision);
        component.setConfigurationRevision(id.substring(id.length() - 64));
        GwtConfigParameter text = new GwtConfigParameter();
        text.setId("value");
        text.setName("Value");
        text.setDescription("Current value");
        text.setCardinality(0);
        text.setType(GwtConfigParameterType.STRING);
        text.setRequired(true);
        text.setValue(this.value);
        component.setParameters(new ArrayList<>(Collections.singletonList(text)));
        return component;
    }

    @Override public void readComponentConfiguration(GwtXSRFToken token, String pid,
            AsyncCallback<GwtConfigComponent> callback) {
        callback.onSuccess(current());
    }

    @Override public void updateComponentConfiguration(GwtXSRFToken token, GwtConfigComponent change,
            AsyncCallback<Void> callback) {
        this.attempts++;
        if (!current().getConfigurationRevision().equals(change.getConfigurationRevision())) {
            refreshCounts();
            callback.onFailure(new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT));
            return;
        }
        this.value = change.getParameters().get(0).getValue();
        this.revision++;
        this.accepted++;
        refreshCounts();
        if (this.loseReply) {
            this.loseReply = false;
            callback.onFailure(new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN));
        } else {
            callback.onSuccess(null);
        }
    }

    @Override public void deleteFactoryConfiguration(GwtXSRFToken token, String pid, String revision,
            AsyncCallback<Void> callback) {
        callback.onFailure(new UnsupportedOperationException());
    }
}
