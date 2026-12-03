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
/*
 * Render the Content in the Main Panel corresponding to Service (GwtBSConfigComponent) selected in the Services Panel
 *
 * Fields are rendered based on their type (Password(Input), Choice(Dropboxes) etc. with Text fields rendered
 * for both numeric and other textual field with validate() checking if value in numeric fields is numeric
 */
package org.eclipse.kura.web.client.ui;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.stream.Collectors;

import org.eclipse.kura.web.client.ui.AlertDialog.ConfirmListener;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.ConfigurationSave;
import org.eclipse.kura.web.client.util.ConfigurationBaseline;
import org.eclipse.kura.web.client.util.ConfigurationOperationsUi;
import org.eclipse.kura.web.client.util.request.RequestQueue;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtComponentService;
import org.eclipse.kura.web.shared.service.GwtComponentServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Alert;
import org.gwtbootstrap3.client.ui.AnchorListItem;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.ButtonGroup;
import org.gwtbootstrap3.client.ui.FieldSet;
import org.gwtbootstrap3.client.ui.Form;
import org.gwtbootstrap3.client.ui.FormGroup;
import org.gwtbootstrap3.client.ui.Modal;
import org.gwtbootstrap3.client.ui.ModalBody;
import org.gwtbootstrap3.client.ui.ModalFooter;
import org.gwtbootstrap3.client.ui.ModalHeader;
import org.gwtbootstrap3.client.ui.NavPills;
import org.gwtbootstrap3.client.ui.PanelBody;
import org.gwtbootstrap3.client.ui.TextBox;
import org.gwtbootstrap3.client.ui.constants.ModalBackdrop;
import org.gwtbootstrap3.client.ui.html.Span;
import org.gwtbootstrap3.client.ui.html.Text;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.Window;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.Widget;

public class ServicesUi extends AbstractServicesUi {

    private static final ServicesUiUiBinder uiBinder = GWT.create(ServicesUiUiBinder.class);

    interface ServicesUiUiBinder extends UiBinder<Widget, ServicesUi> {
    }

