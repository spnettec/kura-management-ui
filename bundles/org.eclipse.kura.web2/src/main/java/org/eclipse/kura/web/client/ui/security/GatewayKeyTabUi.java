/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.JavaScriptObject;
import com.google.gwt.json.client.JSONParser;
import com.google.gwt.json.client.JSONObject;
import com.google.gwt.json.client.JSONString;
import com.google.gwt.json.client.JSONValue;
import com.google.gwt.storage.client.Storage;
import com.google.gwt.user.client.Window;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Anchor;
import com.google.gwt.user.client.ui.Button;
import com.google.gwt.user.client.ui.CheckBox;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.FileUpload;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.ListBox;
import com.google.gwt.user.client.ui.PasswordTextBox;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.VerticalPanel;
import com.google.gwt.user.client.ui.Widget;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyServiceAsync;
import org.eclipse.kura.web.shared.service.GwtGatewayRecoveryService;
import org.eclipse.kura.web.shared.service.GwtGatewayRecoveryServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Explicit local backup/restore. A saved uncertain write has no resend or cancel button. */
public final class GatewayKeyTabUi extends Composite {
    private static final Messages MSGS = GWT.create(Messages.class);
    private static final String STORAGE = "yofc.kura.gateway-key.intent.v1";
    private static final String FORMAT = "yofc-kura-gateway-master-key-v1";
    private final GwtGatewayKeyServiceAsync service = GWT.create(GwtGatewayKeyService.class);
    private final GatewayKeyHandoffHistoryUi handoffs = new GatewayKeyHandoffHistoryUi();
    private final GatewayKeyGenerationUi generations = new GatewayKeyGenerationUi();
    private final GatewayKeyAdmissionUi admissions = new GatewayKeyAdmissionUi();
    private final GatewayKeyArchiveUi archives = new GatewayKeyArchiveUi();
    private final GwtSecurityTokenServiceAsync tokens = GWT.create(GwtSecurityTokenService.class);
    private final PasswordTextBox backupPassword = new PasswordTextBox(), backupConfirmation = new PasswordTextBox(), restorePassword = new PasswordTextBox();
    private final FileUpload upload = new FileUpload();
    private final CheckBox confirmed = new CheckBox();
    private final TextBox originalId = new TextBox();
    private final ListBox history = new ListBox();
    private final Label keyStatus = new Label(), currentFingerprint = new Label(), inspection = new Label(), notice = new Label(), operation = new Label();
    private final Button status = button(MSGS.gatewayKeyStatus()), create = button(MSGS.gatewayKeyCreate()), download = button(MSGS.gatewayKeyDownload()),
            inspect = button(MSGS.gatewayKeyInspect()), restore = button(MSGS.gatewayKeyRestore()), query = button(MSGS.gatewayKeyQuery()),
            queryPending = button(MSGS.gatewayKeyPendingQuery()), acknowledge = button(MSGS.gatewayKeyAcknowledge()), readHistory = button(MSGS.gatewayKeyHistory());
    private final Label recoveryFingerprint = new Label(), recoveryNotice = new Label();
    private final Anchor recoveryLink = new Anchor(MSGS.gatewayRecoveryOpen());
    private final Button recoveryRead = button(MSGS.gatewayRecoveryRead()), recoveryCertificate = button(MSGS.gatewayRecoveryCertificate()),
            recoveryGuide = button(MSGS.gatewayRecoveryGuide());
    private final GwtGatewayRecoveryServiceAsync recoveryService = GWT.create(GwtGatewayRecoveryService.class);
    private GatewayRecoveryFiles.Info recoveryInfo;
    private int recoveryEpoch;
    private JSONObject intent;
    private GwtGatewayKeyResult reviewed, result;
    private String rawBackup = "", reviewedRaw = "", storageRaw;
    private boolean enabled, activated, busy, storageFault, serviceAvailable, keyReady;
    private int epoch, historyEpoch, statusEpoch;
    private JavaScriptObject listener;

