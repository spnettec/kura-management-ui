/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import java.util.List;
import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Button;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.HTMLPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.ListBox;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Queries original authorization only; the bearer never enters this component. */
public final class GatewayKeyHandoffHistoryUi extends Composite {
    private static final Messages MSGS = GWT.create(Messages.class);
    private final GwtGatewayKeyHandoffServiceAsync service = GWT.create(GwtGatewayKeyHandoffService.class);
    private final GwtSecurityTokenServiceAsync tokens = GWT.create(GwtSecurityTokenService.class);
    private final Button reload = new Button(MSGS.gatewayKeyHandoffHistory()), query = new Button(MSGS.gatewayKeyHandoffQuery());
    private final ListBox selection = new ListBox();
    private final Label status = new Label();
    private final HTMLPanel progress = new HTMLPanel("progress", ""), details = new HTMLPanel("dl", "");
    private boolean enabled, active, busy;
    private int epoch;

    public GatewayKeyHandoffHistoryUi() {
        HTMLPanel panel = new HTMLPanel("section", ""), title = new HTMLPanel("h2", ""), label = new HTMLPanel("label", "");
        title.getElement().setInnerText(MSGS.gatewayKeyHandoffTitle());
        Label help = new Label(MSGS.gatewayKeyHandoffHelp()); String hint = HTMLPanel.createUniqueId(); help.getElement().setId(hint);
        String id = HTMLPanel.createUniqueId(); selection.getElement().setId(id);
        label.getElement().setAttribute("for", id); label.getElement().setInnerText(MSGS.gatewayKeyHandoffSelection());
        selection.getElement().setAttribute("aria-describedby", hint);
        selection.getElement().getStyle().setProperty("maxWidth", "100%"); selection.getElement().getStyle().setProperty("minBlockSize", "24px");
        for (Button button : new Button[] {reload, query}) {
            button.getElement().setAttribute("type", "button"); button.getElement().getStyle().setProperty("minBlockSize", "24px");
        }
        status.getElement().setAttribute("role", "status"); status.getElement().setAttribute("aria-atomic", "true");
        progress.getElement().setAttribute("aria-label", MSGS.gatewayKeyHandoffLoading());
        details.getElement().getStyle().setProperty("overflowWrap", "anywhere");
        panel.add(title); panel.add(help); panel.add(reload); panel.add(label); panel.add(selection); panel.add(query);
        panel.add(progress); panel.add(status); panel.add(details);
        reload.addClickHandler(event -> load()); query.addClickHandler(event -> query());
        selection.addChangeHandler(event -> { epoch++; details.clear(); status.setText(""); render(); });
        initWidget(panel); render();
    }
    public void enableForAdmin() { enabled = true; render(); }
    public void refresh() {
        if (!enabled || !isAttached()) { return; }
        epoch++; active = true; busy = false; selection.clear(); selection.addItem(MSGS.gatewayKeyHandoffSelection(), "");
        details.clear(); status.setText(""); render();
    }
    @Override protected void onDetach() { epoch++; active = false; busy = false; details.clear(); status.setText(""); super.onDetach(); }
    private boolean live(int generation) { return enabled && active && isAttached() && generation == epoch; }
    private void render() {
        reload.setEnabled(enabled && active && !busy); query.setEnabled(enabled && active && !busy && GatewayKeyInputs.id(selection.getSelectedValue()));
        selection.setEnabled(enabled && active && !busy); progress.setVisible(busy); details.setVisible(details.getElement().hasChildNodes());
    }
    @FunctionalInterface private interface Action { void run(GwtXSRFToken token); }
    private int begin() { int generation = ++epoch; busy = true; details.clear(); status.setText(""); render(); return generation; }
    private void finish(int generation, String message) {
        if (live(generation)) { busy = false; status.setText(message); render(); }
    }
    private void token(int generation, Action action) {
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); }
            @Override public void onSuccess(GwtXSRFToken token) { if (live(generation)) { action.run(token); } }
        });
    }
    private void load() {
        if (!enabled || !active || busy) { return; }
        int generation = begin(); selection.clear(); selection.addItem(MSGS.gatewayKeyHandoffSelection(), "");
        token(generation, token -> service.listHandoffs(token, new AsyncCallback<List<GwtGatewayKeyHandoff>>() {
            @Override public void onFailure(Throwable failure) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); }
            @Override public void onSuccess(List<GwtGatewayKeyHandoff> rows) {
                if (!live(generation)) { return; }
                if (rows == null || rows.size() > 32) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); return; }
                for (GwtGatewayKeyHandoff row : rows) {
                    if (row == null || !GatewayKeyInputs.id(row.handoffId) || row.token != null) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); return; }
                }
                for (GwtGatewayKeyHandoff row : rows) { selection.addItem(row.handoffId, row.handoffId); }
                finish(generation, rows.isEmpty() ? MSGS.gatewayKeyHandoffEmpty() : MSGS.gatewayKeyHandoffLoaded(Integer.toString(rows.size())));
            }
        }));
    }
    private void query() {
        String id = selection.getSelectedValue(); if (!enabled || !active || busy || !GatewayKeyInputs.id(id)) { return; }
        int generation = begin();
        token(generation, token -> service.getHandoff(token, id, new AsyncCallback<GwtGatewayKeyHandoff>() {
            @Override public void onFailure(Throwable failure) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); }
            @Override public void onSuccess(GwtGatewayKeyHandoff row) {
                if (!live(generation)) { return; }
                if (row == null || !id.equals(row.handoffId) || row.token != null || row.startupAuthorized
                        || !"ORIGINAL_AUTHORIZATION_ONLY".equals(row.scope)) { finish(generation, MSGS.gatewayKeyHandoffUnavailable()); return; }
                if (!"GRANT_RECORDED".equals(row.state) || !"ROOT_ORIGINAL".equals(row.resultSource)) {
                    finish(generation, MSGS.gatewayKeyHandoffUnknown()); return;
                }
                detail(MSGS.gatewayKeyHandoffSelection(), id); detail(MSGS.gatewayKeyHandoffOperator(), row.operator);
                detail(MSGS.gatewayKeyHandoffRing(), row.ringSha256); detail(MSGS.gatewayKeyHandoffCohort(), row.cohortSha256);
                finish(generation, row.mutationWindowOpen ? MSGS.gatewayKeyHandoffRecorded() : MSGS.gatewayKeyHandoffExpired());
            }
        }));
    }
    private void detail(String label, String value) {
        HTMLPanel term = new HTMLPanel("dt", ""), description = new HTMLPanel("dd", "");
        term.getElement().setInnerText(label); description.getElement().setInnerText(value == null ? "" : value);
        details.add(term); details.add(description);
    }
}
