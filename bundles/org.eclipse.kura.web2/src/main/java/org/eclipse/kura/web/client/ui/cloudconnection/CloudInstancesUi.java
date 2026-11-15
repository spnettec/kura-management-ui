/*******************************************************************************
 * Copyright (c) 2016, 2021 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.web.client.ui.cloudconnection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import java.util.stream.Collectors;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.AlertDialog;
import org.eclipse.kura.web.client.ui.AlertDialog.ConfirmListener;
import org.eclipse.kura.web.client.ui.validator.GwtValidators;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.PidTextBox;
import org.eclipse.kura.web.client.util.request.RequestContext;
import org.eclipse.kura.web.client.util.request.RequestQueue;
import org.eclipse.kura.web.shared.model.GwtCloudComponentFactories;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry.GwtCloudConnectionType;
import org.eclipse.kura.web.shared.model.GwtCloudEntry;
import org.eclipse.kura.web.shared.model.GwtCloudPubSubEntry;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionService;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.Icon;
import org.gwtbootstrap3.client.ui.ListBox;
import org.gwtbootstrap3.client.ui.Modal;
import org.gwtbootstrap3.client.ui.TextArea;
import org.gwtbootstrap3.client.ui.TextBox;
import org.gwtbootstrap3.client.ui.Well;
import org.gwtbootstrap3.client.ui.form.validator.RegExValidator;
import org.gwtbootstrap3.client.ui.gwt.CellTable;

import com.google.gwt.cell.client.Cell.Context;
import com.google.gwt.core.client.GWT;
import com.google.gwt.safehtml.shared.SafeHtmlBuilder;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.cellview.client.TextColumn;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;
import com.google.gwt.view.client.ListDataProvider;
import com.google.gwt.view.client.SingleSelectionModel;

public class CloudInstancesUi extends Composite {

    private static final String STATUS_TABLE_ROW = "status-table-row";
    private static final int REFRESH_DELAY_MS = 2000;
    private static CloudConnectionsUiUiBinder uiBinder = GWT.create(CloudConnectionsUiUiBinder.class);
    private static final Messages MSGS = GWT.create(Messages.class);

    private final SingleSelectionModel<GwtCloudEntry> selectionModel = new SingleSelectionModel<>();
    private final ListDataProvider<GwtCloudEntry> cloudServicesDataProvider = new ListDataProvider<>();
    private final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);
    private final GwtCloudConnectionServiceAsync gwtCloudConnection = GWT.create(GwtCloudConnectionService.class);

    private final CloudConnectionsUi cloudServicesUi;
    private final Set<String> uncertainDeletionPids = new HashSet<>();
    private boolean creationOutcomeUnknown;
    private String pubSubParentPid;
    private String pubSubParentRevision;

    interface CloudConnectionsUiUiBinder extends UiBinder<Widget, CloudInstancesUi> {
    }

    private static final Comparator<GwtCloudEntry> CLOUD_ENTRY_COMPARATOR = (o1, o2) -> o1.getPid()
            .compareTo(o2.getPid());

    @UiField
    Well connectionsWell;
    @UiField
    Button connectionRefresh;
    @UiField
    Button newConnection;
    @UiField
    Button newPubSub;
    @UiField
    Button deleteConnection;
    @UiField
    Button statusConnectDisconnect;
    @UiField
    Button btnCreateComp;
    @UiField
    Button btnCancel;
    @UiField
    Modal newConnectionModal;
    @UiField
    ListBox cloudFactoriesPids;
    @UiField
    PidTextBox cloudConnectionPid;
    @UiField
    TextBox cloudConnectionName;
    @UiField
    TextArea cloudConnectionDesc;
    @UiField
    Icon cloudConnectionPidSpinner;
    @UiField
    Modal newPubSubModal;
    @UiField
    ListBox pubSubFactoriesPids;
    @UiField
    PidTextBox pubSubPid;
    @UiField
    TextBox pubSubName;
    @UiField
    TextArea pubSubDesc;
    @UiField
    Icon pubSubPidSpinner;
    @UiField
    Button btnPubSubCreateComp;
    @UiField
    Button btnPubSubCancel;
    @UiField
    AlertDialog alertDialog;

    Map<String, String> cloudConnectionFactoryPidNames;
    Map<String, List<GwtCloudEntry>> pubSubFactoryEntries;

    @UiField
    CellTable<GwtCloudEntry> connectionsGrid = new CellTable<>();
    private GwtCloudComponentFactories cloudComponentFactories;

    public CloudInstancesUi(final CloudConnectionsUi cloudServicesUi) {
        initWidget(uiBinder.createAndBindUi(this));
        this.cloudServicesUi = cloudServicesUi;

        this.connectionsGrid.setSelectionModel(this.selectionModel);

        this.btnCreateComp.addClickHandler(event -> createCloudConnectionServiceFactory());

        this.btnPubSubCreateComp.addClickHandler(event -> createPubSub());

        this.selectionModel.addSelectionChangeHandler(event -> {
            Object selected = getSelectedObject();
            boolean isEndpoint = false;
            boolean isConnection = false;

            if (selected instanceof GwtCloudConnectionEntry) {
                GwtCloudConnectionEntry cloudConnection = (GwtCloudConnectionEntry) selected;
                isEndpoint = true;
                isConnection = cloudConnection.getConnectionType() == GwtCloudConnectionType.CONNECTION;
            }

            GwtCloudEntry selectedEntry = getSelectedObject();
            this.deleteConnection.setEnabled(selectedEntry != null
                    && !this.uncertainDeletionPids.contains(selectedEntry.getPid()));
            this.newPubSub.setEnabled(isEndpoint && !this.creationOutcomeUnknown);
            this.statusConnectDisconnect.setEnabled(isConnection);
            this.cloudServicesUi.onSelectionChange();
        });

        this.cloudFactoriesPids.addChangeHandler(event -> {
            final String factoryPid = this.cloudFactoriesPids.getSelectedValue();
            getSuggestedCloudConnectionPid(factoryPid);
        });

        this.pubSubFactoriesPids.addChangeHandler(event -> {
            final String factoryPid = this.pubSubFactoriesPids.getSelectedValue();
            getSuggestedCloudPubSubPid(factoryPid);
        });

        initConnectionButtons();

        initConnectionsTable();
    }

    public void setData(final List<GwtCloudEntry> data) {

        final List<GwtCloudEntry> cloudConnections = new ArrayList<>();
        final Map<String, List<GwtCloudEntry>> groupedPubSub = new HashMap<>();

        for (final GwtCloudEntry entry : data) {
            if (entry instanceof GwtCloudConnectionEntry) {
                cloudConnections.add(entry);
                groupedPubSub.put(entry.getPid(), new ArrayList<>());
                continue;
            }

            final GwtCloudPubSubEntry pubSub = (GwtCloudPubSubEntry) entry;

            List<GwtCloudEntry> entries = groupedPubSub.get(pubSub.getCloudConnectionPid());

            if (entries != null) {
                entries.add(pubSub);
            }
        }

        cloudConnections.sort(CLOUD_ENTRY_COMPARATOR);

        final List<GwtCloudEntry> providerList = this.cloudServicesDataProvider.getList();

        providerList.clear();
        for (final GwtCloudEntry entry : cloudConnections) {
            providerList.add(entry);

            final List<GwtCloudEntry> pubSubs = groupedPubSub.get(entry.getPid());

            if (pubSubs != null) {
                pubSubs.sort(CLOUD_ENTRY_COMPARATOR);
                providerList.addAll(pubSubs);
            }
        }

        refresh();
    }

    public void setFactoryInfo(final GwtCloudComponentFactories factories) {
        this.cloudComponentFactories = factories;
        this.cloudConnectionFactoryPidNames = factories.getCloudConnectionFactoryPidNames();

        this.pubSubFactoryEntries = new HashMap<>();

        for (final GwtCloudEntry pubSubEntry : factories.getPubSubFactories()) {
            final String factoryPid = pubSubEntry.getFactoryPid();

            this.pubSubFactoryEntries.computeIfAbsent(factoryPid, p -> new ArrayList<>()).add(pubSubEntry);
        }
    }

    public boolean setStatus(final String pid, final GwtCloudConnectionEntry.GwtCloudConnectionState state) {
        final List<GwtCloudEntry> entries = this.cloudServicesDataProvider.getList();

        for (final GwtCloudEntry entry : entries) {
            if (pid.equals(entry.getPid()) && entry instanceof GwtCloudConnectionEntry) {

                final GwtCloudConnectionEntry connEntry = (GwtCloudConnectionEntry) entry;

                connEntry.setState(state);
                this.connectionsGrid.redraw();
                return true;
            }
        }

        return false;
    }

    public int getTableSize() {
        return this.cloudServicesDataProvider.getList().size();
    }

    public void setVisibility(boolean isVisible) {
        this.connectionsGrid.setVisible(isVisible);
    }

    public GwtCloudEntry getSelectedObject() {
        GwtCloudEntry selectedCloudEntry = this.selectionModel.getSelectedObject();
        if (selectedCloudEntry == null && !this.cloudServicesDataProvider.getList().isEmpty()) {
            GwtCloudEntry firstEntry = this.cloudServicesDataProvider.getList().get(0);
            this.selectionModel.setSelected(firstEntry, true);
        }
        return this.selectionModel.getSelectedObject();
    }

    public GwtCloudEntry getObjectAfterSelection() {
        final List<GwtCloudEntry> entries = this.cloudServicesDataProvider.getList();

        final int index = entries.indexOf(getSelectedObject());

        if (index == -1) {
            return null;
        }

        final int nextIndex = index + 1;

        if (nextIndex >= entries.size()) {
            return null;
        }

        return entries.get(nextIndex);
    }

    public void setSelected(GwtCloudEntry cloudEntry) {
        this.selectionModel.setSelected(cloudEntry, true);
    }

    private void initConnectionButtons() {
        this.connectionRefresh.addClickHandler(event -> this.cloudServicesUi.refresh());

        this.newConnection.addClickHandler(event -> showNewConnectionModal());

        this.newPubSub.addClickHandler(event -> {
            final GwtCloudEntry entry = getSelectedObject();

            if (!(entry instanceof GwtCloudConnectionEntry)) {
                return;
            }

            showNewPubSubModal(((GwtCloudConnectionEntry) entry).getCloudConnectionFactoryPid());
        });

        this.deleteConnection.addClickHandler(event -> {

            if (getSelectedObject() instanceof GwtCloudConnectionEntry
                    && getObjectAfterSelection() instanceof GwtCloudPubSubEntry) {
                this.alertDialog.show(MSGS.cannotDeleteConnection(), AlertDialog.Severity.ALERT,
                        (ConfirmListener) null);
                return;
            }

            if (getTableSize() > 0) {
                showDeleteModal();
            }
        });

        this.statusConnectDisconnect.addClickHandler(event -> {
            GwtCloudEntry selection = this.selectionModel.getSelectedObject();
            final String selectedCloudServicePid = selection.getPid();
            connectDisconnectDataService(selectedCloudServicePid);
        });
    }

    private void initConnectionsTable() {

        initPidColumn();

        initTypeColumn();

        initCloudConnectionStatusColumn();

        initCloudConnectionFactoryPidColumn();

        this.cloudServicesDataProvider.addDataDisplay(this.connectionsGrid);
    }

    private void initPidColumn() {

        TextColumn<GwtCloudEntry> col = new TextColumn<GwtCloudEntry>() {

            @Override
            public String getValue(GwtCloudEntry object) {
                final String pid = object.getPid();
                final String cloudName = object.getCloudName();
                final String name = object.getName();

                if (object instanceof GwtCloudPubSubEntry) {
                    return " -> " + getNameOrPid(name, pid);
                } else {
                    return getNameOrPid(cloudName, pid);
                }
            }

            @Override
            public void render(Context context, GwtCloudEntry object, SafeHtmlBuilder sb) {
                final String pid = object.getPid();
                final String cloudName = object.getCloudName();
                final String name = object.getName();

                if (object instanceof GwtCloudPubSubEntry) {

                    final String iconStyle = ((GwtCloudPubSubEntry) object)
                            .getType() == GwtCloudPubSubEntry.Type.PUBLISHER ? "fa-arrow-up" : "fa-arrow-down";

                    sb.append(() -> "&ensp;<i class=\"fa assets-status-icon " + iconStyle + "\"></i>"
                            + getNameOrPid(name, pid));
                } else {
                    sb.append(() -> "<i class=\"fa assets-status-icon fa-cloud\"></i>" + getNameOrPid(cloudName, pid));
                }
            }
        };
        col.setCellStyleNames(STATUS_TABLE_ROW);
        this.connectionsGrid.addColumn(col, MSGS.connectionCloudConnectionPidHeader());

    }

    private String getNameOrPid(String name, String pid) {
        String value = name;
        if (value == null) {
            value = pid;
        } else if (!value.equals(pid)) {
            value = value + "(" + pid + ")";
        }
        return value;
    }

    private void initTypeColumn() {

        TextColumn<GwtCloudEntry> col = new TextColumn<GwtCloudEntry>() {

            @Override
            public String getValue(GwtCloudEntry object) {

                if (object instanceof GwtCloudConnectionEntry) {
                    return MSGS.cloudConnection();
                }

                return ((GwtCloudPubSubEntry) object).getType() == GwtCloudPubSubEntry.Type.PUBLISHER ? MSGS.publisher()
                        : MSGS.subscriber();
            }

        };
        col.setCellStyleNames(STATUS_TABLE_ROW);
        this.connectionsGrid.addColumn(col, MSGS.typeLabel());

    }

    private void initCloudConnectionStatusColumn() {

        TextColumn<GwtCloudEntry> col = new TextColumn<GwtCloudEntry>() {

            @Override
            public String getValue(GwtCloudEntry object) {

                if (!(object instanceof GwtCloudConnectionEntry)) {
                    return "";
                }

                final GwtCloudConnectionEntry entry = (GwtCloudConnectionEntry) object;

                switch (entry.getState()) {
                case UNREGISTERED:
                    return MSGS.unregistered();
                case CONNECTED:
                    return MSGS.connected();
                case DISCONNECTED:
                    return MSGS.disconnected();
                default:
                    return entry.getState().toString();
                }
            }

            @Override
            public String getCellStyleNames(Context context, GwtCloudEntry object) {
                final String defaultStyle = STATUS_TABLE_ROW;

                if (!(object instanceof GwtCloudConnectionEntry)) {
                    return defaultStyle;
                }

                final GwtCloudConnectionEntry entry = (GwtCloudConnectionEntry) object;

                switch (entry.getState()) {
                case CONNECTED:
                    return defaultStyle + " text-success";
                case DISCONNECTED:
                    return defaultStyle + " text-danger";
                default:
                    return defaultStyle;
                }
            }
        };

        this.connectionsGrid.addColumn(col, MSGS.netIPv4Status());

    }

    private void initCloudConnectionFactoryPidColumn() {

        TextColumn<GwtCloudEntry> col = new TextColumn<GwtCloudEntry>() {

            @Override
            public String getValue(GwtCloudEntry object) {
                String factoryName = object.getFactoryName();
                if (factoryName == null) {
                    if (object instanceof GwtCloudConnectionEntry)
                        factoryName = ((GwtCloudConnectionEntry) object).getCloudConnectionFactoryPid();
                    else
                        factoryName = object.getFactoryPid();
                }

                return factoryName;
            }
        };
        col.setCellStyleNames(STATUS_TABLE_ROW);
        this.connectionsGrid.addColumn(col, MSGS.connectionCloudConnectionFactoryPidHeader());

    }

    private void createPubSub() {
        if (this.creationOutcomeUnknown || this.pubSubParentPid == null || this.pubSubParentRevision == null) { return; }
        final String pid = this.pubSubPid.getPid(); final String name = this.pubSubName.getText();
        final String description = this.pubSubDesc.getText(); final String factory = this.pubSubFactoriesPids.getSelectedValue();
        final String parent = this.pubSubParentPid, revision = this.pubSubParentRevision;
        this.newPubSubModal.hide();
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context.callback(token ->
                this.gwtCloudConnection.createPubSubInstanceIfUnchanged(token, pid, factory, parent, name, description, revision,
                        context.callback(new AsyncCallback<Void>() {
                            @Override public void onFailure(Throwable failure) { handleCreationFailure(failure); }
                            @Override public void onSuccess(Void result) {
                                context.defer(REFRESH_DELAY_MS, CloudInstancesUi.this.cloudServicesUi::refresh);
                            }
                        })))));
    }

    private void handleCreationFailure(Throwable failure) {
        if (FailureHandler.isConfigurationOutcomeUnknown(failure)) {
            this.creationOutcomeUnknown = true;
            this.newConnection.setEnabled(false); this.newPubSub.setEnabled(false);
            this.btnCreateComp.setEnabled(false); this.btnPubSubCreateComp.setEnabled(false);
        }
        FailureHandler.handleConfigurationWriteFailure(failure);
    }

    public void refreshActionAvailability() {
        GwtCloudEntry selection = getSelectedObject();
        if (selection == null) { this.deleteConnection.setEnabled(false); this.newPubSub.setEnabled(false); return; }
        boolean connection = selection instanceof GwtCloudConnectionEntry;
        boolean ready = connection ? !this.cloudServicesUi.getDisplayedStackRevisions(
                ((GwtCloudConnectionEntry) selection).getCloudConnectionFactoryPid(), selection.getPid()).isEmpty()
                : this.cloudServicesUi.getDisplayedConfiguration(selection.getPid()) != null;
        this.deleteConnection.setEnabled(ready && !this.uncertainDeletionPids.contains(selection.getPid()));
        this.newPubSub.setEnabled(connection && ready && !this.creationOutcomeUnknown
                && !this.uncertainDeletionPids.contains(selection.getPid()));
    }

    private void deletePubSub(final String pid, final String revision) {
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context.callback(token ->
                this.gwtCloudConnection.deletePubSubInstanceIfUnchanged(token, pid, revision,
                        context.callback(new AsyncCallback<Void>() {
                            @Override public void onFailure(Throwable failure) {
                                if (FailureHandler.isConfigurationOutcomeUnknown(failure)) {
                                    CloudInstancesUi.this.uncertainDeletionPids.add(pid);
                                    GwtCloudEntry current = getSelectedObject();
                                    if (current != null && pid.equals(current.getPid())) {
                                        CloudInstancesUi.this.deleteConnection.setEnabled(false);
                                    }
                                }
                                CloudInstancesUi.this.cloudServicesUi.handleLifecycleWriteFailure(pid, failure);
                            }
                            @Override public void onSuccess(Void result) {
                                context.defer(REFRESH_DELAY_MS, CloudInstancesUi.this.cloudServicesUi::refresh);
                            }
                        })))));
    }

    private void createCloudConnectionServiceFactory() {
        if (this.creationOutcomeUnknown) { return; }
        final String factory = this.cloudFactoriesPids.getSelectedValue(), pid = this.cloudConnectionPid.getPid();
        final String name = this.cloudConnectionName.getText(), description = this.cloudConnectionDesc.getText();
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context.callback(token ->
                this.gwtCloudConnection.createCloudServiceFromFactory(token, factory, pid, name, description,
                        context.callback(new AsyncCallback<Void>() {
                            @Override public void onFailure(Throwable failure) {
                                CloudInstancesUi.this.newConnectionModal.hide(); handleCreationFailure(failure);
                            }
                            @Override public void onSuccess(Void result) {
                                CloudInstancesUi.this.newConnectionModal.hide();
                                context.defer(REFRESH_DELAY_MS, CloudInstancesUi.this.cloudServicesUi::refresh);
                            }
                        })))));
    }

    private void refresh() {
        int size = this.cloudServicesDataProvider.getList().size();
        this.connectionsGrid.setVisibleRange(0, size);
        this.cloudServicesDataProvider.flush();

        if (size > 0) {
            GwtCloudEntry firstEntry = this.cloudServicesDataProvider.getList().get(0);
            this.selectionModel.setSelected(firstEntry, true);
        }
        this.connectionsGrid.redraw();
    }

    private void showNewPubSubModal(final String connectionFactoryPid) {
        GwtCloudEntry selection = getSelectedObject();
        if (selection == null || this.creationOutcomeUnknown) { return; }
        if (this.cloudServicesUi.isDirty()) {
            this.alertDialog.show(MSGS.cloudLifecycleDirty(), AlertDialog.Severity.ALERT, (ConfirmListener) null); return;
        }
        Map<String, String> baseline = this.cloudServicesUi.getDisplayedStackRevisions(connectionFactoryPid, selection.getPid());
        String revision = baseline.get(selection.getPid());
        if (revision == null) { FailureHandler.handle(new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT)); return; }
        this.pubSubParentPid = selection.getPid(); this.pubSubParentRevision = revision;
        this.pubSubFactoriesPids.clear();
        this.pubSubPid.clear();

        final List<GwtCloudEntry> entries = this.pubSubFactoryEntries.get(connectionFactoryPid);

        if (entries == null || entries.isEmpty()) {
            this.alertDialog.show(MSGS.noPubSubFactoriesFound(), AlertDialog.Severity.ALERT, (ConfirmListener) null);
            return;
        }

        for (final GwtCloudEntry entry : entries) {
            this.pubSubFactoriesPids.addItem(entry.getName(), entry.getPid());
        }

        String selectedPubSubPid = CloudInstancesUi.this.pubSubFactoriesPids.getSelectedValue();
        getSuggestedCloudPubSubPid(selectedPubSubPid);

        this.newPubSubModal.show();
    }

    private void showNewConnectionModal() {
        this.cloudConnectionPid.clear();
        this.cloudFactoriesPids.clear();

        this.cloudConnectionFactoryPidNames.entrySet().stream().forEach(entry -> {
            this.cloudFactoriesPids.addItem(entry.getValue(), entry.getKey());
        });
        String selectedFactoryPid = CloudInstancesUi.this.cloudFactoriesPids.getSelectedValue();
        getSuggestedCloudConnectionPid(selectedFactoryPid);
        this.newConnectionModal.show();
    }

    private void connectDisconnectDataService(final String connectionId) {
        RequestQueue.submit(context -> this.gwtXSRFService
                .generateSecurityToken(context.callback(token -> CloudInstancesUi.this.gwtCloudConnection
                        .isConnected(token, connectionId, context.callback(isConnected -> {
                            if (isConnected) {
                                CloudInstancesUi.this.disconnectDataService(connectionId);
                            } else {
                                CloudInstancesUi.this.connectDataService(connectionId);
                            }
                        })))));
    }

    private void connectDataService(final String connectionId) {

        RequestQueue.submit(context -> this.gwtXSRFService
                .generateSecurityToken(context.callback(token -> CloudInstancesUi.this.gwtCloudConnection
                        .connectDataService(token, connectionId, context.<Void>callback()))));
    }

    private void disconnectDataService(final String connectionId) {

        RequestQueue.submit(context -> this.gwtXSRFService
                .generateSecurityToken(context.callback(token -> CloudInstancesUi.this.gwtCloudConnection
                        .disconnectDataService(token, connectionId, context.<Void>callback()))));

    }

    private void deleteConnection(final String factoryPid, final String pid, final Map<String, String> revisions) {
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context.callback(token ->
                this.gwtCloudConnection.deleteCloudServiceFromFactoryIfUnchanged(token, factoryPid, pid, revisions,
                        context.callback(new AsyncCallback<Void>() {
                            @Override public void onFailure(Throwable failure) {
                                if (FailureHandler.isConfigurationOutcomeUnknown(failure)) {
                                    CloudInstancesUi.this.uncertainDeletionPids.addAll(revisions.keySet());
                                    GwtCloudEntry current = getSelectedObject();
                                    if (current != null && pid.equals(current.getPid())) {
                                        CloudInstancesUi.this.deleteConnection.setEnabled(false);
                                        CloudInstancesUi.this.newPubSub.setEnabled(false);
                                    }
                                }
                                CloudInstancesUi.this.cloudServicesUi.handleLifecycleWriteFailure(pid, failure);
                            }
                            @Override public void onSuccess(Void result) {
                                context.defer(REFRESH_DELAY_MS, CloudInstancesUi.this.cloudServicesUi::refresh);
                            }
                        })))));
    }

    private void showDeleteModal() {
        final GwtCloudEntry selection = this.selectionModel.getSelectedObject();
        if (selection == null || this.uncertainDeletionPids.contains(selection.getPid())) { return; }
        if (this.cloudServicesUi.isDirty()) {
            this.alertDialog.show(MSGS.cloudLifecycleDirty(), AlertDialog.Severity.ALERT, (ConfirmListener) null);
            return;
        }
        final String pid = selection.getPid();
        final boolean connection = selection instanceof GwtCloudConnectionEntry;
        final String factoryPid = connection ? ((GwtCloudConnectionEntry) selection).getCloudConnectionFactoryPid() : null;
        final Map<String, String> revisions = connection ? this.cloudServicesUi.getDisplayedStackRevisions(factoryPid, pid) : new HashMap<>();
        final GwtConfigComponent baseline = connection ? null : this.cloudServicesUi.getDisplayedConfiguration(pid);
        if (connection ? revisions.isEmpty() : baseline == null) {
            FailureHandler.handle(new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT));
            return;
        }
        final String revision = baseline == null ? null : baseline.getConfigurationRevision();
        this.alertDialog.show(MSGS.cloudServiceDeleteConfirmation(), () -> {
            if (connection) { deleteConnection(factoryPid, pid, revisions); }
            else { deletePubSub(pid, revision); }
        });
    }

    private void getSuggestedCloudConnectionPid(final String factoryPid) {
        RequestQueue.submit(context -> {
            this.cloudConnectionPid.clear();
            this.cloudConnectionPid.setEnabled(false);
            this.cloudConnectionPidSpinner.setVisible(true);
            this.gwtCloudConnection.findSuggestedCloudServicePid(factoryPid,
                    context.callback(result -> getCloudConnectionPidRegex(context, factoryPid, result)));
        }, false);
    }

    @SuppressWarnings("unchecked")
    private void getCloudConnectionPidRegex(final RequestContext context, final String factoryPid,
            final String example) {
        this.gwtCloudConnection.findCloudServicePidRegex(factoryPid, context.callback(result -> {
            final PidTextBox pidTextBox = CloudInstancesUi.this.cloudConnectionPid;
            pidTextBox.reset();

            String placeholder = null;
            String validationMessage = null;

            if (example != null) {
                placeholder = MSGS.exampleGiven(example);
                validationMessage = MSGS.mustBeLike(example);
            }

            if (result != null) {
                List<String> factoyPidList = this.cloudServicesDataProvider.getList().stream()
                        .map(GwtCloudEntry::getPid).collect(Collectors.toList());

                pidTextBox.setValidators(new RegExValidator(result, validationMessage),
                        GwtValidators.notInList(factoyPidList, MSGS.newConnectionServicePIDUsed()));

            } else {
                pidTextBox.setValidators();
            }

            pidTextBox.addKeyUpHandler(event -> pidTextBox.validate());

            pidTextBox.setPlaceholder(placeholder);
            pidTextBox.setEnabled(true);
            this.cloudConnectionPidSpinner.setVisible(false);
        }));
    }

    @SuppressWarnings("unchecked")
    private void getSuggestedCloudPubSubPid(final String pubSubPid) {
        this.pubSubPid.clear();
        this.pubSubPid.setEnabled(false);
        this.pubSubPid.setVisible(true);

        final List<GwtCloudEntry> providerList = this.cloudComponentFactories.getPubSubFactories();

        for (final GwtCloudEntry entry : providerList) {
            if (pubSubPid.equals(entry.getPid())) {
                String example = entry.getDefaultFactoryPid();
                String regex = entry.getDefaultFactoryPidRegex();

                String placeholder = null;
                String validationMessage = null;
                if (example != null) {
                    placeholder = MSGS.exampleGiven(example);
                    validationMessage = MSGS.mustBeLike(example);
                }

                final PidTextBox pidTextBox = CloudInstancesUi.this.pubSubPid;
                pidTextBox.reset();
                if (regex != null) {
                    pidTextBox.setValidators(new RegExValidator(regex, validationMessage));
                } else {
                    pidTextBox.setValidators();
                }

                pidTextBox.setPlaceholder(placeholder);
                pidTextBox.setEnabled(true);
                this.pubSubPidSpinner.setVisible(false);
            }
        }
    }
}