/*******************************************************************************
 * Copyright (c) 2022, 2025 Eurotech and/or its affiliates and others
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
package org.eclipse.kura.web.client.ui.login;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.validator.GwtValidators;
import org.eclipse.kura.web.shared.model.GwtPasswordStrenghtRequirements;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.FormGroup;
import org.gwtbootstrap3.client.ui.Input;
import org.gwtbootstrap3.client.ui.Modal;
import org.gwtbootstrap3.client.ui.form.error.BasicEditorError;
import org.gwtbootstrap3.client.ui.form.validator.Validator;

import com.google.gwt.core.client.GWT;
import com.google.gwt.editor.client.Editor;
import com.google.gwt.editor.client.EditorError;
import com.google.gwt.event.dom.client.DomEvent;
import com.google.gwt.event.shared.EventHandler;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.FormPanel;
import com.google.gwt.user.client.ui.Widget;

public class PasswordChangeModal extends Composite {

    interface PasswordChangeModalUiBinder extends UiBinder<Widget, PasswordChangeModal> {
    }

    private static final PasswordChangeModalUiBinder uiBinder = GWT.create(PasswordChangeModalUiBinder.class);
    private static final Messages MSGS = GWT.create(Messages.class);

    @UiField
    Modal passwordChangeModal;
    @UiField
    Input oldPassword;
    @UiField
    FormGroup oldPasswordGroup;
    @UiField
    Input newPassword;
    @UiField
    Input confirmNewPassword;
    @UiField
    Button okButton;
    @UiField
    FormPanel passwordChangeForm;

    private Optional<Callback> callback = Optional.empty();
    private Optional<String> authenticatedPassword = Optional.empty();

    public PasswordChangeModal() {
        initWidget(uiBinder.createAndBindUi(this));

        this.oldPassword.getElement().setAttribute("autocomplete", "current-password");
        this.newPassword.getElement().setAttribute("autocomplete", "new-password");
        this.confirmNewPassword.getElement().setAttribute("autocomplete", "new-password");
        configureValidation(this.oldPassword);
        configureValidation(this.newPassword);
        configureValidation(this.confirmNewPassword);
        this.passwordChangeModal.addShownHandler(e -> {
            this.passwordChangeModal.getElement().removeAttribute("aria-hidden");
            (this.authenticatedPassword.isPresent() ? this.newPassword : this.oldPassword).setFocus(true);
        });
        this.passwordChangeModal.addHiddenHandler(e -> clearPasswords());

        this.oldPassword.addValidator(new Validator<String>() {

            @Override
            public int getPriority() {
                return 0;
            }

            @Override
            public List<EditorError> validate(Editor<String> editor, String value) {
                if (value == null || value.trim().isEmpty()) {
                    return Collections
                            .singletonList(new BasicEditorError(editor, value, MSGS.loginEnterCurrentPassword()));
                }
                return Collections.emptyList();
            }

        });

        this.confirmNewPassword.addValidator(new Validator<String>() {

            @Override
            public List<EditorError> validate(final Editor<String> editor, final String value) {
                if (!Objects.equals(value, PasswordChangeModal.this.newPassword.getValue())) {
                    return Collections
                            .singletonList(new BasicEditorError(editor, value, MSGS.loginNotMatchingPasswords()));
                }
                return Collections.emptyList();
            }

            @Override
            public int getPriority() {
                return 0;
            }

        });

        this.passwordChangeForm.addSubmitHandler(e -> {
            e.cancel();
            trySubmit();
        });
        this.okButton.addClickHandler(e -> {
            e.preventDefault();
            trySubmit();
        });
    }

    private void trySubmit() {
        if (this.authenticatedPassword.isEmpty() && !validate(this.oldPassword)) {
            this.oldPassword.setFocus(true);
            return;
        }
        if (!validate(this.newPassword)) {
            this.newPassword.setFocus(true);
            return;
        }
        if (!validate(this.confirmNewPassword)) {
            this.confirmNewPassword.setFocus(true);
            return;
        }

        final String previous = this.authenticatedPassword.orElseGet(this.oldPassword::getValue);
        final String replacement = this.newPassword.getValue();
        final Optional<Callback> pendingCallback = this.callback;
        clearPasswords();
        this.passwordChangeModal.hide();
        pendingCallback.ifPresent(c -> c.onPasswordChanged(previous, replacement));
    }

    private void clearPasswords() {
        this.authenticatedPassword = Optional.empty();
        this.callback = Optional.empty();
        for (Input input : new Input[] { this.oldPassword, this.newPassword, this.confirmNewPassword }) {
            input.reset();
            input.getElement().removeAttribute("aria-invalid");
        }
    }

    private static void configureValidation(Input input) {
        input.addChangeHandler(e -> validate(input));
        input.addDomHandler(e -> {
            input.showErrors(Collections.emptyList());
            input.getElement().removeAttribute("aria-invalid");
        }, InputChangedEvent.TYPE);
    }

    private static boolean validate(Input input) {
        final boolean valid = input.validate();
        input.getElement().setAttribute("aria-invalid", Boolean.toString(!valid));
        return valid;
    }

    // GWT 2.12 has no built-in adapter for the native input event. Keep paste,
    // autofill and IME edits on the same error-clearing path as keyboard edits.
    private interface InputChangedHandler extends EventHandler {
        void onInput(InputChangedEvent event);
    }

    private static final class InputChangedEvent extends DomEvent<InputChangedHandler> {
        private static final Type<InputChangedHandler> TYPE = new Type<>("input", new InputChangedEvent());

        @Override
        public Type<InputChangedHandler> getAssociatedType() {
            return TYPE;
        }

        @Override
        protected void dispatch(InputChangedHandler handler) {
            handler.onInput(this);
        }
    }

    @SuppressWarnings("unchecked")
    private void setUserOptions(final Optional<String> identityName,  final GwtPasswordStrenghtRequirements options) {
        this.newPassword.setValidators(new Validator<String>() {

            @Override
            public int getPriority() {
                return 0;
            }

            @Override
            public List<EditorError> validate(final Editor<String> editor, final String value) {
                final List<EditorError> result = new ArrayList<>();

                for (final Validator<String> validator : GwtValidators.newPassword(identityName, options)) {
                    result.addAll(validator.validate(editor, value));
                }

                return result;
            }

        });
    }

    public void pickPassword(Optional<String> identityName, final GwtPasswordStrenghtRequirements options, final Callback callback) {
        pickPassword(identityName, options, Optional.empty(), callback);
    }

    public void pickPasswordAfterAuthentication(Optional<String> identityName,
            final GwtPasswordStrenghtRequirements options, final String authenticatedPassword, final Callback callback) {
        pickPassword(identityName, options, Optional.of(authenticatedPassword), callback);
    }

    private void pickPassword(Optional<String> identityName, final GwtPasswordStrenghtRequirements options,
            final Optional<String> authenticatedPassword, final Callback callback) {
        clearPasswords();
        // Only the immediate, successful login supplies this value. The server
        // still checks that credential and keeps the session locked until update.
        this.authenticatedPassword = authenticatedPassword;
        this.oldPasswordGroup.setVisible(authenticatedPassword.isEmpty());
        this.oldPassword.setEnabled(authenticatedPassword.isEmpty());
        setUserOptions(identityName, options);
        this.callback = Optional.of(callback);

        this.passwordChangeModal.show();
    }

    public interface Callback {

        public void onPasswordChanged(final String oldPassword, final String newPassword);
    }
}
