/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.JavaScriptObject;
import com.google.gwt.json.client.*;
import com.google.gwt.storage.client.Storage;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.*;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Only preparation/verification/issuance here. Publication and startup stay on independent HTTPS. */
public final class GatewayKeyGenerationUi extends Composite {
    private static final Messages M = GWT.create(Messages.class);
    private static final String STORAGE = "yofc.kura.gateway-key-generation.workflow.v1";
    private static final String[] IDS = {"preparationId", "verificationId", "handoffId", "publicationId", "startOperationId"};
    private static final int RECENT_CLOSED_ATTEMPTS = 32;
    private final GwtGatewayKeyHandoffServiceAsync service = GWT.create(GwtGatewayKeyHandoffService.class);
    private final GwtSecurityTokenServiceAsync tokens = GWT.create(GwtSecurityTokenService.class);
    private final Button sourceButton = button(M.gatewayGenerationReadSource()), query = button(M.gatewayGenerationQuery()),
            prepare = button(M.gatewayGenerationPrepare()), download = button(M.gatewayKeyDownload()),
            verify = button(M.gatewayGenerationVerify()), planButton = button(M.gatewayGenerationPlan()),
            issue = button(M.gatewayGenerationIssue()), credential = button(M.gatewayGenerationCredential()),
            copy = button(M.gatewayGenerationCopy()), forget = button(M.gatewayGenerationForget()), replace = button(M.gatewayGenerationReplaceUnsent());
    private final PasswordTextBox password = new PasswordTextBox(), confirmation = new PasswordTextBox(), uploadPassword = new PasswordTextBox(), bearer = new PasswordTextBox();
    private final FileUpload upload = new FileUpload();
    private final CheckBox consent = new CheckBox(M.gatewayGenerationConsent());
    private final Label status = new Label(), sourceText = new Label(), replaceHelp = new Label(M.gatewayGenerationUnsentHelp());
    private final Anchor handoffLink = new Anchor(M.gatewayGenerationOpen());
    private final HTMLPanel progress = new HTMLPanel("progress", ""), details = new HTMLPanel("dl", ""), closedHistory = new HTMLPanel("ol", "");
    private GwtGatewayKeyGeneration source, prepared, verified, plan;
    private GwtGatewayKeyHandoff grant;
    private JSONObject workflow;
    private String stored, rawUpload = "";
    private boolean enabled, active, busy, fault;
    private int epoch, lockEpoch;
    private JavaScriptObject listener, release;
    private Runnable pending;

