/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.firewall;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.*;
import org.gwtbootstrap3.client.ui.Button;
import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Random;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.CheckBox;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Label;

/** Explicit transaction controls. Polling only reads the retained original outcome. */
public final class FirewallTransactions extends FlowPanel {
    private static final Messages MSGS = GWT.create(Messages.class);
    private final GwtNetworkServiceAsync network = GWT.create(GwtNetworkService.class);
    private final GwtSecurityTokenServiceAsync security = GWT.create(GwtSecurityTokenService.class);
    private final List<Runnable> listeners = new ArrayList<>();
    private final Label status = new Label();
    private final Label note = new Label(MSGS.firewallTransactionHelp());
    private final CheckBox path = new CheckBox(MSGS.firewallPathVerified());
    private final Button confirm = new Button(MSGS.firewallConfirm());
    private final Button rollback = new Button(MSGS.firewallRollback());
    private final Button query = new Button(MSGS.firewallQuery());
    private boolean agent;
    private boolean projectable;
    private boolean busy;
    private boolean querying;
    private boolean uncertain;
    private boolean unavailable;
    private String requestId;
    private GwtNetworkTransaction transaction;
    private String error;
    private final Timer timer = new Timer() {
        @Override public void run() { if (agent || uncertain) { query(); } }
    };
    public FirewallTransactions() {
        setStyleName("firewall-transactions"); add(this.note); add(this.status); add(this.path);
        FlowPanel actions = new FlowPanel(); actions.add(this.confirm); actions.add(this.rollback); actions.add(this.query); add(actions);
        this.path.addValueChangeHandler(event -> render());
        this.confirm.addClickHandler(event -> action(true)); this.rollback.addClickHandler(event -> action(false));
        this.query.addClickHandler(event -> query()); setVisible(false); render();
    }
    FirewallDraft draft() { return new FirewallDraft(this); }
    boolean isAgent() { return this.agent; }
    void observe(Runnable listener) { this.listeners.add(listener); }
    boolean canWrite() { return !this.busy && !this.uncertain && !this.unavailable && !active(); }
    private boolean active() {
        if (this.transaction == null) { return false; }
        String state = this.transaction.getState();
        return !"COMMITTED".equals(state) && !"ROLLED_BACK".equals(state) && !"REJECTED".equals(state);
    }
    @Override protected void onLoad() { super.onLoad(); this.timer.scheduleRepeating(2000); }
    @Override protected void onUnload() { this.timer.cancel(); super.onUnload(); }
    void read(AsyncCallback<GwtFirewallEdit> callback) {
        this.security.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { readFailure(failure); callback.onFailure(failure); }
            @Override public void onSuccess(GwtXSRFToken token) {
                network.findFirewallEdit(token, new AsyncCallback<GwtFirewallEdit>() {
                    @Override public void onFailure(Throwable failure) { readFailure(failure); callback.onFailure(failure); }
                    @Override public void onSuccess(GwtFirewallEdit value) {
                        agent = value != null; projectable = value != null && value.isProjectable(); unavailable = false;
                        if (value != null && requestId == null && !uncertain) { accept(value.getTransaction(), null, false); }
                        note.setText(value != null && !value.isProjectable() ? MSGS.firewallUninitialized() : MSGS.firewallTransactionHelp());
                        render(); callback.onSuccess(value);
                    }
                });
            }
        });
    }
    void prepare(GwtFirewallChange change, Runnable sent, Runnable applied) {
        if (!canWrite()) { return; }
        this.busy = true; this.error = null; render();
        this.security.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { busy = false; error = "NOT_SENT"; render(); FailureHandler.handle(failure); }
            @Override public void onSuccess(GwtXSRFToken token) {
                requestId = "fw-ui-" + Long.toHexString(System.currentTimeMillis()) + "-" + Integer.toHexString(Random.nextInt());
                transaction = null; path.setValue(false); sent.run();
                network.prepareFirewallTransaction(token, requestId, change, writeCallback(requestId, applied));
            }
        });
    }
    private void action(boolean confirmAction) {
        if (this.busy || this.uncertain || this.unavailable || this.transaction == null) { return; }
        if (confirmAction && (!this.transaction.isControllable() || !Boolean.TRUE.equals(this.path.getValue()))) { return; }
        if (!confirmAction && !Boolean.TRUE.equals(this.transaction.get("canRollback"))) { return; }
        String id = this.transaction.getId(); this.busy = true; this.error = null; render();
        this.security.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { busy = false; error = "NOT_SENT"; render(); FailureHandler.handle(failure); }
            @Override public void onSuccess(GwtXSRFToken token) {
                AsyncCallback<GwtNetworkTransaction> callback = writeCallback(requestId, () -> { });
                if (confirmAction) { network.confirmFirewallTransaction(token, id, callback); }
                else { network.rollbackFirewallTransaction(token, id, callback); }
            }
        });
    }
    private AsyncCallback<GwtNetworkTransaction> writeCallback(String expected, Runnable applied) {
        return new AsyncCallback<GwtNetworkTransaction>() {
            @Override public void onFailure(Throwable failure) {
                busy = false; uncertain = true; error = "UNKNOWN"; path.setValue(false); render();
                FailureHandler.handle(failure);
            }
            @Override public void onSuccess(GwtNetworkTransaction value) {
                busy = false; accept(value, expected, true);
                if (!uncertain && value != null && !"REJECTED".equals(value.getState())) { applied.run(); }
                render();
            }
        };
    }
    private void query() {
        if (this.querying || this.busy) { return; }
        this.querying = true;
        final String expected = this.requestId;
        this.network.findFirewallTransaction(expected, new AsyncCallback<GwtNetworkTransaction>() {
            @Override public void onFailure(Throwable failure) { querying = false; readFailure(failure); }
            @Override public void onSuccess(GwtNetworkTransaction value) {
                querying = false; unavailable = false; accept(value, expected, false); render();
            }
        });
    }
    private void readFailure(Throwable failure) { this.unavailable = true; this.path.setValue(false); render(); }
    private void accept(GwtNetworkTransaction value, String expected, boolean mutation) {
        String returned = value == null ? null : value.get("requestId");
        if ((mutation && value == null) || (expected != null && !expected.equals(returned)) || (value != null && value.getState() == null)) {
            this.uncertain = true; this.error = "UNKNOWN"; this.path.setValue(false); return;
        }
        if (value == null && this.uncertain) { return; }
        String previous = this.transaction == null ? null : this.transaction.getId();
        String oldState = this.transaction == null ? null : this.transaction.getState();
        this.transaction = value;
        this.uncertain = value != null && "UNKNOWN".equals(value.getState());
        if (value != null) {
            this.error = value.get("errorCode");
            this.requestId = returned;
            if (!value.getId().equals(previous) || ("WAIT_CONFIRM".equals(value.getState()) && !"WAIT_CONFIRM".equals(oldState))) { this.path.setValue(false); }
            if (!active()) { this.requestId = null; }
        }
    }
    private String stateLabel(String value) {
        if ("WAIT_CONFIRM".equals(value)) { return MSGS.netplanStateWaitConfirm(); }
        if ("PREPARED".equals(value)) { return MSGS.netplanStatePreparing(); }
        if ("CONFIRMING".equals(value)) { return MSGS.firewallStateConfirming(); }
        if ("APPLYING".equals(value)) { return MSGS.netplanStateApplying(); }
        if ("COMMITTED".equals(value)) { return MSGS.netplanStateCommitted(); }
        if ("ROLLED_BACK".equals(value)) { return MSGS.netplanStateRolledBack(); }
        if ("ROLLING_BACK".equals(value)) { return MSGS.netplanStateRollingBack(); }
        if ("REJECTED".equals(value)) { return MSGS.firewallRejected(); }
        if ("RECOVERY_REQUIRED".equals(value)) { return MSGS.firewallRecoveryRequired(); }
        return value;
    }
    private void render() {
        setVisible(this.agent || this.uncertain || this.unavailable);
        if (this.uncertain || this.unavailable) { this.status.setText(MSGS.firewallUnknown()); }
        else if (this.busy) { this.status.setText(MSGS.firewallWorking()); }
        else if (this.transaction == null) { this.status.setText(this.agent && !this.projectable ? MSGS.firewallUninitialized() : MSGS.firewallReady()); }
        else if ("WAIT_CONFIRM".equals(this.transaction.getState())) {
            this.status.setText(MSGS.firewallTransactionStatus(stateLabel(this.transaction.getState()),
                    String.valueOf(this.transaction.getRemainingSeconds())));
        } else { this.status.setText(stateLabel(this.transaction.getState())); }
        if (this.error != null) { this.status.setText(this.status.getText() + " (" + this.error + ")"); }
        boolean available = !this.busy && !this.uncertain && !this.unavailable && this.transaction != null;
        this.confirm.setEnabled(available && this.transaction.isControllable() && Boolean.TRUE.equals(this.path.getValue()));
        this.rollback.setEnabled(available && Boolean.TRUE.equals(this.transaction.get("canRollback")));
        this.path.setEnabled(available && this.transaction.isControllable()); this.query.setEnabled(!this.busy && !this.querying);
        this.listeners.forEach(Runnable::run);
    }
}
