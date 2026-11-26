/*******************************************************************************
 * Copyright (c) 2011, 2025 Eurotech and/or its affiliates and others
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
package org.eclipse.kura.web.client.ui.settings;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.Tab;
import org.eclipse.kura.web.client.ui.Tab.RefreshHandler;
import org.eclipse.kura.web.shared.model.GwtSession;
import org.gwtbootstrap3.client.ui.Anchor;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.ButtonGroup;
import org.gwtbootstrap3.client.ui.Modal;
import org.gwtbootstrap3.client.ui.ModalBody;
import org.gwtbootstrap3.client.ui.ModalFooter;
import org.gwtbootstrap3.client.ui.ModalHeader;
import org.gwtbootstrap3.client.ui.NavTabs;
import org.gwtbootstrap3.client.ui.TabContent;
import org.gwtbootstrap3.client.ui.TabListItem;
import org.gwtbootstrap3.client.ui.TabPane;
import org.gwtbootstrap3.client.ui.html.Paragraph;
import org.gwtbootstrap3.client.ui.html.Span;

import com.google.gwt.core.client.GWT;
import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.HTMLPanel;
import com.google.gwt.user.client.ui.Widget;

public class SettingsPanelUi extends Composite {

    private static SettingsPanelUiUiBinder uiBinder = GWT.create(SettingsPanelUiUiBinder.class);
    private static final Logger logger = Logger.getLogger(SettingsPanelUi.class.getSimpleName());
    private static final Messages MSGS = GWT.create(Messages.class);

    interface SettingsPanelUiUiBinder extends UiBinder<Widget, SettingsPanelUi> {
    }

    @UiField TabPane remoteManagementPane;
    private RemoteManagementTabUi remoteManagementPanel;
    private int loadGeneration;
    @UiField TabListItem remoteManagement;

    GwtSession session;

    @UiField
    SnapshotsTabUi snapshotsPanel;

    @UiField
    TabListItem snapshots;
    @UiField
    TabContent tabContent;
    @UiField
    NavTabs navTabs;

    @UiField
    HTMLPanel settingsIntro;

    private TabListItem currentlySelectedTab;
    private Tab.RefreshHandler snapshotsHandler;

    public SettingsPanelUi() {
        logger.log(Level.FINER, "Initiating SettingsPanelUI...");

        initWidget(uiBinder.createAndBindUi(this));
        Paragraph description = new Paragraph();
        description.setText(MSGS.settingsIntro());
        this.settingsIntro.add(description);

        this.snapshots.setVisible(true);
        this.remoteManagement.setVisible(false);

        this.snapshotsHandler = new Tab.RefreshHandler(this.snapshotsPanel);
        this.snapshots.addClickHandler(this::handleEvent);

        this.remoteManagement.addClickHandler(this::handleEvent);

        this.currentlySelectedTab = this.snapshots;
    }

    @Override
    protected void onUnload() {
        this.loadGeneration++;
        this.remoteManagementPane.clear();
        super.onUnload();
    }

    public void load() {
        final int generation = ++this.loadGeneration;
        this.remoteManagementPane.clear();
        this.remoteManagement.setVisible(false);
        org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync tokens = GWT.create(
                org.eclipse.kura.web.shared.service.GwtSecurityTokenService.class);
        org.eclipse.kura.web.shared.service.GwtRemoteManagementServiceAsync remote = GWT.create(
                org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class);
        tokens.generateSecurityToken(new com.google.gwt.user.client.rpc.AsyncCallback<org.eclipse.kura.web.shared.model.GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { /* Keep the optional menu hidden. */ }
            @Override public void onSuccess(org.eclipse.kura.web.shared.model.GwtXSRFToken token) {
                if (generation != loadGeneration) { return; }
                remote.isAgentInstalled(token, new com.google.gwt.user.client.rpc.AsyncCallback<Boolean>() {
                    @Override public void onFailure(Throwable error) { /* Existing settings remain available. */ }
                    @Override public void onSuccess(Boolean installed) {
                        if (generation == loadGeneration) {
                            remoteManagement.setVisible(Boolean.TRUE.equals(installed));
                        }
                    }
                });
            }
        });
        this.currentlySelectedTab = this.snapshots;
        this.snapshotsPanel.refresh();
        this.snapshots.showTab();
    }

    public void setSession(GwtSession currentSession) {
        this.session = currentSession;
    }

    public boolean isDirty() {

        return this.snapshotsPanel.isDirty();
    }

    public void setDirty(boolean b) {

        this.snapshotsPanel.setDirty(b);
    }

    private void showDirtyModal(TabListItem newTabListItem) {
        final Modal modal = new Modal();

        ModalHeader header = new ModalHeader();
        header.setTitle(MSGS.confirm());
        modal.add(header);

        ModalBody body = new ModalBody();
        body.add(new Span(MSGS.deviceConfigDirty()));
        modal.add(body);

        ModalFooter footer = new ModalFooter();
        ButtonGroup group = new ButtonGroup();
        Button yes = new Button();
        yes.setText(MSGS.yesButton());
        yes.addStyleName("fa fa-check");
        yes.addClickHandler(event -> {
            modal.hide();
            selectTab(newTabListItem, event, false);
        });
        Button no = new Button();
        no.addStyleName("fa fa-times");
        no.setText(MSGS.noButton());
        no.addClickHandler(event -> {
            SettingsPanelUi.this.currentlySelectedTab.showTab();
            modal.hide();
        });
        group.add(no);
        group.add(yes);
        footer.add(group);
        modal.add(footer);
        modal.show();
        no.setFocus(true);
    }

    private void handleEvent(ClickEvent event) {
        TabListItem selected = (TabListItem) ((Anchor) event.getSource()).getParent();
        if (selected != this.currentlySelectedTab) {
            if (currentTab().isDirty()) {
                showDirtyModal(selected);
            } else {
                selectTab(selected, event, true);
            }
        }
    }

    private Tab currentTab() {
        return this.currentlySelectedTab == this.remoteManagement ? this.remoteManagementPanel : this.snapshotsPanel;
    }

    private void selectTab(TabListItem selected, ClickEvent event, boolean markDirty) {
        if (!isAttached() || !selected.isVisible()) {
            return;
        }
        currentTab().clear();
        this.currentlySelectedTab = selected;
        RefreshHandler handler = this.snapshotsHandler;
        if (selected == this.remoteManagement) {
            if (this.remoteManagementPanel == null) {
                this.remoteManagementPanel = new RemoteManagementTabUi();
            }
            this.remoteManagementPane.add(this.remoteManagementPanel);
            handler = new RefreshHandler(this.remoteManagementPanel);
        } else {
            this.remoteManagementPane.clear();
        }
        if (markDirty) {
            currentTab().setDirty(true);
        }
        handler.onClick(event);
    }
}