    public GatewayKeyGenerationUi() {
        HTMLPanel panel = new HTMLPanel("section", ""), title = text("h2", M.gatewayGenerationTitle());
        panel.add(title); panel.add(new Label(M.gatewayGenerationHelp())); panel.add(sourceButton); panel.add(sourceText);
        HTMLPanel first = form(M.gatewayGenerationPrepareTitle(), this::prepare);
        field(first, M.gatewayKeyPassword(), password, "new-password"); field(first, M.gatewayKeyConfirmPassword(), confirmation, "new-password");
        hint(first, password, confirmation);
        first.add(prepare); panel.add(first);
        HTMLPanel second = form(M.gatewayGenerationVerifyTitle(), this::verify);
        second.add(new Label(M.gatewayGenerationBackupHelp())); second.add(download);
        field(second, M.gatewayKeyUpload(), upload, null); upload.setName("encryptedBackup"); upload.getElement().setAttribute("accept", ".json,application/json");
        upload.getElement().setAttribute("required", ""); field(second, M.gatewayKeyRestorePassword(), uploadPassword, "current-password");
        hint(second, uploadPassword);
        second.add(verify); panel.add(second); panel.add(planButton);
        HTMLPanel third = form(M.gatewayGenerationIssueTitle(), this::issue);
        third.add(new Label(M.gatewayGenerationIssueHelp())); third.add(consent); third.add(issue); panel.add(third);
        requiredCheckbox(consent.getElement());
        panel.add(credential); field(panel, M.gatewayGenerationCredentialLabel(), bearer, "off");
        bearer.setReadOnly(true); bearer.getElement().removeAttribute("required"); bearer.getElement().removeAttribute("minlength");
        panel.add(copy); panel.add(forget); panel.add(new Label(M.gatewayGenerationOpenHelp())); panel.add(handoffLink); panel.add(query);
        handoffLink.setTarget("_blank"); handoffLink.getElement().setAttribute("rel", "noopener noreferrer"); handoffLink.setVisible(false);
        panel.add(progress); panel.add(status); panel.add(replaceHelp); panel.add(replace);
        String helpId=HTMLPanel.createUniqueId(); replaceHelp.getElement().setId(helpId); replace.getElement().setAttribute("aria-describedby",helpId);
        HTMLPanel disclosure = new HTMLPanel("details", ""); disclosure.add(text("summary", M.gatewayGenerationIds())); disclosure.add(details); disclosure.add(closedHistory); panel.add(disclosure);
        status.getElement().setAttribute("role", "status"); status.getElement().setAttribute("aria-atomic", "true");
        progress.getElement().setAttribute("aria-label", M.gatewayKeyHandoffLoading());
        details.getElement().getStyle().setProperty("overflowWrap", "anywhere"); sourceText.getElement().getStyle().setProperty("overflowWrap", "anywhere");
        prepare.getElement().setAttribute("type", "submit"); verify.getElement().setAttribute("type", "submit"); issue.getElement().setAttribute("type", "submit");
        sourceButton.addClickHandler(event -> readSource()); query.addClickHandler(event -> query()); planButton.addClickHandler(event -> readPlan());
        credential.addClickHandler(event -> credential()); copy.addClickHandler(event -> copy()); forget.addClickHandler(event -> clearSecrets());
        replace.addClickHandler(event -> replaceUnsent());
        download.addClickHandler(event -> { if (prepared != null && prepared.backupJson != null && !EncryptedGatewayKeyFiles.download(prepared.backupJson, prepared.operationId)) { status.setText(M.gatewayGenerationUnavailable()); } });
        upload.addChangeHandler(event -> upload()); initWidget(panel); render();
    }
    public void enableForAdmin() { enabled = true; render(); }
    public void recoveryAvailable(boolean available) {
        String address = GatewayRecoveryFiles.address(com.google.gwt.user.client.Window.Location.getHostName());
        handoffLink.setVisible(available && !address.isEmpty()); if (available && !address.isEmpty()) { handoffLink.setHref(address + "handoff"); }
    }
    public void refresh() {
        if (!enabled || !isAttached()) { return; } epoch++; active = true; busy = false; source = null; prepared = null; verified = null; plan = null; grant = null;
        clearSecrets(); sourceText.setText(""); rawUpload = ""; upload.getElement().setPropertyString("value", ""); workflow = null;
        try { Storage storage = storage(); stored = storage.getItem(STORAGE); if (stored != null) { workflow = parse(stored); } fault = false; }
        catch (Exception failure) { fault = true; status.setText(M.gatewayGenerationStorageFault()); }
        render();
    }
    @Override protected void onLoad() { super.onLoad(); listener = listen(this); }
    @Override protected void onDetach() { active = false; epoch++; clearSecrets(); unlisten(listener); listener = null; super.onDetach(); }
    private boolean live(int generation) { return enabled && active && isAttached() && epoch == generation; }
    private boolean ready() { return enabled && active && !busy; }
    private boolean succeeded(GwtGatewayKeyGeneration value, String id, String action) {
        return value != null && id.equals(value.operationId) && action.equals(value.action) && "SUCCEEDED".equals(value.state) && "ROOT_ORIGINAL".equals(value.resultSource);
    }
    private boolean prepared() { return workflow != null && succeeded(prepared, id("preparationId"), "generation-prepare"); }
    private boolean verified() { return prepared() && succeeded(verified, id("verificationId"), "generation-backup-verify")
            && id("preparationId").equals(verified.preparationId) && prepared.ringSha256.equals(verified.ringSha256) && prepared.backupSha256.equals(verified.backupSha256); }
    private boolean planned() { return verified() && plan != null && "PUBLICATION_PLAN".equals(plan.state)
            && id("preparationId").equals(plan.preparationId) && id("verificationId").equals(plan.verificationId)
            && prepared.ringSha256.equals(plan.ringSha256) && GatewayKeyInputs.digest(plan.cohortSha256); }
    private boolean signed(GwtGatewayKeyHandoff value) {
        return originalGrant(value) && "GRANT_RECORDED".equals(value.state);
    }
    private boolean originalGrant(GwtGatewayKeyHandoff value) {
        return prepared() && value != null && java.util.Set.of("GRANT_RECORDED","GRANT_REVOKING","GRANT_REVOKED").contains(value.state) && "ROOT_ORIGINAL".equals(value.resultSource)
                && "ORIGINAL_AUTHORIZATION_ONLY".equals(value.scope) && !value.startupAuthorized
                && id("handoffId").equals(value.handoffId) && id("preparationId").equals(value.preparationId)
                && id("verificationId").equals(value.verificationId) && id("publicationId").equals(value.publicationId)
                && id("startOperationId").equals(value.startOperationId) && prepared.ringSha256.equals(value.ringSha256)
                && GatewayKeyInputs.digest(value.cohortSha256);
    }
    private static boolean notDispatched(String state,String source,String error) {
        return ("NOT_DISPATCHED".equals(state) && "SERVER_NO_DISPATCH".equals(source) && "ADMISSION_BLOCKED".equals(error))
                || GatewayKeyInputs.originalAdmissionClosed(state,source,error);
    }
    private boolean unsent(GwtGatewayKeyGeneration value,String step,String action) {
        if (workflow==null || value==null || !id(step).equals(value.operationId) || !action.equals(value.action)
                || !notDispatched(value.state,value.resultSource,value.error)) { return false; }
        if ("preparationId".equals(step)) { return id("preparationId").equals(value.operationId)
                && text(workflow,"sourceKeySha256").equals(value.sourceKeySha256)
                && java.util.Objects.equals(workflow.get("sourceRingSha256").isNull()!=null?null:text(workflow,"sourceRingSha256"),value.sourceRingSha256); }
        return prepared() && id("preparationId").equals(value.preparationId) && prepared.ringSha256.equals(value.ringSha256) && prepared.backupSha256.equals(value.backupSha256);
    }
    private String unsentStep() {
        if (workflow==null) { return null; }
        if (sent("issuanceSent")) {
            if (verified() && originalGrant(grant) && "GRANT_REVOKED".equals(grant.state) && !grant.mutationWindowOpen) { return "revokedHandoff"; }
            return verified() && grant!=null && notDispatched(grant.state,grant.resultSource,grant.error)
                    && "ORIGINAL_AUTHORIZATION_ONLY".equals(grant.scope) && !grant.startupAuthorized && grant.token==null
                    && id("handoffId").equals(grant.handoffId) && id("preparationId").equals(grant.preparationId)
                    && id("verificationId").equals(grant.verificationId) && id("publicationId").equals(grant.publicationId)
                    && id("startOperationId").equals(grant.startOperationId) && prepared.ringSha256.equals(grant.ringSha256)
                    && GatewayKeyInputs.digest(grant.cohortSha256)?(GatewayKeyInputs.originalAdmissionClosed(grant.state,grant.resultSource,grant.error)?"closedHandoff":"handoffId"):null;
        }
        if (sent("verificationSent")) { return unsent(verified,"verificationId","generation-backup-verify")?"verificationId":null; }
        return sent("preparationSent") && unsent(prepared,"preparationId","generation-prepare")?"preparationId":null;
    }
    private boolean closedStep(){
        String step=unsentStep();if(step==null)return false;if("closedHandoff".equals(step))return true;
        GwtGatewayKeyGeneration value="preparationId".equals(step)?prepared:"verificationId".equals(step)?verified:null;
        return value!=null && GatewayKeyInputs.originalAdmissionClosed(value.state,value.resultSource,value.error);
    }
    private String generationMessage(String success) { return "revokedHandoff".equals(unsentStep())?M.gatewayGenerationRevoked():closedStep()?M.gatewayKeyOriginalAdmissionClosed():unsentStep()!=null?M.gatewayGenerationUnsent():success; }
    private void render() {
        boolean ready = ready(), writable = ready && !fault && release == null;
        sourceButton.setEnabled(ready); query.setEnabled(ready && workflow != null);
        prepare.setEnabled(writable && !sent("preparationSent") && source != null && "SOURCE_RECORDED".equals(source.state));
        download.setEnabled(ready && prepared() && prepared.backupJson != null);
        verify.setEnabled(writable && prepared() && !sent("verificationSent")); planButton.setEnabled(ready && verified());
        issue.setEnabled(writable && planned() && !sent("issuanceSent"));
        credential.setEnabled(ready && signed(grant)); copy.setEnabled(ready && !bearer.getText().isEmpty());
        replace.setVisible(unsentStep()!=null); replaceHelp.setVisible(unsentStep()!=null); replace.setEnabled(writable && unsentStep()!=null);
        replace.setText("revokedHandoff".equals(unsentStep())?M.gatewayGenerationReissue():closedStep()?M.gatewayGenerationReplaceClosed():M.gatewayGenerationReplaceUnsent());
        replaceHelp.setText("revokedHandoff".equals(unsentStep())?M.gatewayGenerationReissueHelp():closedStep()?M.gatewayGenerationClosedHelp():M.gatewayGenerationUnsentHelp());
        for (Widget input : new Widget[] {password, confirmation, uploadPassword, upload, consent}) {
            if (input instanceof HasEnabled) { ((HasEnabled)input).setEnabled(busy == false && fault == false); }
        }
        progress.setVisible(busy); details.clear(); closedHistory.clear();
        if (workflow != null) { for (String name : IDS) { details.add(text("dt", name)); details.add(text("dd", id(name))); } }
        if (workflow!=null && workflow.get("closedAttempts")!=null) {
            JSONArray attempts=workflow.get("closedAttempts").isArray();
            for (int i=0;i<attempts.size();i++) {
                JSONObject prior=attempts.get(i).isObject(); HTMLPanel item=new HTMLPanel("li",""), ids=new HTMLPanel("dl","");
                item.add(text("p",("revokedHandoff".equals(text(prior,"step"))?M.gatewayGenerationRevoked():prior.get("resultSource")!=null?M.gatewayKeyOriginalAdmissionClosed():M.gatewayGenerationClosedUnsent())+" "+text(prior,"step")));
                for (String name:IDS) { ids.add(text("dt",name)); ids.add(text("dd",text(prior,name))); } item.add(ids); closedHistory.add(item);
            }
        }
    }
    private int begin() { int generation = ++epoch; busy = true; status.setText(""); render(); return generation; }
    private void finish(int generation, String message) {
        if (lockEpoch == generation || epoch == generation) { pending = null; } release(generation);
        if (live(generation)) { busy = false; status.setText(message); render(); }
    }
    @FunctionalInterface private interface Action { void run(GwtXSRFToken token); }
    private void token(int generation, Action action) {
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnavailable()); }
            @Override public void onSuccess(GwtXSRFToken token) { if (live(generation)) { action.run(token); } else { finish(generation, ""); } }
        });
    }
    private void readSource() {
        if (!ready()) { return; } int generation = begin();
        token(generation, token -> service.getGenerationSource(token, new AsyncCallback<GwtGatewayKeyGeneration>() {
            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnavailable()); }
            @Override public void onSuccess(GwtGatewayKeyGeneration value) {
                if (live(generation)) {
                    source = value; sourceText.setText(value != null && "SOURCE_RECORDED".equals(value.state) ? M.gatewayGenerationSourceReady() + " " + value.sourceKeySha256 : "");
                }
                finish(generation, source != null && "SOURCE_RECORDED".equals(source.state) ? M.gatewayGenerationSourceReady() : M.gatewayGenerationUnavailable());
            }
        }));
    }
    private void prepare() {
        if (!ready() || fault || sent("preparationSent") || source == null) { return; }
        String pass = password.getText();
        if (!GatewayKeyInputs.password(pass)) { invalid(password, M.gatewayGenerationPasswordMismatch()); return; }
        if (!pass.equals(confirmation.getText())) { invalid(confirmation, M.gatewayGenerationPasswordMismatch()); return; }
        int generation = begin(); password.setText(""); confirmation.setText("");
        token(generation, token -> lock(generation, () -> {
            JSONObject value = workflow==null?new JSONObject():parse(stored); value.put("schema", new JSONString(STORAGE));
            if (workflow==null) { for (String name : IDS) { value.put(name, new JSONString(newId())); } }
            value.put("sourceKeySha256", new JSONString(source.sourceKeySha256));
            value.put("sourceRingSha256", source.sourceRingSha256 == null ? JSONNull.getInstance() : new JSONString(source.sourceRingSha256));
            value.put("preparationSent", JSONBoolean.getInstance(true)); value.put("verificationSent", JSONBoolean.getInstance(false)); value.put("issuanceSent", JSONBoolean.getInstance(false));
            persist(value);
            service.prepareGeneration(token, id("preparationId"), source.sourceKeySha256, source.sourceRingSha256, pass, result(generation, valueResult -> {
                prepared = valueResult; return generationMessage(prepared() ? M.gatewayGenerationPrepared() : M.gatewayGenerationUnknown());
            }));
        }));
    }
    private void upload() {
        rawUpload = ""; int generation = ++epoch; busy = false; render();
        EncryptedGatewayKeyFiles.read(upload, new EncryptedGatewayKeyFiles.Callback() {
            @Override public void failed() { if (live(generation)) { status.setText(M.gatewayGenerationBadBackup()); } }
            @Override public void loaded(String raw) {
                if (!live(generation)) { return; }
                try {
                    JSONObject b = JSONParser.parseStrict(raw).isObject();
                    JSONObject original = prepared() ? JSONParser.parseStrict(prepared.backupJson).isObject() : null;
                    if (original == null || b == null || b.size() != 3 || !"yofc-kura-gateway-key-generations-v1".equals(text(b, "format"))
                            || !id("preparationId").equals(text(b, "operationId")) || !text(original, "encrypted").equals(text(b, "encrypted"))) { throw new IllegalArgumentException(); }
                    rawUpload = raw; status.setText(M.gatewayGenerationUploadReady());
                } catch (Exception failure) { status.setText(M.gatewayGenerationBadBackup()); }
            }
        });
    }
    private void verify() {
        if (!ready() || fault || !prepared() || sent("verificationSent")) { return; }
        String pass = uploadPassword.getText(), backup = rawUpload;
        if (backup.isEmpty()) { invalid(upload, M.gatewayGenerationBadBackup()); return; }
        if (!GatewayKeyInputs.password(pass)) { invalid(uploadPassword, M.gatewayGenerationBadBackup()); return; }
        int generation = begin(); uploadPassword.setText("");
        token(generation, token -> lock(generation, () -> {
            JSONObject value = parse(stored); value.put("verificationSent", JSONBoolean.getInstance(true)); persist(value);
            service.verifyGenerationBackup(token, id("verificationId"), id("preparationId"), prepared.ringSha256, backup, pass,
                    result(generation, valueResult -> { verified = valueResult; return generationMessage(verified() ? M.gatewayGenerationVerified() : M.gatewayGenerationUnknown()); }));
        }));
    }
    private void readPlan() {
        if (!ready() || !verified()) { return; } int generation = begin();
        token(generation, token -> service.getPublicationPlan(token, id("preparationId"), id("verificationId"), prepared.ringSha256,
                result(generation, value -> { plan = value; return planned() ? M.gatewayGenerationPlanReady() : M.gatewayGenerationUnavailable(); })));
    }
    private void issue() {
        if (!ready() || fault || !planned() || sent("issuanceSent") || !Boolean.TRUE.equals(consent.getValue())) { return; }
        int generation = begin();
        token(generation, token -> lock(generation, () -> {
            JSONObject value = parse(stored); value.put("issuanceSent", JSONBoolean.getInstance(true)); persist(value);
            GwtGatewayKeyHandoffRequest request = new GwtGatewayKeyHandoffRequest(); request.handoffId = id("handoffId");
            request.preparationId = id("preparationId"); request.verificationId = id("verificationId"); request.publicationId = id("publicationId");
            request.startOperationId = id("startOperationId"); request.ringSha256 = plan.ringSha256; request.cohortSha256 = plan.cohortSha256;
            service.createHandoff(token, request, new AsyncCallback<GwtGatewayKeyHandoff>() {
                @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnknown()); }
                @Override public void onSuccess(GwtGatewayKeyHandoff value) {
                    if (value != null) { value.token = null; } if (live(generation)) { grant = value; }
                    finish(generation, live(generation)?generationMessage(signed(value) ? M.gatewayGenerationIssued() : M.gatewayGenerationUnknown()):"");
                }
            });
        }));
    }
    private void query() {
        if (!ready() || workflow == null) { return; } int generation = begin();
        token(generation, token -> service.getGenerationOperation(token, id("preparationId"), new AsyncCallback<GwtGatewayKeyGeneration>() {
            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnknown()); }
            @Override public void onSuccess(GwtGatewayKeyGeneration p) {
                if (!live(generation)) { finish(generation, ""); return; } prepared = p;
                if (!sent("verificationSent")) { finish(generation, generationMessage(prepared() ? M.gatewayGenerationPrepared() : M.gatewayGenerationUnknown())); return; }
                service.getGenerationOperation(token, id("verificationId"), new AsyncCallback<GwtGatewayKeyGeneration>() {
                    @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnknown()); }
                    @Override public void onSuccess(GwtGatewayKeyGeneration v) {
                        if (!live(generation)) { finish(generation, ""); return; } verified = v;
                        if (!sent("issuanceSent")) { finish(generation, generationMessage(verified() ? M.gatewayGenerationVerified() : M.gatewayGenerationUnknown())); return; }
                        service.getHandoff(token, id("handoffId"), new AsyncCallback<GwtGatewayKeyHandoff>() {
                            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnknown()); }
                            @Override public void onSuccess(GwtGatewayKeyHandoff h) {
                                if (h != null) { h.token = null; } if (live(generation)) { grant = h; }
                                finish(generation, live(generation)?generationMessage(signed(h) ? M.gatewayGenerationIssued() : M.gatewayGenerationUnknown()):"");
                            }
                        });
                    }
                });
            }
        }));
    }
    /** Only an original no-dispatch or positively revoked unused authority permits new IDs. */
    private void replaceUnsent() {
        final String step=unsentStep(); if (!ready() || fault || step==null) { return; }
        int generation=begin();
        token(generation,token->lock(generation,()->{
            if ("handoffId".equals(step) || "revokedHandoff".equals(step) || "closedHandoff".equals(step)) {
                service.getHandoff(token,id("handoffId"),new AsyncCallback<GwtGatewayKeyHandoff>() {
                    @Override public void onFailure(Throwable failure) { finish(generation,M.gatewayGenerationUnknown()); }
                    @Override public void onSuccess(GwtGatewayKeyHandoff value) {
                        if (value!=null) { value.token=null; } if (live(generation)) { grant=value; closeUnsent(generation,step); } else { finish(generation,""); }
                    }
                });
            } else {
                service.getGenerationOperation(token,id(step),new AsyncCallback<GwtGatewayKeyGeneration>() {
                    @Override public void onFailure(Throwable failure) { finish(generation,M.gatewayGenerationUnknown()); }
                    @Override public void onSuccess(GwtGatewayKeyGeneration value) {
                        if (live(generation)) { if ("preparationId".equals(step)) { prepared=value; } else { verified=value; } closeUnsent(generation,step); }
                        else { finish(generation,""); }
                    }
                });
            }
        }));
    }
    private void closeUnsent(int generation,String step) {
        if (!step.equals(unsentStep())) { finish(generation,M.gatewayGenerationUnknown()); return; }
        try {
            boolean rootClosed=closedStep();JSONObject next=parse(stored), closed=new JSONObject();
            JSONArray previous=next.get("closedAttempts")==null?new JSONArray():next.get("closedAttempts").isArray();
            JSONArray attempts=new JSONArray();
            // The server retains the proofs for these closed steps. The browser only displays the most recent ones.
            for (int i=Math.max(0,previous.size()-RECENT_CLOSED_ATTEMPTS+1);i<previous.size();i++) {
                attempts.set(attempts.size(),previous.get(i));
            }
            closed.put("step",new JSONString(step)); for (String name:IDS) { closed.put(name,new JSONString(id(name))); } attempts.set(attempts.size(),closed); next.put("closedAttempts",attempts);
            if(rootClosed)closed.put("resultSource",new JSONString("ROOT_ADMISSION_CLOSED"));
            if ("preparationId".equals(step)) {
                for (String name:IDS) { next.put(name,new JSONString(newId())); } next.put("preparationSent",JSONBoolean.getInstance(false));
            } else if ("revokedHandoff".equals(step) || "closedHandoff".equals(step)) {
                for (String name:new String[]{"handoffId","publicationId","startOperationId"}) { next.put(name,new JSONString(newId())); }
            } else { next.put(step,new JSONString(newId())); }
            if (!"handoffId".equals(step) && !"revokedHandoff".equals(step) && !"closedHandoff".equals(step)) { next.put("verificationSent",JSONBoolean.getInstance(false)); }
            next.put("issuanceSent",JSONBoolean.getInstance(false)); persist(next);
            if ("preparationId".equals(step)) { source=null; prepared=null; sourceText.setText(""); }
            if (!"handoffId".equals(step) && !"revokedHandoff".equals(step) && !"closedHandoff".equals(step)) { verified=null; rawUpload=""; upload.getElement().setPropertyString("value",""); }
            plan=null; grant=null; consent.setValue(false); clearSecrets(); finish(generation,("revokedHandoff".equals(step) || "closedHandoff".equals(step))?M.gatewayGenerationReissueReady():rootClosed?M.gatewayGenerationNewClosed():M.gatewayGenerationNewUnsent());
            // The helper button disappears. Move focus to the next explicit action, without submitting it.
            if ("preparationId".equals(step)) { sourceButton.setFocus(true); }
            else if ("verificationId".equals(step)) { upload.getElement().focus(); }
            else { planButton.setFocus(true); }
        } catch (Exception failure) { fault=true; finish(generation,M.gatewayGenerationStorageFault()); }
    }
    private void credential() {
        if (!ready() || workflow == null) { return; } bearer.setText(""); int generation = begin();
        token(generation, token -> service.getHandoffToken(token, id("handoffId"), new AsyncCallback<GwtGatewayKeyHandoff>() {
            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnavailable()); }
            @Override public void onSuccess(GwtGatewayKeyHandoff value) {
                if (!live(generation)) { if (value != null) { value.token = null; } finish(generation, ""); return; }
                boolean valid = signed(value)
                        && value.token != null && value.token.matches("KURA-HANDOFF-1\\." + id("handoffId") + "\\.[0-9a-f]{64}");
                if (live(generation) && valid) { bearer.setText(value.token); } if (value != null) { value.token = null; }
                finish(generation, valid ? M.gatewayGenerationCopyHelp() : M.gatewayGenerationUnavailable());
            }
        }));
    }
    @FunctionalInterface private interface Outcome { String apply(GwtGatewayKeyGeneration value); }
    private AsyncCallback<GwtGatewayKeyGeneration> result(int generation, Outcome outcome) {
        return new AsyncCallback<GwtGatewayKeyGeneration>() {
            @Override public void onFailure(Throwable failure) { finish(generation, M.gatewayGenerationUnknown()); }
            @Override public void onSuccess(GwtGatewayKeyGeneration value) { String message = live(generation) ? outcome.apply(value) : ""; finish(generation, message); }
        };
    }
    private void lock(int generation, Runnable action) { pending = action; acquire(generation); }
    private void locked(int generation) {
        if (!live(generation)) { finish(generation, ""); return; }
        try { if (!java.util.Objects.equals(stored, storage().getItem(STORAGE))) { throw new IllegalStateException(); } pending.run(); }
        catch (Exception failure) { fault = true; finish(generation, M.gatewayGenerationStorageFault()); }
    }
    private void lockFailed(int generation) { fault = true; finish(generation, M.gatewayGenerationStorageFault()); }
    private static Storage storage() { Storage storage = Storage.getLocalStorageIfSupported(); if (storage == null) { throw new IllegalStateException(); } return storage; }
    private void persist(JSONObject value) {
        String raw = value.toString(); parse(raw); if (!java.util.Objects.equals(stored, storage().getItem(STORAGE))) { throw new IllegalStateException(); }
        storage().setItem(STORAGE, raw); if (!raw.equals(storage().getItem(STORAGE))) { throw new IllegalStateException(); } stored = raw; workflow = value;
    }
    private static JSONObject parse(String raw) {
        if (raw == null || raw.length() > 16384) { throw new IllegalArgumentException(); }
        JSONObject value = JSONParser.parseStrict(raw).isObject();
        if (value == null || (value.size()!=11 && !(value.size()==12 && value.get("closedAttempts")!=null)) || !STORAGE.equals(text(value, "schema"))) { throw new IllegalArgumentException(); }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String name : IDS) { String id = text(value, name); if (!GatewayKeyInputs.id(id) || !seen.add(id)) { throw new IllegalArgumentException(); } }
        if (!GatewayKeyInputs.digest(text(value, "sourceKeySha256"))) { throw new IllegalArgumentException(); }
        JSONValue ring = value.get("sourceRingSha256"); if (ring == null || (ring.isNull() == null && !GatewayKeyInputs.digest(text(value, "sourceRingSha256")))) { throw new IllegalArgumentException(); }
        for (String name : new String[] {"preparationSent", "verificationSent", "issuanceSent"}) { if (value.get(name) == null || value.get(name).isBoolean() == null) { throw new IllegalArgumentException(); } }
        if ((!value.get("preparationSent").isBoolean().booleanValue() && (value.get("verificationSent").isBoolean().booleanValue() || value.get("issuanceSent").isBoolean().booleanValue()))
                || (value.get("issuanceSent").isBoolean().booleanValue() && !value.get("verificationSent").isBoolean().booleanValue())) { throw new IllegalArgumentException(); }
        if (value.get("closedAttempts")!=null) {
            JSONArray attempts=value.get("closedAttempts").isArray(); if (attempts==null || attempts.size()>RECENT_CLOSED_ATTEMPTS) { throw new IllegalArgumentException(); }
            for (int i=0;i<attempts.size();i++) {
                JSONObject closed=attempts.get(i).isObject(); if (closed==null || (closed.size()!=6 && !(closed.size()==7 && "ROOT_ADMISSION_CLOSED".equals(text(closed,"resultSource"))))
                        || !java.util.Set.of("preparationId","verificationId","handoffId","revokedHandoff","closedHandoff").contains(text(closed,"step"))) { throw new IllegalArgumentException(); }
                java.util.Set<String> ids=new java.util.HashSet<>();
                for (String name:IDS) { String id=text(closed,name); if (!GatewayKeyInputs.id(id) || !ids.add(id)) { throw new IllegalArgumentException(); } }
            }
        }
        return value;
    }
    private String id(String name) { return text(workflow, name); }
    private boolean sent(String name) { return workflow != null && workflow.get(name).isBoolean().booleanValue(); }
    private static String text(JSONObject value, String key) { JSONValue item = value == null ? null : value.get(key); if (item == null || item.isString() == null) { throw new IllegalArgumentException(); } return item.isString().stringValue(); }
    private void storageChanged() { fault = true; epoch++; busy = false; clearSecrets(); status.setText(M.gatewayGenerationStorageFault()); render(); }
    private void pageHiding() { epoch++; busy = false; clearSecrets(); }
    private void clearSecrets() { password.setText(""); confirmation.setText(""); uploadPassword.setText(""); bearer.setText(""); render(); }
    private void invalid(Widget input, String message) { status.setText(message); invalid(input.getElement(), message); }
    private void copy() { if (!bearer.getText().isEmpty()) { copy(bearer.getText()); } }
    private static HTMLPanel text(String tag, String value) { HTMLPanel p = new HTMLPanel(tag, ""); p.getElement().setInnerText(value); return p; }
    private static Button button(String value) { Button b = new Button(value); b.getElement().setAttribute("type", "button"); b.getElement().getStyle().setProperty("minBlockSize", "48px"); return b; }
    private static HTMLPanel form(String title, Runnable action) {
        HTMLPanel form = new HTMLPanel("form", ""), fieldset = new HTMLPanel("fieldset", ""); String id = HTMLPanel.createUniqueId();
        HTMLPanel legend = text("legend", title); legend.getElement().setId(id); fieldset.add(legend); form.add(fieldset);
        form.getElement().setAttribute("aria-labelledby", id); form.getElement().setAttribute("method", "post");
        form.getElement().setAttribute("action", GWT.getModuleBaseURL() + "gatewayKeyHandoff"); submit(form.getElement(), action);
        // Controls are appended to the fieldset, while its parent remains the actual native form.
        return new FieldForm(form, fieldset);
    }
    private static final class FieldForm extends HTMLPanel {
        private final HTMLPanel fieldset;
        FieldForm(HTMLPanel form, HTMLPanel fieldset) { super("div", ""); this.fieldset = fieldset; super.add(form); }
        @Override public void add(Widget child) { fieldset.add(child); }
    }
    private static void field(HTMLPanel panel, String label, Widget input, String autocomplete) {
        String id = HTMLPanel.createUniqueId(); input.getElement().setId(id); HTMLPanel l = text("label", label); l.getElement().setAttribute("for", id);
        panel.add(l); panel.add(input); input.getElement().getStyle().setProperty("display", "block"); input.getElement().getStyle().setProperty("maxWidth", "100%");
        input.getElement().getStyle().setProperty("minBlockSize", "48px"); input.getElement().getStyle().setProperty("fontSize", "max(1rem, 1em)");
        input.getElement().setAttribute("name", id);
        clearValidationOnInput(input.getElement());
        if (autocomplete != null) { input.getElement().setAttribute("autocomplete", autocomplete); }
        if (input instanceof PasswordTextBox) { input.getElement().setAttribute("required", ""); input.getElement().setAttribute("minlength", "12"); ((PasswordTextBox)input).setMaxLength(512); }
    }
    private static void hint(HTMLPanel panel, Widget... inputs) {
        Label help = new Label(M.gatewayKeyPasswordHelp()); String id = HTMLPanel.createUniqueId(); help.getElement().setId(id); panel.add(help);
        for (Widget input : inputs) { input.getElement().setAttribute("aria-describedby", id); }
    }
    private static native void submit(com.google.gwt.dom.client.Element form, Runnable action) /*-{
        form.addEventListener('submit', $entry(function(event) { event.preventDefault(); action.@java.lang.Runnable::run()(); }));
    }-*/;
    private static native void requiredCheckbox(com.google.gwt.dom.client.Element element) /*-{ var input = element.querySelector('input'); if (input) input.required = true; }-*/;
    private static native void invalid(com.google.gwt.dom.client.Element input, String message) /*-{
        input.setAttribute('aria-invalid', 'true'); input.setCustomValidity(message); input.reportValidity();
    }-*/;
    private static native void clearValidationOnInput(com.google.gwt.dom.client.Element input) /*-{
        input.addEventListener('input', function() { input.removeAttribute('aria-invalid'); input.setCustomValidity(''); });
    }-*/;
    private static native String newId() /*-{ return $wnd.crypto && $wnd.crypto.randomUUID ? $wnd.crypto.randomUUID() : ''; }-*/;
    private native void acquire(int generation) /*-{
        var self = this;
        if (!$wnd.navigator.locks) { self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::lockFailed(I)(generation); return; }
        $wnd.navigator.locks.request('yofc-kura-key-generation-workflow', {ifAvailable:true}, function(lock) {
            if (!lock) { self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::lockFailed(I)(generation); return; }
            return new $wnd.Promise(function(resolve) {
                self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::release = resolve;
                self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::lockEpoch = generation;
                $entry(function() { self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::locked(I)(generation); })();
            });
        }).then(null, $entry(function() { self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::lockFailed(I)(generation); }));
    }-*/;
    private native void release(int generation) /*-{
        if (this.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::lockEpoch !== generation) return;
        var resolve = this.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::release;
        this.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::release = null; if (resolve) resolve();
    }-*/;
    private native void copy(String value) /*-{
        var self = this;
        if (!$wnd.navigator.clipboard) return;
        $wnd.navigator.clipboard.writeText(value).then($entry(function() {
            self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::clearSecrets()();
        }), function() {});
    }-*/;
    private static native JavaScriptObject listen(GatewayKeyGenerationUi self) /*-{
        var listener = $entry(function(event) {
            if (event.key === 'yofc.kura.gateway-key-generation.workflow.v1' || event.key === null) self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::storageChanged()();
        }), hiding = $entry(function() { self.@org.eclipse.kura.web.client.ui.security.GatewayKeyGenerationUi::pageHiding()(); });
        $wnd.addEventListener('storage', listener); $wnd.addEventListener('pagehide', hiding); return {storage:listener, hiding:hiding};
    }-*/;
    private static native void unlisten(JavaScriptObject listener) /*-{
        if (listener) { $wnd.removeEventListener('storage', listener.storage); $wnd.removeEventListener('pagehide', listener.hiding); }
    }-*/;
}
