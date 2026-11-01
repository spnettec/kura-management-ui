/*******************************************************************************
 * Copyright (c) 2011, 2022 Eurotech and/or its affiliates and others
 * 
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 * 
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.web.client.ui.network;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.AlertDialog;
import org.eclipse.kura.web.client.ui.EntryClassUi;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetworkTransaction;
import org.eclipse.kura.web.shared.model.GwtSession;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtNetworkService;
import org.eclipse.kura.web.shared.service.GwtNetworkServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Alert;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.Modal;
import org.gwtbootstrap3.client.ui.html.Text;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.Random;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.CheckBox;

public class NetworkButtonBarUi extends Composite {

    private static NetworkButtonBarUiUiBinder uiBinder = GWT.create(NetworkButtonBarUiUiBinder.class);
    private static final Logger logger = Logger.getLogger(NetworkButtonBarUi.class.getSimpleName());

    interface NetworkButtonBarUiUiBinder extends UiBinder<Widget, NetworkButtonBarUi> {
    }

    private final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);
    private final GwtNetworkServiceAsync gwtNetworkService = GWT.create(GwtNetworkService.class);

    private static final Messages MSGS = GWT.create(Messages.class);

    GwtSession session;
    NetworkInterfacesTableUi table;
    NetworkTabsUi tabs;

    @UiField
    Button apply;
    @UiField
    Button reset;
    @UiField
    Button refresh;

    @UiField
    Modal incompleteFieldsModal;
    @UiField
    Alert incompleteFields;
    @UiField
    Text incompleteFieldsText;
    @UiField
    AlertDialog alertDialog;
    @UiField FlowPanel transactionPanel;
    @UiField Label transactionStatus;
    @UiField CheckBox pathVerified;
    @UiField Button confirmTransaction;
    @UiField Button rollbackTransaction;
    @UiField Button queryTransaction;
    private GwtNetworkTransaction transaction;
    private boolean busy;
    private boolean uncertain;
    private boolean polling;
    private boolean dirty;
    private int generation;
    private boolean uncertainPrepare;
    private String previousTransactionId;
    private String failureCode;
    private boolean observationUnavailable;
    private final Timer transactionTimer = new Timer() {
        @Override public void run() { if (isNetplan() || transaction != null || uncertain) { queryTransaction(); } }
    };

    public NetworkButtonBarUi(GwtSession currentSession, NetworkTabsUi tabsPanel, NetworkInterfacesTableUi interfaces) {
        initWidget(uiBinder.createAndBindUi(this));
        this.session = currentSession;
        this.table = interfaces;
        this.tabs = tabsPanel;
        initButtons();
        initModal();
        this.pathVerified.setText(MSGS.netplanPathVerified());
        this.confirmTransaction.setText(MSGS.netplanConfirm());
        this.rollbackTransaction.setText(MSGS.netplanRollback());
        this.queryTransaction.setText(MSGS.netplanQuery());
        this.pathVerified.addValueChangeHandler(event -> renderTransaction());
        this.confirmTransaction.addClickHandler(event -> transactionAction(true));
        this.rollbackTransaction.addClickHandler(event -> transactionAction(false));
        this.queryTransaction.addClickHandler(event -> queryTransaction());
    }

    private void initButtons() {
        initApplyButton();
        initResetButton();
        initRefreshButton();
    }

    public void setButtonsDirty(boolean dirty) {
        this.dirty = dirty;
        boolean writable = !isNetplan() || Boolean.TRUE.equals(selected().get("netplan.writable"));
        this.apply.setEnabled(dirty && writable && !blocked());
        this.reset.setEnabled(dirty && !blocked());
        this.refresh.setEnabled(!this.busy);
    }

    protected void initResetButton() {
        this.reset.setText(MSGS.reset());
        this.reset.setEnabled(false);
        this.reset.addClickHandler(event -> NetworkButtonBarUi.this.table.reset());
    }

    protected void initRefreshButton() {
        this.refresh.setText(MSGS.refresh());
        this.refresh.setEnabled(true);
        this.refresh.addClickHandler(event -> NetworkButtonBarUi.this.table.refresh());
    }

    protected void initApplyButton() {
        this.apply.setText(MSGS.apply());
        this.apply.setEnabled(false);
        this.apply.addClickHandler(event -> {
            if (!NetworkButtonBarUi.this.tabs.visibleTabs.isEmpty() && NetworkButtonBarUi.this.tabs.isValid()) {
                GwtNetInterfaceConfig prevNetIf = NetworkButtonBarUi.this.table.selectionModel.getSelectedObject();
                final GwtNetInterfaceConfig updatedNetIf = NetworkButtonBarUi.this.tabs.getUpdatedInterface();

                // submit updated netInterfaceConfig and priorities
                if (prevNetIf != null && prevNetIf.equals(updatedNetIf)) {
                    NetworkButtonBarUi.this.table.reset();
                    NetworkButtonBarUi.this.apply.setEnabled(false);
                } else {
                    alertDialog.show(MSGS.confirm(), MSGS.netConfigChangeConfirm(), AlertDialog.Severity.INFO,
                            confirmed -> {
                                if (confirmed) {
                                    EntryClassUi.showWaitModal();
                                    updateNetConfiguration(updatedNetIf);
                                }
                            }, new String[] { MSGS.netConfigConsoleUnavailable(), MSGS.netConfigURLChange() });

                }
            } else {
                logger.log(Level.FINER, MSGS.information() + ": " + MSGS.deviceConfigError());
                NetworkButtonBarUi.this.incompleteFieldsModal.show();
            }
        });
    }

    private void updateNetConfiguration(final GwtNetInterfaceConfig updatedNetIf) {
        if (Boolean.TRUE.equals(updatedNetIf.get("netplan.active"))) {
            prepareTransaction(updatedNetIf);
            return;
        }
        this.tabs.setDirty(false);
        this.gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

            @Override
            public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();
                FailureHandler.handle(ex, NetworkButtonBarUi.class.getSimpleName());
            }

            @Override
            public void onSuccess(GwtXSRFToken token) {
                NetworkButtonBarUi.this.gwtNetworkService.updateNetInterfaceConfigurations(token, updatedNetIf,
                        new AsyncCallback<Void>() {

                            @Override
                            public void onFailure(Throwable ex) {
                                EntryClassUi.hideWaitModal();
                                FailureHandler.handle(ex, NetworkButtonBarUi.class.getSimpleName());
                            }

                            @Override
                            public void onSuccess(Void result) {
                                EntryClassUi.hideWaitModal();
                                NetworkButtonBarUi.this.tabs.setDirty(false);
                                NetworkButtonBarUi.this.table.reset();
                                NetworkButtonBarUi.this.tabs.refresh();
                                NetworkButtonBarUi.this.apply.setEnabled(false);
                            }

                        });
            }

        });
    }

    private GwtNetInterfaceConfig selected() { return this.table.selectionModel.getSelectedObject(); }
    private boolean isNetplan() { return selected() != null && Boolean.TRUE.equals(selected().get("netplan.active")); }
    private boolean blocked() {
        if (this.busy || this.uncertain) { return true; }
        return this.transaction != null && !("COMMITTED".equals(this.transaction.getState())
                || "ROLLED_BACK".equals(this.transaction.getState()) || "FAILED".equals(this.transaction.getState()));
    }
    public void selectionChanged() { setButtonsDirty(this.dirty); renderTransaction(); if (isNetplan()) { queryTransaction(); } }
    @Override protected void onLoad() { super.onLoad(); this.transactionTimer.scheduleRepeating(2000); }
    @Override protected void onUnload() { this.transactionTimer.cancel(); super.onUnload(); }

    private void queryTransaction() {
        if (this.polling || this.busy) { return; }
        this.polling = true;
        final int expected = this.generation;
        this.gwtNetworkService.findNetworkTransaction(new AsyncCallback<GwtNetworkTransaction>() {
            @Override public void onFailure(Throwable error) {
                polling = false;
                if (expected == generation) { observationUnavailable = true; renderTransaction(); }
            }
            @Override public void onSuccess(GwtNetworkTransaction value) {
                polling = false;
                if (expected != generation) { return; }
                observationUnavailable = false;
                boolean wasBlocked = blocked();
                acceptTransaction(value);
                if (value != null && (!uncertainPrepare || !value.getId().equals(previousTransactionId))) {
                    uncertain = false;
                }
                renderTransaction();
                setButtonsDirty(dirty);
                if (wasBlocked && !blocked()) { tabs.setDirty(false); table.reset(); }
            }
        });
    }

    private void acceptTransaction(GwtNetworkTransaction value) {
        if (value == null || this.transaction == null || !value.getId().equals(this.transaction.getId())) {
            this.pathVerified.setValue(false);
        }
        this.transaction = value;
    }

    private String transactionState(String state) {
        if ("PREPARING".equals(state)) { return MSGS.netplanStatePreparing(); }
        if ("APPLYING".equals(state)) { return MSGS.netplanStateApplying(); }
        if ("WAIT_CONFIRM".equals(state)) { return MSGS.netplanStateWaitConfirm(); }
        if ("COMMITTED".equals(state)) { return MSGS.netplanStateCommitted(); }
        if ("ROLLING_BACK".equals(state)) { return MSGS.netplanStateRollingBack(); }
        if ("ROLLED_BACK".equals(state)) { return MSGS.netplanStateRolledBack(); }
        if ("FAILED".equals(state)) { return MSGS.netplanStateFailed(); }
        return state;
    }

    private void renderTransaction() {
        this.transactionPanel.setVisible(isNetplan() || this.transaction != null || this.uncertain);
        if (this.transaction == null) {
            this.transactionStatus.setText(this.uncertain ? MSGS.netplanObservationUnavailable() : MSGS.netplanPreservedFields());
        } else {
            String state = transactionState(this.transaction.getState());
            this.transactionStatus.setText("WAIT_CONFIRM".equals(this.transaction.getState())
                    ? MSGS.netplanTransactionStatus(state, String.valueOf(this.transaction.getRemainingSeconds()))
                    : MSGS.netplanTransactionState(state));
        }
        if (this.observationUnavailable) {
            this.transactionStatus.setText(MSGS.netplanObservationUnavailable());
        }
        if (this.failureCode != null) {
            this.transactionStatus.setText(MSGS.netplanTransactionFailure(this.failureCode) + " " + this.transactionStatus.getText());
        }
        boolean controllable = !this.uncertain && !this.observationUnavailable && this.transaction != null && this.transaction.isControllable()
                && this.transaction.getRemainingSeconds() > 0 && !this.busy;
        this.pathVerified.setVisible(controllable);
        this.confirmTransaction.setEnabled(controllable && this.pathVerified.getValue());
        this.rollbackTransaction.setEnabled(controllable);
        this.queryTransaction.setEnabled(!this.busy && !this.polling);
    }

    private void prepareTransaction(final GwtNetInterfaceConfig config) {
        if (blocked()) { EntryClassUi.hideWaitModal(); return; }
        this.failureCode = null;
        this.busy = true;
        this.uncertainPrepare = true;
        this.previousTransactionId = this.transaction == null ? null : this.transaction.getId();
        this.generation++;
        this.pathVerified.setValue(false);
        setButtonsDirty(this.dirty);
        final String requestId = "gwt-" + (long) com.google.gwt.core.client.Duration.currentTimeMillis()
                + "-" + Random.nextInt(Integer.MAX_VALUE);
        this.gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { transactionFailure(error, false); }
            @Override public void onSuccess(GwtXSRFToken token) {
                gwtNetworkService.prepareNetworkTransaction(token, requestId, config, 120, writeCallback());
            }
        });
    }

    private void transactionAction(final boolean confirm) {
        if (this.busy || this.transaction == null || !this.transaction.isControllable()
                || (confirm && !this.pathVerified.getValue())) { return; }
        final String id = this.transaction.getId();
        this.uncertainPrepare = false;
        this.failureCode = null;
        this.busy = true;
        this.generation++;
        setButtonsDirty(this.dirty);
        renderTransaction();
        this.gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { transactionFailure(error, false); }
            @Override public void onSuccess(GwtXSRFToken token) {
                if (confirm) { gwtNetworkService.confirmNetworkTransaction(token, id, writeCallback()); }
                else { gwtNetworkService.rollbackNetworkTransaction(token, id, writeCallback()); }
            }
        });
    }

    private AsyncCallback<GwtNetworkTransaction> writeCallback() {
        return new AsyncCallback<GwtNetworkTransaction>() {
            @Override public void onFailure(Throwable error) { transactionFailure(error, true); }
            @Override public void onSuccess(GwtNetworkTransaction value) {
                if (value == null) { transactionFailure(new IllegalStateException("PROTOCOL_MISMATCH"), true); return; }
                busy = false; uncertain = false; acceptTransaction(value);
                EntryClassUi.hideWaitModal();
                renderTransaction(); setButtonsDirty(dirty);
                if (!blocked()) { tabs.setDirty(false); table.reset(); }
            }
        };
    }

    private void transactionFailure(Throwable error, boolean sent) {
        this.busy = false;
        // The server/agent may have accepted a write even if its reply was lost. Observe; never retry here.
        String code = error.getMessage();
        if (code == null || !code.matches("[A-Z_]{1,48}")) { code = "AGENT_UNAVAILABLE"; }
        this.uncertain = sent && !("INVALID_ARGUMENT".equals(code) || "FORBIDDEN".equals(code)
                || "UNSUPPORTED".equals(code) || "CONFLICT".equals(code));
        this.failureCode = code;
        EntryClassUi.hideWaitModal();
        renderTransaction(); setButtonsDirty(this.dirty);
        queryTransaction();
    }

    private void initModal() {
        this.incompleteFieldsModal.setTitle(MSGS.warning());
        this.incompleteFieldsText.setText(MSGS.formWithErrorsOrIncomplete());
    }

}