    public GatewayKeyTabUi() {
        VerticalPanel panel = new VerticalPanel(); panel.setWidth("100%"); panel.setSpacing(10);
        panel.getElement().getStyle().setProperty("tableLayout", "fixed");
        panel.getElement().setAttribute("role", "region"); panel.getElement().setAttribute("aria-label", MSGS.gatewayKeyTitle());
        panel.add(new Label(MSGS.gatewayKeyHelp())); panel.add(status); panel.add(keyStatus); panel.add(currentFingerprint);
        panel.add(new Label(MSGS.gatewayRecoveryTitle())); panel.add(new Label(MSGS.gatewayRecoveryHelp()));
        panel.add(recoveryRead); panel.add(recoveryNotice); panel.add(recoveryLink); panel.add(recoveryFingerprint);
        panel.add(recoveryCertificate); panel.add(recoveryGuide); panel.add(new Label(MSGS.gatewayRecoverySafety()));
        recoveryLink.setTarget("_blank"); recoveryLink.getElement().setAttribute("rel", "noopener noreferrer");
        recoveryLink.getElement().getStyle().setProperty("overflowWrap", "anywhere");
        recoveryFingerprint.getElement().getStyle().setProperty("overflowWrap", "anywhere");
        recoveryRead.addClickHandler(event -> readRecoveryInfo());
        recoveryCertificate.addClickHandler(event -> {
            if (recoveryInfo != null && !GatewayRecoveryFiles.certificate(recoveryInfo.certificatePem)) { recoveryNotice.setText(MSGS.gatewayRecoveryUnavailable()); }
        });
        recoveryGuide.addClickHandler(event -> {
            if (recoveryInfo != null && !GatewayRecoveryFiles.guide(recoveryGuideText())) { recoveryNotice.setText(MSGS.gatewayRecoveryUnavailable()); }
        });
        panel.add(new Label(MSGS.gatewayKeyBackupTitle())); panel.add(new Label(MSGS.gatewayKeyBackupSafety()));
        field(panel, MSGS.gatewayKeyPassword(), backupPassword); field(panel, MSGS.gatewayKeyConfirmPassword(), backupConfirmation);
        panel.add(new Label(MSGS.gatewayKeyPasswordHelp())); panel.add(create); panel.add(download);
        panel.add(new Label(MSGS.gatewayKeyRestoreTitle())); panel.add(new Label(MSGS.gatewayKeyMatchingOnly()));
        upload.getElement().setAttribute("accept", ".json,application/json"); field(panel, MSGS.gatewayKeyUpload(), upload);
        field(panel, MSGS.gatewayKeyRestorePassword(), restorePassword); panel.add(inspect); panel.add(inspection);
        confirmed.setText(MSGS.gatewayKeyRestoreConfirm()); panel.add(confirmed); panel.add(restore);
        panel.add(notice); panel.add(operation); panel.add(queryPending); panel.add(acknowledge);
        panel.add(readHistory); history.getElement().setAttribute("aria-label", MSGS.gatewayKeyHistory()); panel.add(history);
        field(panel, MSGS.gatewayKeyOriginalId(), originalId); originalId.setMaxLength(36); panel.add(query);
        panel.add(admissions); panel.add(generations); panel.add(handoffs); panel.add(archives);
        for (Label text : new Label[] {currentFingerprint, inspection, notice, operation}) {
            text.getElement().getStyle().setProperty("overflowWrap", "anywhere");
        }
        notice.getElement().setAttribute("role", "status"); operation.getElement().setAttribute("role", "status");
        status.addClickHandler(event -> readStatus()); create.addClickHandler(event -> submit(false));
        inspect.addClickHandler(event -> inspect()); restore.addClickHandler(event -> submit(true));
        query.addClickHandler(event -> original(originalId.getText())); queryPending.addClickHandler(event -> original(pendingId()));
        acknowledge.addClickHandler(event -> acknowledge()); readHistory.addClickHandler(event -> history());
        download.addClickHandler(event -> {
            if (downloadable() && !EncryptedGatewayKeyFiles.download(result.backupJson, result.operationId)) { notice.setText(MSGS.gatewayKeyUnavailable()); }
        });
        upload.addChangeHandler(event -> upload()); restorePassword.addKeyUpHandler(event -> invalidateReview());
        backupPassword.addKeyUpHandler(event -> render()); backupConfirmation.addKeyUpHandler(event -> render());
        listenInput(backupPassword.getElement(), this, false); listenInput(backupConfirmation.getElement(), this, false);
        listenInput(restorePassword.getElement(), this, true);
        backupPassword.addChangeHandler(event -> render()); backupConfirmation.addChangeHandler(event -> render());
        restorePassword.addChangeHandler(event -> invalidateReview());
        confirmed.addValueChangeHandler(event -> render()); originalId.addKeyUpHandler(event -> render());
        listenInput(originalId.getElement(), this, false); originalId.addChangeHandler(event -> render());
        history.addChangeHandler(event -> { if (history.getSelectedIndex() > 0) { originalId.setText(history.getSelectedValue()); } render(); });
        initWidget(panel); render();
    }
    public void enableForAdmin() { enabled = true; handoffs.enableForAdmin(); generations.enableForAdmin(); admissions.enableForAdmin(); archives.enableForAdmin(); render(); }
    public void refresh() {
        if (!enabled || !isAttached()) { return; }
        activated = true; epoch++; busy = false; serviceAvailable = false; keyReady = false;
        clearPasswords(); invalidateReview(); result = null;
        try {
            Storage storage = Storage.getLocalStorageIfSupported(); if (storage == null) { throw new IllegalStateException(); }
            storageRaw = storage.getItem(STORAGE); intent = storageRaw == null ? null : parseIntent(storageRaw); storageFault = false;
        } catch (Exception failure) { storageFault = true; notice.setText(MSGS.gatewayKeyStorageFault()); }
        recoveryInfo = null; recoveryFingerprint.setText(""); recoveryLink.setVisible(false); generations.recoveryAvailable(false);
        handoffs.refresh();
        admissions.refresh();
        archives.refresh();
        generations.refresh();
        render(); readStatus(); readRecoveryInfo(); history(); if (intent != null) { original(pendingId()); }
    }
    @Override protected void onAttach() { super.onAttach(); if (enabled) { listener = listen(this); } }
    @Override protected void onDetach() {
        epoch++; historyEpoch++; statusEpoch++; recoveryEpoch++; recoveryInfo = null; busy = false; activated = false; serviceAvailable = false; keyReady = false;
        clearPasswords(); rawBackup = "";
        upload.getElement().setPropertyString("value", ""); invalidateReview();
        unlisten(listener); listener = null; super.onDetach();
    }
    private boolean live(int requestEpoch) { return enabled && activated && isAttached() && requestEpoch == epoch && visible(getElement()); }
    private boolean draft() { return enabled && activated && serviceAvailable && !busy && !storageFault && intent == null; }
    private void clearPasswords() { backupPassword.setText(""); backupConfirmation.setText(""); restorePassword.setText(""); }
    private void invalidateReview() { reviewed = null; reviewedRaw = ""; confirmed.setValue(false); inspection.setText(""); render(); }
    private void render() {
        recoveryRead.setEnabled(enabled && activated && !busy);
        recoveryCertificate.setEnabled(enabled && activated && !busy && recoveryInfo != null);
        recoveryGuide.setEnabled(enabled && activated && !busy && recoveryInfo != null);
        boolean draft = draft();
        backupPassword.setEnabled(draft); backupConfirmation.setEnabled(draft); upload.setEnabled(draft); restorePassword.setEnabled(draft);
        create.setEnabled(draft && keyReady && GatewayKeyInputs.password(backupPassword.getText()) && backupPassword.getText().equals(backupConfirmation.getText()));
        inspect.setEnabled(draft && !rawBackup.isEmpty() && GatewayKeyInputs.password(restorePassword.getText()));
        confirmed.setEnabled(draft && reviewed != null && reviewed.restoreAllowed && reviewedRaw.equals(rawBackup));
        restore.setEnabled(confirmed.isEnabled() && Boolean.TRUE.equals(confirmed.getValue()) && GatewayKeyInputs.password(restorePassword.getText()));
        status.setEnabled(enabled && activated && !busy); readHistory.setEnabled(enabled && activated && !busy);
        queryPending.setEnabled(enabled && activated && !busy && intent != null);
        query.setEnabled(enabled && activated && !busy && GatewayKeyInputs.id(originalId.getText())); originalId.setEnabled(!busy);
        history.setEnabled(!busy); download.setEnabled(!busy && downloadable());
        acknowledge.setEnabled(!busy && !storageFault && intent != null && terminalForIntent());
        if (storageFault) { notice.setText(MSGS.gatewayKeyStorageFault()); }
        else if (intent != null && !terminalForIntent()) { notice.setText(MSGS.gatewayKeyPendingNotice()); }
    }
    private boolean downloadable() {
        return result != null && "SUCCEEDED".equals(result.state) && "ROOT_ORIGINAL".equals(result.resultSource)
                && "backup-create".equals(result.action) && GatewayKeyInputs.id(result.operationId) && validBackup(result.backupJson);
    }
    private boolean terminalForIntent() {
        if (intent == null || result == null || !pendingId().equals(result.operationId) || !text(intent, "action").equals(result.action)) { return false; }
        if ("SUCCEEDED".equals(result.state) && "ROOT_ORIGINAL".equals(result.resultSource)) {
            if ("backup-create".equals(result.action)) { return downloadable(); }
            return GatewayKeyInputs.digest(result.keySha256) && result.keySha256.equals(text(intent, "expectedKeySha256"));
        }
        if (("NOT_DISPATCHED".equals(result.state) && "SERVER_NO_DISPATCH".equals(result.resultSource) && "ADMISSION_BLOCKED".equals(result.error))
                || GatewayKeyInputs.originalAdmissionClosed(result.state,result.resultSource,result.error)) {
            return "backup-create".equals(result.action) || text(intent,"expectedKeySha256").equals(result.keySha256);
        }
        return "REJECTED".equals(result.state) && "SERVER_PREFLIGHT".equals(result.resultSource)
                && result.error != null && !"UNKNOWN".equals(result.error);
    }
    private String recoveryGuideText() {
        return "YOFC Kura\n" + GatewayRecoveryFiles.address(Window.Location.getHostName()) + "\n"
                + MSGS.gatewayRecoveryFingerprint() + " " + recoveryInfo.certificateSha256 + "\n\n"
                + MSGS.gatewayRecoveryHelp() + "\n\n" + MSGS.gatewayRecoverySafety() + "\n";
    }
    private void readRecoveryInfo() {
        if (!enabled || !activated) { return; }
        final int generation = epoch, request = ++recoveryEpoch;
        recoveryInfo = null; recoveryFingerprint.setText(""); recoveryLink.setVisible(false); generations.recoveryAvailable(false); render();
        Runnable unavailable = () -> {
            if (live(generation) && request == recoveryEpoch) { recoveryNotice.setText(MSGS.gatewayRecoveryUnavailable()); render(); }
        };
        passiveToken(generation, token -> recoveryService.getRecoveryInfo(token, new AsyncCallback<String>() {
            @Override public void onFailure(Throwable failure) { unavailable.run(); }
            @Override public void onSuccess(String raw) {
                if (!live(generation) || request != recoveryEpoch) { return; }
                String address = GatewayRecoveryFiles.address(Window.Location.getHostName());
                final GatewayRecoveryFiles.Info value;
                try { value = GatewayRecoveryFiles.info(raw); }
                catch (Exception failure) { unavailable.run(); return; }
                if (address.isEmpty()) { unavailable.run(); return; }
                recoveryInfo = value; recoveryNotice.setText("");
                recoveryFingerprint.setText(MSGS.gatewayRecoveryFingerprint() + " " + value.certificateSha256);
                recoveryLink.setHref(address); recoveryLink.setVisible(true); generations.recoveryAvailable(true); render();
            }
        }), unavailable);
    }
    private void readStatus() {
        final int generation = epoch, request = ++statusEpoch;
        serviceAvailable = false; keyReady = false; currentFingerprint.setText(""); invalidateReview();
        passiveToken(generation, value -> service.getStatus(value, new AsyncCallback<GwtGatewayKeyResult>() {
            @Override public void onFailure(Throwable failure) { if (live(generation) && request == statusEpoch) { unavailableStatus(); } }
            @Override public void onSuccess(GwtGatewayKeyResult value) {
                if (!live(generation) || request != statusEpoch) { return; }
                if (value == null || !"STATUS".equals(value.state) || !"ROOT_READ".equals(value.resultSource)
                        || !GatewayKeyInputs.digest(value.keySha256)) { unavailableStatus(); return; }
                serviceAvailable = true; keyReady = value.keyReady;
                keyStatus.setText((value.keyReady ? MSGS.gatewayKeyReady() : MSGS.gatewayKeyMissing()) + (value.legacyKey ? " " + MSGS.gatewayKeyLegacy() : ""));
                currentFingerprint.setText(MSGS.gatewayKeyCurrentFingerprint() + " " + value.keySha256);
                render();
            }
        }), () -> { if (request == statusEpoch) { unavailableStatus(); } });
    }
    private void unavailableStatus() {
        serviceAvailable = false; keyReady = false; currentFingerprint.setText("");
        keyStatus.setText(MSGS.gatewayKeyUnavailable()); render();
    }
    private void upload() {
        if (!draft()) { return; } final int generation = ++epoch; rawBackup = ""; restorePassword.setText(""); invalidateReview();
        EncryptedGatewayKeyFiles.read(upload, new EncryptedGatewayKeyFiles.Callback() {
            @Override public void failed() { if (live(generation)) { notice.setText(MSGS.gatewayKeyFileInvalid()); render(); } }
            @Override public void loaded(String raw) {
                if (!live(generation)) { return; }
                if (!validBackup(raw)) { failed(); return; } rawBackup = raw; notice.setText(""); render();
            }
        });
    }
    private void inspect() {
        if (!draft() || !validBackup(rawBackup) || !GatewayKeyInputs.password(restorePassword.getText())) { return; }
        final int generation = epoch; final String raw = rawBackup, password = restorePassword.getText(); busy = true; invalidateReview();
        token(generation, value -> service.inspectBackup(value, raw, password, new AsyncCallback<GwtGatewayKeyResult>() {
            @Override public void onFailure(Throwable failure) { if (live(generation)) { busy = false; notice.setText(MSGS.gatewayKeyUnavailable()); render(); } }
            @Override public void onSuccess(GwtGatewayKeyResult value) {
                if (!live(generation)) { return; } busy = false;
                if (value == null || !"INSPECTED".equals(value.state) || !GatewayKeyInputs.digest(value.keySha256)
                        || !GatewayKeyInputs.id(value.backupOperationId) || !value.backupOperationId.equals(text(JSONParser.parseStrict(raw).isObject(), "operationId"))) {
                    notice.setText(MSGS.gatewayKeyFileInvalid()); render(); return;
                }
                reviewed = value; reviewedRaw = raw;
                inspection.setText(MSGS.gatewayKeyBackupFingerprint() + " " + value.keySha256 + " · " + MSGS.gatewayKeyCreatedAt() + " " + value.createdAt);
                notice.setText(value.restoreAllowed && value.sameDeviceKey ? MSGS.gatewayKeyInspectionReady() : MSGS.gatewayKeyMismatch()); render();
            }
        }));
    }
    private void submit(boolean restoring) {
        if (!draft() || (restoring ? !restore.isEnabled() : !create.isEnabled())) { return; }
        final int generation = epoch; final String password = restoring ? restorePassword.getText() : backupPassword.getText();
        final String raw = restoring ? rawBackup : null, expected = restoring ? reviewed.keySha256 : "";
        busy = true; result = null; render();
        token(generation, token -> {
            String id = newId(); String action = restoring ? "restore" : "backup-create";
            if (!GatewayKeyInputs.id(id) || !persistIntent(id, action, expected)) { busy = false; clearPasswords(); render(); return; }
            clearPasswords(); operation.setText(MSGS.gatewayKeyOperation() + " " + id); render();
            AsyncCallback<GwtGatewayKeyResult> callback = new AsyncCallback<GwtGatewayKeyResult>() {
                @Override public void onFailure(Throwable failure) { if (live(generation)) { busy = false; notice.setText(MSGS.gatewayKeyUnknown()); render(); } }
                @Override public void onSuccess(GwtGatewayKeyResult value) { if (live(generation)) { busy = false; showOriginal(value, id); } }
            };
            // Exactly one mutating RPC. All recovery paths use getOperation with this saved UUID.
            if (restoring) { service.restoreBackup(token, id, raw, password, expected, callback); }
            else { service.createBackup(token, id, password, callback); }
        });
    }
    private void original(String id) {
        if (!enabled || !activated || busy || !GatewayKeyInputs.id(id)) { return; }
        final int generation = epoch; busy = true; render();
        token(generation, token -> service.getOperation(token, id, new AsyncCallback<GwtGatewayKeyResult>() {
            @Override public void onFailure(Throwable failure) { if (live(generation)) { busy = false; notice.setText(MSGS.gatewayKeyUnknown()); render(); } }
            @Override public void onSuccess(GwtGatewayKeyResult value) { if (live(generation)) { busy = false; showOriginal(value, id); } }
        }));
    }
    private void showOriginal(GwtGatewayKeyResult value, String id) {
        result = value != null && id.equals(value.operationId) ? value : null;
        operation.setText(MSGS.gatewayKeyOperation() + " " + id);
        boolean matches = intent == null || (pendingId().equals(id) && terminalForIntent());
        if (matches && result != null && "SUCCEEDED".equals(result.state) && "ROOT_ORIGINAL".equals(result.resultSource)) { notice.setText(MSGS.gatewayKeySuccess()); }
        else if(matches && result!=null && GatewayKeyInputs.originalAdmissionClosed(result.state,result.resultSource,result.error)){notice.setText(MSGS.gatewayKeyOriginalAdmissionClosed());}
        else if (matches && result != null && "NOT_DISPATCHED".equals(result.state) && "SERVER_NO_DISPATCH".equals(result.resultSource)) { notice.setText(MSGS.gatewayGenerationUnsent()); }
        else if (matches && result != null && "REJECTED".equals(result.state)
                && "SERVER_PREFLIGHT".equals(result.resultSource)) { notice.setText(MSGS.gatewayKeyRejected()); }
        else { notice.setText(MSGS.gatewayKeyUnknown()); }
        render();
    }
    private void acknowledge() {
        if (busy || storageFault || !terminalForIntent()) { return; }
        try {
            Storage storage = Storage.getLocalStorageIfSupported();
            if (storage == null || !storageRaw.equals(storage.getItem(STORAGE))) { throw new IllegalStateException(); }
            storage.removeItem(STORAGE); if (storage.getItem(STORAGE) != null) { throw new IllegalStateException(); }
            intent = null; storageRaw = null; reviewed = null; reviewedRaw = ""; rawBackup = "";
            upload.getElement().setPropertyString("value", ""); inspection.setText(""); confirmed.setValue(false); notice.setText("");
        } catch (Exception failure) { storageFault = true; }
        render(); history(); readStatus();
    }
    private void history() {
        if (!enabled || !activated) { return; } final int generation = epoch, request = ++historyEpoch;
        passiveToken(generation, token -> service.listOperations(token, new AsyncCallback<java.util.List<GwtGatewayKeyResult>>() {
            @Override public void onFailure(Throwable failure) { /* Keep a pending original ID and its result visible. */ }
            @Override public void onSuccess(java.util.List<GwtGatewayKeyResult> rows) {
                if (!live(generation) || request != historyEpoch || rows == null) { return; }
                history.clear(); history.addItem(MSGS.gatewayKeyHistory(), "");
                for (GwtGatewayKeyResult row : rows) {
                    if (row != null && GatewayKeyInputs.id(row.operationId)) { history.addItem(row.operationId, row.operationId); }
                }
            }
        }));
    }
    @FunctionalInterface private interface TokenAction { void run(GwtXSRFToken token); }
    private void passiveToken(int generation, TokenAction action) {
        passiveToken(generation, action, () -> {});
    }
    private void passiveToken(int generation, TokenAction action, Runnable failureAction) {
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { if (live(generation)) { failureAction.run(); } }
            @Override public void onSuccess(GwtXSRFToken value) { if (live(generation)) { action.run(value); } }
        });
    }
    private void token(int generation, TokenAction action) {
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { if (live(generation)) { busy = false; clearPasswords(); notice.setText(MSGS.gatewayKeyUnavailable()); render(); } }
            @Override public void onSuccess(GwtXSRFToken value) { if (live(generation)) { action.run(value); } }
        });
    }
    private boolean persistIntent(String id, String action, String expected) {
        JSONObject value = new JSONObject(); value.put("schema", new JSONString(STORAGE)); value.put("operationId", new JSONString(id));
        value.put("action", new JSONString(action)); value.put("expectedKeySha256", new JSONString(expected));
        try {
            Storage storage = Storage.getLocalStorageIfSupported();
            if (storage == null || storage.getItem(STORAGE) != null) { throw new IllegalStateException(); }
            String raw = value.toString(); storage.setItem(STORAGE, raw);
            if (!raw.equals(storage.getItem(STORAGE))) { throw new IllegalStateException(); }
            intent = value; storageRaw = raw; return true;
        } catch (Exception failure) { storageFault = true; notice.setText(MSGS.gatewayKeyStorageFault()); return false; }
    }
    private static JSONObject parseIntent(String raw) {
        if (raw.length() > 1024) { throw new IllegalArgumentException(); }
        JSONObject value = JSONParser.parseStrict(raw).isObject();
        if (value == null || value.size() != 4 || !STORAGE.equals(text(value, "schema")) || !GatewayKeyInputs.id(text(value, "operationId"))) { throw new IllegalArgumentException(); }
        String action = text(value, "action"), expected = text(value, "expectedKeySha256");
        if (!("backup-create".equals(action) && expected.isEmpty()) && !("restore".equals(action) && GatewayKeyInputs.digest(expected))) { throw new IllegalArgumentException(); }
        return value;
    }
    private String pendingId() { return intent == null ? null : text(intent, "operationId"); }
    private void storageChanged() {
        if (!enabled || !activated) { return; }
        epoch++; busy = false; storageFault = true; clearPasswords(); invalidateReview(); notice.setText(MSGS.gatewayKeyStorageFault()); render();
    }
    private static boolean validBackup(String raw) {
        try {
            if (raw == null || raw.isEmpty() || raw.length() > 49152) { return false; }
            JSONObject value = JSONParser.parseStrict(raw).isObject();
            String encrypted = text(value, "encrypted");
            return value.size() == 3 && FORMAT.equals(text(value, "format")) && GatewayKeyInputs.id(text(value, "operationId"))
                    && encrypted.length() >= 4 && encrypted.length() <= 32768 && encrypted.length() % 4 == 0 && encrypted.matches("[A-Za-z0-9+/]*={0,2}");
        } catch (Exception failure) { return false; }
    }
    private static String text(JSONObject object, String key) {
        if (object == null) { throw new IllegalArgumentException(); } JSONValue value = object.get(key);
        if (value == null || value.isString() == null) { throw new IllegalArgumentException(); } return value.isString().stringValue();
    }
    private static Button button(String text) { Button value = new Button(text); value.setStyleName("btn btn-default"); return value; }
    private static void field(VerticalPanel panel, String name, Widget input) {
        panel.add(new Label(name)); input.getElement().setAttribute("aria-label", name); input.setStyleName("form-control"); input.setWidth("100%");
        input.getElement().getStyle().setProperty("maxWidth", "560px"); panel.add(input);
        if (input instanceof PasswordTextBox) { input.getElement().setAttribute("autocomplete", "new-password"); ((PasswordTextBox) input).setMaxLength(512); }
    }
    private static native boolean visible(com.google.gwt.dom.client.Element element) /*-{ return !!(element && element.getClientRects().length); }-*/;
    private static native void listenInput(com.google.gwt.dom.client.Element input, GatewayKeyTabUi self, boolean review) /*-{
        input.addEventListener('input', $entry(function() {
            if (review) self.@org.eclipse.kura.web.client.ui.security.GatewayKeyTabUi::invalidateReview()();
            else self.@org.eclipse.kura.web.client.ui.security.GatewayKeyTabUi::render()();
        }));
    }-*/;
    private static native String newId() /*-{
        var crypto = $wnd.crypto; if (!crypto || !crypto.getRandomValues) return '';
        if (crypto.randomUUID) return crypto.randomUUID();
        var bytes = new Uint8Array(16); crypto.getRandomValues(bytes); bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128;
        var raw = ''; for (var i = 0; i < bytes.length; i++) raw += ('0' + bytes[i].toString(16)).slice(-2);
        return raw.slice(0,8)+'-'+raw.slice(8,12)+'-'+raw.slice(12,16)+'-'+raw.slice(16,20)+'-'+raw.slice(20);
    }-*/;
    private static native JavaScriptObject listen(GatewayKeyTabUi self) /*-{
        var listener = $entry(function(event) {
            if (event.key === 'yofc.kura.gateway-key.intent.v1' || event.key === null) self.@org.eclipse.kura.web.client.ui.security.GatewayKeyTabUi::storageChanged()();
        }); $wnd.addEventListener('storage', listener); return listener;
    }-*/;
    private static native void unlisten(JavaScriptObject listener) /*-{ if (listener) $wnd.removeEventListener('storage', listener); }-*/;
}