    private final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);

    private boolean dirty;
    private boolean writeOutcomeUnknown;
    private boolean initialized;
    private boolean saveInProgress;
    private boolean baselineUnavailable;
    private GwtConfigComponent originalConfig;

    private final Optional<Validator> validator;

    private Backend backend = new GwtComponentServiceBackend();

    NavPills menu;
    PanelBody content;
    AnchorListItem service;
    TextBox validated;
    FormGroup validatedGroup;
    Modal modal;

    @UiField
    Label serviceDescription;
    @UiField
    Button apply;
    @UiField
    Button applyAndWatch;
    @UiField
    Button reset;
    @UiField
    Button delete;
    @UiField
    FieldSet fields;
    @UiField
    Form form;
    @UiField
    Button deleteButton;
    @UiField
    Button cancelButton;

    @UiField
    Modal incompleteFieldsModal;
    @UiField
    Alert incompleteFields;
    @UiField
    Text incompleteFieldsText;

    @UiField
    Modal deleteModal;
    @UiField
    ModalHeader deleteModalHeader;
    @UiField
    ModalBody deleteModalBody;
    @UiField
    AlertDialog alertDialog;

    private final Optional<Listener> listener;
    private Optional<Consumer<Optional<Throwable>>> onApply = Optional.empty();
    private Optional<Consumer<Boolean>> availabilityChanged = Optional.empty();

    // Opened after a confirmed Apply to scroll the gateway log "from this moment", so the effect of the change
    // (including any runtime error the just-applied component logs) is visible in-page.
    private final LogWatchModal logWatchModal = new LogWatchModal();

    //
    // Public methods
    //
    public ServicesUi(final GwtConfigComponent addedItem, final Optional<Listener> listener,
            final Optional<Validator> validator) {
        initWidget(uiBinder.createAndBindUi(this));
        this.validator = validator;
        this.initialized = false;
        this.listener = listener;
        this.originalConfig = addedItem;
        this.baselineUnavailable = ConfigurationBaseline.select(addedItem.getComponentId(),
                Collections.singletonList(addedItem)) == null;
        restoreConfiguration(this.originalConfig);
        this.fields.clear();

        this.serviceDescription.setText(addedItem.getComponentDescription());

        this.apply.setText(MSGS.apply());
        this.apply.addClickHandler(event -> apply(false));

        this.applyAndWatch.setText(MSGS.applyAndWatchLogs());
        this.applyAndWatch.addClickHandler(event -> apply(true));

        this.reset.setText(MSGS.reset());
        this.reset.addClickHandler(event -> reset());

        this.delete.setText(MSGS.delete());
        this.delete.addClickHandler(event -> ServicesUi.this.deleteModal.show());

        this.deleteButton.addClickHandler(event -> delete());
        this.deleteButton.setText(MSGS.yesButton());
        this.cancelButton.setText(MSGS.noButton());
        this.deleteModalBody.add(new Span(MSGS.deleteWarning()));
        this.deleteModalHeader.setTitle(MSGS.confirm());

        renderForm();
        initInvalidDataModal();

        setDirty(false);
        this.apply.setEnabled(false);
        this.applyAndWatch.setEnabled(false);
        this.reset.setEnabled(false);
        this.fields.getElement().setPropertyBoolean("disabled", this.baselineUnavailable);
        this.delete.setEnabled(isConfigurationWritable() && this.originalConfig.isFactoryComponent());
    }

    public ServicesUi(final GwtConfigComponent addedItem, final Optional<Listener> listener) {
        this(addedItem, listener, Optional.empty());
    }

    public ServicesUi(final GwtConfigComponent addedItem) {
        this(addedItem, Optional.empty(), Optional.empty());
    }

    @Override
    protected void onDirtyStateChanged(boolean flag) {
        this.dirty = flag;
        if (this.initialized) {
            // Drive the buttons both ways: previously only the dirty->enable path existed, so reverting a change back
            // to its original value left Apply enabled but inert (apply() is a no-op when not dirty).
            this.apply.setEnabled(this.dirty && isConfigurationWritable());
            this.applyAndWatch.setEnabled(this.dirty && isConfigurationWritable());
            this.reset.setEnabled(this.dirty && isConfigurationWritable());
        }
        this.availabilityChanged.ifPresent(action -> action.accept(isConfigurationWritable()));
    }

    @Override
    public boolean isDirty() {
        return this.dirty;
    }

    @Override
    public void reset() {
        if (!isConfigurationWritable()) { return; }
        if (isDirty()) {
            // Modal
            this.modal = new Modal();
            this.modal.setClosable(false);
            this.modal.setFade(true);
            this.modal.setDataKeyboard(true);
            this.modal.setDataBackdrop(ModalBackdrop.STATIC);

            ModalHeader header = new ModalHeader();
            header.setTitle(MSGS.confirm());
            this.modal.add(header);

            ModalBody body = new ModalBody();
            body.add(new Span(MSGS.deviceConfigDirty()));
            this.modal.add(body);

            ModalFooter footer = new ModalFooter();
            ButtonGroup group = new ButtonGroup();
            Button no = new Button();
            no.setText(MSGS.noButton());
            no.addStyleName("fa fa-times");
            no.addClickHandler(event -> ServicesUi.this.modal.hide());
            group.add(no);
            Button yes = new Button();
            yes.setText(MSGS.yesButton());
            yes.addStyleName("fa fa-check");
            yes.addClickHandler(event -> {
                ServicesUi.this.modal.hide();
                restoreConfiguration(ServicesUi.this.originalConfig);
                renderForm();
                ServicesUi.this.apply.setEnabled(false);
                ServicesUi.this.applyAndWatch.setEnabled(false);
                ServicesUi.this.reset.setEnabled(false);
                setDirty(false);
                logger.info(MSGS.info() + ": " + "Refetching services");
                Timer timer = new Timer() {

                    @Override
                    public void run() {
                        ServicesUi.this.listener.ifPresent(Listener::onConfigurationChanged);
                    }
                };

                timer.schedule(2000);
            });
            group.add(yes);
            footer.add(group);
            this.modal.add(footer);
            this.modal.show();
            no.setFocus(true);
        }
    }

    public void reloadOriginalConfig() {
        if (!isConfigurationWritable()) { return; }
        restoreConfiguration(this.originalConfig);
        renderForm();
        this.apply.setEnabled(false);
        this.applyAndWatch.setEnabled(false);
        this.reset.setEnabled(false);
        setDirty(false);
    }

    public void setDeleteButtonVisible(final boolean deleteButtonVisible) {
        this.delete.setVisible(deleteButtonVisible);
    }

    public void setBackend(final Backend backend) {
        this.backend = backend;
    }

    public void handleConfigurationWriteFailure(Throwable failure) {
        if (FailureHandler.isConfigurationOutcomeUnknown(failure)) { sealConfigurationWrites(); }
        FailureHandler.handleConfigurationWriteFailure(failure);
    }

    public void sealConfigurationWrites() {
        this.writeOutcomeUnknown = true;
        this.fields.getElement().setPropertyBoolean("disabled", true);
        this.apply.setEnabled(false); this.applyAndWatch.setEnabled(false);
        this.reset.setEnabled(false); this.delete.setEnabled(false);
        this.availabilityChanged.ifPresent(action -> action.accept(false));
    }

    public void onWriteAvailabilityChanged(Consumer<Boolean> action) {
        this.availabilityChanged = Optional.of(action);
        action.accept(isConfigurationWritable());
    }

    public boolean isConfigurationWritable() {
        return !this.writeOutcomeUnknown && !this.saveInProgress && !this.baselineUnavailable
                && !ConfigurationOperationsUi.hasPending();
    }

    public GwtConfigComponent getDisplayedConfiguration() {
        return new GwtConfigComponent(this.originalConfig);
    }

    public void delete() {
        if (!isConfigurationWritable()) { return; }
        if (this.originalConfig.isFactoryComponent()) {
            final GwtConfigComponent baseline = getDisplayedConfiguration();
            if(this.backend instanceof GwtComponentServiceBackend) {
                ConfigurationOperationsUi.begin("DELETE",baseline.getComponentId(),"",operation->{
                    this.gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
                        @Override public void onFailure(Throwable error){ConfigurationOperationsUi.originalFailed(operation.id());}
                        @Override public void onSuccess(GwtXSRFToken token) {
                            ((GwtComponentServiceBackend)ServicesUi.this.backend).gwtComponentService
                                    .deleteFactoryConfigurationRecorded(token,operation.id(),baseline.getComponentId(),
                                            baseline.getConfigurationRevision(),new AsyncCallback<Void>() {
                                                @Override public void onFailure(Throwable error){ConfigurationOperationsUi.originalFailed(operation.id());}
                                                @Override public void onSuccess(Void result){ConfigurationOperationsUi.originalSucceeded(operation.id());}
                                            });
                        }
                    });
                });
                return;
            }
            EntryClassUi.showWaitModal();
            this.gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

                @Override
                public void onFailure(Throwable ex) {
                    EntryClassUi.hideWaitModal();
                    FailureHandler.handle(ex);
                }

                @Override
                public void onSuccess(GwtXSRFToken token) {
                    ServicesUi.this.backend.deleteFactoryConfiguration(token,
                            baseline.getComponentId(), baseline.getConfigurationRevision(), new AsyncCallback<Void>() {

                                @Override
                                public void onFailure(Throwable caught) {
                                    EntryClassUi.hideWaitModal();
                                    ServicesUi.this.handleConfigurationWriteFailure(caught);
                                }

                                @Override
                                public void onSuccess(Void result) {
                                    Window.Location.reload();
                                }
                            });
                }
            });
        }
    }

    // TODO: Separate render methods for each type (ex: Boolean, String,
    // Password, etc.). See latest org.eclipse.kura.web code.
    // Iterates through all GwtConfigParameter in the selected
    // GwtConfigComponent
    @Override
    public void renderForm() {
        clearTrackedFields();
        this.fields.clear();
        for (GwtConfigParameter param : this.configurableComponent.getParameters()) {
            if (!param.isMultiValued()) {
                FormGroup formGroup = new FormGroup();
                renderConfigParameter(param, true, formGroup);
            } else {
                renderMultiFieldConfigParameter(param);
            }
        }
        this.initialized = true;
    }

    @Override
    protected void renderTextField(final GwtConfigParameter param, boolean isFirstInstance, final FormGroup formGroup) {
        super.renderTextField(param, isFirstInstance, formGroup);
        this.fields.add(formGroup);
    }

    @Override
    protected void renderPasswordField(final GwtConfigParameter param, boolean isFirstInstance, FormGroup formGroup) {
        super.renderPasswordField(param, isFirstInstance, formGroup);
        this.fields.add(formGroup);
    }

    @Override
    protected void renderBooleanField(final GwtConfigParameter param, boolean isFirstInstance, FormGroup formGroup) {
        super.renderBooleanField(param, isFirstInstance, formGroup);
        this.fields.add(formGroup);
    }

    @Override
    protected void renderChoiceField(final GwtConfigParameter param, boolean isFirstInstance, FormGroup formGroup) {
        super.renderChoiceField(param, isFirstInstance, formGroup);
        this.fields.add(formGroup);
    }

    //
    // Private methods
    //
    private void apply(final boolean watchLogs) {
        if (!isConfigurationWritable()) { return; }
        if (isValid()) {
            if (isDirty()) {
                final GwtConfigComponent submitted = new GwtConfigComponent(getUpdatedConfiguration());

                final List<String> messages;

                if (this.validator.isPresent()) {
                    final List<ValidationResult> result = this.validator.get().validate(submitted);
                    messages = result.stream().map(ValidationResult::getMessage).collect(Collectors.toList());

                    if (result.stream().anyMatch(r -> r instanceof ServicesUi.Error)) {
                        this.alertDialog.show(MSGS.error(), MSGS.formWithErrorsOrIncomplete(),
                                AlertDialog.Severity.ERROR, null, messages.toArray(new String[messages.size()]));
                        return;
                    }
                } else {
                    messages = Collections.emptyList();
                }

                this.alertDialog.show(MSGS.confirm(),
                        MSGS.deviceConfigConfirmation(submitted.getComponentName()),
                        AlertDialog.Severity.INFO, ok -> {
                            if (ok && isConfigurationWritable()) { submitConfiguration(submitted, watchLogs); }
                        }, messages.toArray(new String[messages.size()]));
            }

        } else {
            errorLogger.log(Level.SEVERE, "Device configuration error!");
            this.alertDialog.show(MSGS.warning(), MSGS.formWithErrorsOrIncomplete(), AlertDialog.Severity.ERROR,
                    (ConfirmListener) null);
        }
    }

    private void submitConfiguration(final GwtConfigComponent submitted, boolean watchLogs) {
        this.saveInProgress = true;
        onDirtyStateChanged(this.dirty);
        this.fields.getElement().setPropertyBoolean("disabled", true);
        this.apply.setEnabled(false); this.applyAndWatch.setEnabled(false);
        this.reset.setEnabled(false); this.delete.setEnabled(false);
        if (watchLogs) { this.logWatchModal.showFromNow(); }
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(
                context.callback(new AsyncCallback<GwtXSRFToken>() {
                    @Override public void onFailure(Throwable failure) { writeFailed(failure); }
                    @Override public void onSuccess(GwtXSRFToken token) {
                        ConfigurationSave.submit(submitted, new ConfigurationSave.Backend() {
                            @Override public void write(GwtConfigComponent captured, AsyncCallback<Void> callback) {
                                backend.updateComponentConfiguration(token, captured, context.callback(callback));
                            }
                            @Override public void read(String pid, AsyncCallback<GwtConfigComponent> callback) {
                                backend.readComponentConfiguration(token, pid, callback);
                            }
                          }, (delayMillis, action) -> new Timer() {
                            @Override public void run() { action.run(); }
                          }.schedule(delayMillis), new ConfigurationSave.Observer() {
                            @Override public void acknowledged() {
                                baselineUnavailable = true;
                                logger.info(MSGS.info() + ": " + MSGS.deviceConfigApplied());
                            }
                            @Override public void ready(GwtConfigComponent observed) {
                                if (writeOutcomeUnknown) { return; }
                                originalConfig = new GwtConfigComponent(observed);
                                restoreConfiguration(originalConfig); renderForm();
                                serviceDescription.setText(originalConfig.getComponentDescription());
                                saveInProgress = false; baselineUnavailable = false;
                                fields.getElement().setPropertyBoolean("disabled", false);
                                setDirty(false); delete.setEnabled(originalConfig.isFactoryComponent());
                                listener.ifPresent(Listener::onConfigurationChanged);
                                onApply.ifPresent(action -> action.accept(Optional.empty()));
                            }
                            @Override public void observationFailed(Throwable failure) {
                                saveInProgress = false; baselineUnavailable = true;
                                // The write was acknowledged. Only its new editable baseline is unavailable.
                                setDirty(false);
                                errorLogger.log(Level.WARNING, "Saved configuration readback failed", failure);
                                alertDialog.show(MSGS.warning(), MSGS.configurationReadbackFailed(),
                                        AlertDialog.Severity.ERROR, (ConfirmListener) null);
                                onApply.ifPresent(action -> action.accept(Optional.empty()));
                            }
                            @Override public void writeFailed(Throwable failure) { ServicesUi.this.writeFailed(failure); }
                        });
                    }
                })));
    }

    private void writeFailed(Throwable failure) {
        this.saveInProgress = false;
        handleConfigurationWriteFailure(failure);
        if (isConfigurationWritable()) {
            this.fields.getElement().setPropertyBoolean("disabled", false);
            onDirtyStateChanged(this.dirty); this.delete.setEnabled(this.originalConfig.isFactoryComponent());
        }
        this.onApply.ifPresent(action -> action.accept(Optional.of(failure)));
    }

    private GwtConfigComponent getUpdatedConfiguration() {
        Iterator<Widget> it = this.fields.iterator();
        while (it.hasNext()) {
            Widget w = it.next();
            if (w instanceof FormGroup) {
                FormGroup fg = (FormGroup) w;
                fillUpdatedConfiguration(fg);
            }
        }
        return this.configurableComponent;
    }

    private void initInvalidDataModal() {
        this.incompleteFieldsModal.setTitle(MSGS.warning());
        this.incompleteFieldsText.setText(MSGS.formWithErrorsOrIncomplete());
    }

    public void onApply(final Consumer<Optional<Throwable>> action) {
        this.onApply = Optional.of(action);
    }

    public interface Listener {

        public void onConfigurationChanged();

    }

    public interface ValidationResult {

        public String getMessage();

        public static ValidationResult warning(final String message) {
            return new Warning(message);
        }

        public static ValidationResult error(final String message) {
            return new Error(message);
        }
    }

    public static class Warning implements ValidationResult {

        private final String message;

        private Warning(final String message) {
            this.message = message;
        }

        @Override
        public String getMessage() {
            return this.message;
        }
    }

    public static class Error implements ValidationResult {

        private final String message;

        private Error(final String message) {
            this.message = message;
        }

        @Override
        public String getMessage() {
            return this.message;
        }
    }

    public interface Validator {

        public List<ValidationResult> validate(final GwtConfigComponent config);
    }

    public interface Backend {

        void readComponentConfiguration(GwtXSRFToken token, String pid, AsyncCallback<GwtConfigComponent> callback);

        void updateComponentConfiguration(GwtXSRFToken token, GwtConfigComponent component,
                AsyncCallback<Void> callback);

        void deleteFactoryConfiguration(GwtXSRFToken token, String pid, String revision, AsyncCallback<Void> callback);
    }

    private static class GwtComponentServiceBackend implements Backend {

        private final GwtComponentServiceAsync gwtComponentService = GWT.create(GwtComponentService.class);

        @Override
        public void readComponentConfiguration(GwtXSRFToken token, String pid, AsyncCallback<GwtConfigComponent> callback) {
            this.gwtComponentService.findFilteredComponentConfiguration(token, pid,
                    new AsyncCallback<List<GwtConfigComponent>>() {
                        @Override public void onFailure(Throwable failure) { callback.onFailure(failure); }
                        @Override public void onSuccess(List<GwtConfigComponent> views) {
                            GwtConfigComponent paired = ConfigurationBaseline.select(pid, views);
                            if (paired == null) { callback.onFailure(new IllegalStateException("Paired configuration unavailable")); }
                            else { callback.onSuccess(paired); }
                        }
                    });
        }

        @Override
        public void updateComponentConfiguration(GwtXSRFToken token, GwtConfigComponent component,
                AsyncCallback<Void> callback) {
            this.gwtComponentService.updateComponentConfiguration(token, component, callback);

        }

        @Override
        public void deleteFactoryConfiguration(GwtXSRFToken token, String pid, String revision, AsyncCallback<Void> callback) {
            this.gwtComponentService.deleteFactoryConfigurationIfUnchanged(token, pid, revision, callback);
        }
    }
}
