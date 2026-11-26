/*******************************************************************************
 * Copyright (c) 2017, 2020 Eurotech and/or its affiliates and others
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

package org.eclipse.kura.web.client.ui.firewall;

import org.eclipse.kura.web.client.messages.Messages;
import org.gwtbootstrap3.client.ui.Button;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;

public class ButtonBar extends Composite {

    private static ButtonBarUiBinder uiBinder = GWT.create(ButtonBarUiBinder.class);

    interface ButtonBarUiBinder extends UiBinder<Widget, ButtonBar> {
    }

    private static final Messages MSGS = GWT.create(Messages.class);

    private Listener listener;
    private boolean writeAllowed = true;
    private boolean transactionMode;
    private boolean applyDirty;
    private boolean selectionDirty;

    @UiField
    Button apply;
    @UiField
    Button reset;
    @UiField
    Button create;
    @UiField
    Button edit;
    @UiField
    Button delete;

    public ButtonBar() {
        initWidget(uiBinder.createAndBindUi(this));

        this.apply.setText(MSGS.firewallApply());
        this.reset.setText(MSGS.reset());
        this.create.setText(MSGS.newButton());
        this.edit.setText(MSGS.editButton());
        this.delete.setText(MSGS.deleteButton());

        this.apply.addClickHandler(event -> {
            if (this.listener != null) {
                this.listener.onApply();
            }
        });

        this.reset.addClickHandler(event -> {
            if (this.listener != null) {
                this.listener.onCancel();
            }
        });

        this.create.addClickHandler(event -> {
            if (this.listener != null) {
                this.listener.onCreate();
            }
        });

        this.edit.addClickHandler(event -> {
            if (this.listener != null) {
                this.listener.onEdit();
            }
        });

        this.delete.addClickHandler(event -> {
            if (this.listener != null) {
                this.listener.onDelete();
            }
        });
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setApplyResetButtonsDirty(boolean dirty) {
        this.applyDirty = dirty; updateButtons();
    }

    public void setEditDeleteButtonsDirty(boolean dirty) {
        this.selectionDirty = dirty; updateButtons();
    }
    public void setWriteAllowed(boolean value) { this.writeAllowed = value; updateButtons(); }
    public void setTransactionMode(boolean value) { this.transactionMode = value; updateButtons(); }
    private void updateButtons() {
        this.apply.setEnabled(this.applyDirty && this.writeAllowed);
        this.reset.setEnabled(this.applyDirty || this.transactionMode);
        this.create.setEnabled(this.writeAllowed);
        this.edit.setEnabled(this.selectionDirty && this.writeAllowed);
        this.delete.setEnabled(this.selectionDirty && this.writeAllowed);
    }

    public interface Listener {

        public void onApply();

        public void onCancel();

        public void onCreate();

        public void onEdit();

        public void onDelete();
    }

}
