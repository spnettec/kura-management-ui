/*******************************************************************************
 * Copyright (c) 2016, 2022 Eurotech and/or its affiliates and others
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
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.shared.model.GwtCloudStackConfiguration;
import org.eclipse.kura.web.client.util.ConfigurationBaseline;
import org.eclipse.kura.web.client.util.ConfigurationSave;

import org.eclipse.kura.web.client.util.request.RequestQueue;
import org.eclipse.kura.web.shared.FilterUtil;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry;
import org.eclipse.kura.web.shared.model.GwtCloudEntry;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.AsyncCallback;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionService;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionServiceAsync;
import org.eclipse.kura.web.shared.service.GwtComponentService;
import org.eclipse.kura.web.shared.service.GwtComponentServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Anchor;
import org.gwtbootstrap3.client.ui.NavTabs;
import org.gwtbootstrap3.client.ui.TabContent;
import org.gwtbootstrap3.client.ui.TabListItem;
import org.gwtbootstrap3.client.ui.TabPane;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;

public class CloudConnectionConfigurationsUi extends Composite {

    private static CloudServiceConfigurationsUiUiBinder uiBinder = GWT
            .create(CloudServiceConfigurationsUiUiBinder.class);
    private final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);
    private final GwtCloudConnectionServiceAsync gwtCloudService = GWT.create(GwtCloudConnectionService.class);
    private final GwtComponentServiceAsync gwtComponentService = GWT.create(GwtComponentService.class);
    private TabListItem currentlySelectedTab;
    private int selectionGeneration;
    private String displayedEntryPid;
    private GwtCloudStackConfiguration displayedStack;

    interface CloudServiceConfigurationsUiUiBinder extends UiBinder<Widget, CloudConnectionConfigurationsUi> {
    }

    private final CloudConnectionsUi cloudServicesUi;

    @UiField
    TabContent connectionTabContent;
    @UiField
    NavTabs connectionNavtabs;

    public CloudConnectionConfigurationsUi(CloudConnectionsUi cloudServicesUi) {
        initWidget(uiBinder.createAndBindUi(this));
        this.cloudServicesUi = cloudServicesUi;
    }

    public void setDirty(boolean dirty) {
        for (int connectionTabIndex = 0; connectionTabIndex < this.connectionTabContent
                .getWidgetCount(); connectionTabIndex++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(connectionTabIndex);
            for (int paneIndex = 0; paneIndex < pane.getWidgetCount(); paneIndex++) {
                CloudConnectionConfigurationUi serviceConfigUi = (CloudConnectionConfigurationUi) pane
                        .getWidget(paneIndex);
                serviceConfigUi.setDirty(dirty);
            }
        }
    }

    public boolean isDirty() {
        boolean dirty = false;
        for (int connectionTabIndex = 0; connectionTabIndex < this.connectionTabContent
                .getWidgetCount(); connectionTabIndex++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(connectionTabIndex);
            for (int paneIndex = 0; paneIndex < pane.getWidgetCount(); paneIndex++) {
                CloudConnectionConfigurationUi serviceConfigUi = (CloudConnectionConfigurationUi) pane
                        .getWidget(paneIndex);
                boolean dirtyTab = serviceConfigUi.isDirty();
                dirty = dirty || dirtyTab;
            }
        }
        return dirty;
    }

    public CloudConnectionConfigurationUi getDirtyCloudConfiguration() {
        for (int connectionTabIndex = 0; connectionTabIndex < this.connectionTabContent
                .getWidgetCount(); connectionTabIndex++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(connectionTabIndex);
            for (int paneIndex = 0; paneIndex < pane.getWidgetCount(); paneIndex++) {
                CloudConnectionConfigurationUi serviceConfigUi = (CloudConnectionConfigurationUi) pane
                        .getWidget(paneIndex);
                if (serviceConfigUi.isDirty()) {
                    return serviceConfigUi;
                }
            }
        }
        return null;
    }

    public void setVisibility(boolean isVisible) {
        this.connectionNavtabs.setVisible(isVisible);
        this.connectionTabContent.setVisible(isVisible);
    }

    public void selectEntry(GwtCloudEntry selection) {
        final int generation = ++this.selectionGeneration;
        this.displayedEntryPid = selection.getPid();
        this.displayedStack = null;
        this.currentlySelectedTab = null;
        this.connectionNavtabs.clear();
        this.connectionTabContent.clear();

        if (selection instanceof GwtCloudConnectionEntry) {
            getCloudStackConfigurations(((GwtCloudConnectionEntry) selection).getCloudConnectionFactoryPid(),
                    selection.getPid(), generation);
        } else {
            getPubSubConfiguration(selection.getPid(), generation);
        }
    }

    public TabListItem getSelectedTab() {
        return this.currentlySelectedTab;
    }

    public void setSelectedTab(TabListItem tabListItem) {
        this.currentlySelectedTab = tabListItem;
    }

    private void getPubSubConfiguration(final String pid, final int generation) {
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context
                .callback(token -> this.gwtCloudService.getPubSubConfiguration(token, pid, context.callback(conf -> {
                    if (generation != this.selectionGeneration) { return; }
                    this.connectionNavtabs.clear();
                    renderTabs(conf, true);
                    this.cloudServicesUi.onConfigurationViewReady(pid);
                })))));
    }

    private void getCloudStackConfigurations(final String factoryPid, final String cloudServicePid,
            final int generation) {
        RequestQueue.submit(context -> this.gwtCloudService.getCloudStackForEditing(factoryPid, cloudServicePid,
                context.callback(stack -> {
                    if (generation != this.selectionGeneration) { return; }
                    if (stack == null || !cloudServicePid.equals(stack.getRootPid())
                            || !factoryPid.equals(stack.getFactoryPid())) { return; }
                    this.displayedStack = stack;
                    ArrayList<GwtConfigComponent> sorted = new ArrayList<>(stack.getConfigurations());
                    sorted.sort(Comparator.comparing(this::getSimplifiedComponentName));
                    this.connectionNavtabs.clear();
                    boolean first = true;
                    for (GwtConfigComponent configuration : sorted) {
                        renderTabs(configuration, first); first = false;
                    }
                    this.cloudServicesUi.onConfigurationViewReady(cloudServicePid);
                })));
    }

    public Map<String, String> getDisplayedStackRevisions(String factoryPid, String pid) {
        if (isDirty() || this.displayedStack == null || !pid.equals(this.displayedEntryPid)
                || !pid.equals(this.displayedStack.getRootPid()) || !factoryPid.equals(this.displayedStack.getFactoryPid())) {
            return new HashMap<>();
        }
        List<GwtConfigComponent> views = new ArrayList<>();
        for (int i = 0; i < this.connectionTabContent.getWidgetCount(); i++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(i);
            for (int j = 0; j < pane.getWidgetCount(); j++) {
                CloudConnectionConfigurationUi editor = (CloudConnectionConfigurationUi) pane.getWidget(j);
                if (!editor.isConfigurationWritable()) { return new HashMap<>(); }
                views.add(editor.getDisplayedConfiguration());
            }
        }
        Map<String, String> revisions = this.displayedStack.getRevisions();
        return ConfigurationBaseline.matchesRevisions(revisions, views) ? revisions : new HashMap<>();
    }

    public GwtConfigComponent getDisplayedConfiguration(String pid) {
        if (!java.util.Objects.equals(pid, this.displayedEntryPid) || isDirty()) { return null; }
        List<GwtConfigComponent> views = new ArrayList<>();
        for (int i = 0; i < this.connectionTabContent.getWidgetCount(); i++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(i);
            for (int j = 0; j < pane.getWidgetCount(); j++) {
                CloudConnectionConfigurationUi editor = (CloudConnectionConfigurationUi) pane.getWidget(j);
                if (!editor.isConfigurationWritable()) { return null; }
                views.add(editor.getDisplayedConfiguration());
            }
        }
        return ConfigurationBaseline.select(pid, views);
    }

    public boolean handleLifecycleWriteFailure(String pid, Throwable failure) {
        boolean wholeStack = pid.equals(this.displayedEntryPid) && this.displayedStack != null;
        for (int i = 0; i < this.connectionTabContent.getWidgetCount(); i++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(i);
            for (int j = 0; j < pane.getWidgetCount(); j++) {
                CloudConnectionConfigurationUi editor = (CloudConnectionConfigurationUi) pane.getWidget(j);
                if (wholeStack) {
                    if (FailureHandler.isConfigurationOutcomeUnknown(failure)) { editor.sealConfigurationWrites(); }
                } else if (pid.equals(editor.getDisplayedConfiguration().getComponentId())) {
                    editor.handleConfigurationWriteFailure(failure);
                    return true;
                }
            }
        }
        if (wholeStack) { FailureHandler.handleConfigurationWriteFailure(failure); return true; }
        return false;
    }

    private boolean hasOtherEditsOrUnavailableView(String savedPid) {
        for (int i = 0; i < this.connectionTabContent.getWidgetCount(); i++) {
            TabPane pane = (TabPane) this.connectionTabContent.getWidget(i);
            for (int j = 0; j < pane.getWidgetCount(); j++) {
                CloudConnectionConfigurationUi editor = (CloudConnectionConfigurationUi) pane.getWidget(j);
                if (!savedPid.equals(editor.getDisplayedConfiguration().getComponentId())
                        && (editor.isDirty() || !editor.isConfigurationWritable())) { return true; }
            }
        }
        return false;
    }

    private void readSavedConfiguration(GwtXSRFToken token, String pid, GwtCloudStackConfiguration originalStack,
            int generation, AsyncCallback<GwtConfigComponent> callback) {
        if (originalStack == null) {
            this.gwtCloudService.getPubSubConfiguration(token, pid, callback); return;
        }
        if (generation == this.selectionGeneration) { this.displayedStack = null; }
        this.gwtCloudService.getCloudStackForEditing(originalStack.getFactoryPid(), originalStack.getRootPid(),
                new AsyncCallback<GwtCloudStackConfiguration>() {
                    @Override public void onFailure(Throwable failure) { callback.onFailure(failure); }
                    @Override public void onSuccess(GwtCloudStackConfiguration fresh) {
                          if (!ConfigurationSave.isReadPending(callback)) { return; }
                        if (fresh == null || !originalStack.getRootPid().equals(fresh.getRootPid())
                                || !originalStack.getFactoryPid().equals(fresh.getFactoryPid())
                                || !ConfigurationBaseline.matchesRevisions(fresh.getRevisions(), fresh.getConfigurations())) {
                            callback.onFailure(new IllegalStateException("Paired cloud stack unavailable")); return;
                        }
                        GwtConfigComponent paired = ConfigurationBaseline.select(pid, fresh.getConfigurations());
                        if (paired == null) { callback.onFailure(new IllegalStateException("Saved member is no longer in the stack")); return; }
                        if (generation == selectionGeneration && !hasOtherEditsOrUnavailableView(pid)) {
                            displayedStack = fresh;
                            connectionNavtabs.clear(); connectionTabContent.clear();
                            ArrayList<GwtConfigComponent> sorted = new ArrayList<>(fresh.getConfigurations());
                            sorted.sort(Comparator.comparing(CloudConnectionConfigurationsUi.this::getSimplifiedComponentName));
                            for (GwtConfigComponent view : sorted) { renderTabs(view, pid.equals(view.getComponentId())); }
                        }
                        // If another tab has edits, preserve its values/original token and keep lifecycle unavailable.
                        // A callback from an older selection may complete only its detached editor, never the current page.
                        callback.onSuccess(paired);
                    }
                });
    }

    private void renderTabs(GwtConfigComponent config, boolean isFirstEntry) {
        final String simplifiedComponentName = getSimplifiedComponentName(config);
        TabListItem item = new TabListItem(simplifiedComponentName);
        item.setDataTarget("#" + simplifiedComponentName);
        item.addClickHandler(event -> {
            Anchor anchor = (Anchor) event.getSource();
            CloudConnectionConfigurationsUi.this.cloudServicesUi.onTabSelectionChange((TabListItem) anchor.getParent());
        });
        this.connectionNavtabs.add(item);

        TabPane tabPane = new TabPane();
        tabPane.setId(simplifiedComponentName);
        final int generation = this.selectionGeneration;
        final String entryPid = this.displayedEntryPid;
        final GwtCloudStackConfiguration originalStack = this.displayedStack;
        CloudConnectionConfigurationUi serviceConfigurationBinder = new CloudConnectionConfigurationUi(config,
                (token, pid, callback) -> readSavedConfiguration(token, pid, originalStack, generation, callback));
        serviceConfigurationBinder.onApply(result -> {
            if (generation == this.selectionGeneration) { this.cloudServicesUi.onConfigurationViewReady(entryPid); }
        });
        tabPane.add(serviceConfigurationBinder);
        this.connectionTabContent.add(tabPane);
        serviceConfigurationBinder.onWriteAvailabilityChanged(writable -> {
            if (generation == this.selectionGeneration) { this.cloudServicesUi.onConfigurationViewReady(entryPid); }
        });

        if (isFirstEntry) {
            this.currentlySelectedTab = item;
            item.setActive(true);
            tabPane.setActive(true);
        }

        serviceConfigurationBinder.renderForm();
    }

    private String getSimplifiedComponentName(GwtConfigComponent config) {
        String simplifiedComponentName = config.getComponentName();
        if (simplifiedComponentName != null) 
            return simplifiedComponentName;
        String selectedCloudServicePid = config.getComponentId();
        String tempName;
        int start = selectedCloudServicePid.lastIndexOf('.');
        int substringIndex = start + 1;
        if (start != -1 && substringIndex < selectedCloudServicePid.length()) {
            tempName = selectedCloudServicePid.substring(substringIndex);
        } else {
            tempName = selectedCloudServicePid;
        }
        return tempName.substring(0, 1).toUpperCase() + tempName.substring(1);
    }
}
