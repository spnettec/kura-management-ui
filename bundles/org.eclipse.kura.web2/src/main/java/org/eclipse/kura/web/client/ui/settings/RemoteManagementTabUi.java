/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.settings;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.Tab;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.PublicPemFiles;
import org.eclipse.kura.web.shared.model.RemoteIdentityRequest;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.client.util.RemoteIdentityRequestJournal;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;
import org.eclipse.kura.web.shared.model.GwtRemoteStatus;
import org.eclipse.kura.web.shared.model.GwtRemoteEnrollment;
import com.google.gwt.user.client.ui.CheckBox;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtRemoteManagementService;
import org.eclipse.kura.web.shared.service.GwtRemoteManagementServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.html.Paragraph;
import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Timer;
import com.google.gwt.dom.client.Document;
import com.google.gwt.dom.client.LabelElement;
import com.google.gwt.user.client.ui.HTMLPanel;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.TextArea;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.FormPanel;
import com.google.gwt.user.client.ui.ListBox;
import com.google.gwt.user.client.ui.FileUpload;
import java.util.List;
import java.util.ArrayList;

public class RemoteManagementTabUi extends Composite implements Tab {
    private static final Messages MSGS = GWT.create(Messages.class);
    private final GwtRemoteManagementServiceAsync service = GWT.create(GwtRemoteManagementService.class);
    private final GwtSecurityTokenServiceAsync tokens = GWT.create(GwtSecurityTokenService.class);
    private final TextBox gateway = new TextBox();
    private final TextArea csr = new TextArea();
    private final Button downloadCsr = new Button();
    private final List<FileUpload> certificateFiles = new ArrayList<>();
    private int publicFileEpoch;
    private boolean publicFileReading;
    private final Label fingerprint = new Label();
    private final Button prepare = new Button();
    private final Label remoteState = new Label();
    private final Button readState = new Button();
    private final Button switchRemote = new Button();
    private final CheckBox confirmRemote = new CheckBox();
    private GwtRemoteStatus current;
    private String requestId;
    private String requestGateway;
    private final ListBox requests=new ListBox();
    private final Button readRequests=new Button();
    private final Button newRequest=new Button();
    private final TextBox endpoint=new TextBox();
    private final TextArea clientChain=new TextArea(), issuerCa=new TextArea(), consoleCa=new TextArea();
    private final Button stage=new Button();
    private final Label certificateSummary=new Label();
    private List<GwtRemoteIdentity> identities=new ArrayList<>();
    private String preparedRequest;
    private boolean certificateBusy;
    private boolean certificateDraftChanged;
    private int requestsEpoch;
    private GwtRemoteIdentity stagedIdentity;
    private GwtRemoteEnrollment enrollment;
    private final Label enrollmentState=new Label();
    private final Button readEnrollment=new Button();
    private final Button bind=new Button();
    private final CheckBox confirmEnrollment=new CheckBox();
    private boolean enrollmentBusy, enrollmentReadRequired, enrollmentStatusReadRequired;
    private int enrollmentEpoch;
    private RemoteIdentityRenewalUi renewal;
    private boolean renewalLocked;
    private final RemoteIdentityRequestJournal requestJournal=new RemoteIdentityRequestJournal();
    private RemoteIdentityRequest retainedRequest;
    private final TextBox originalRequestId=new TextBox();
    private final Label originalRequestStatus=new Label();
    private boolean requestStorageBlocked,requestObservedHere;
    private int csrEpoch;

    public RemoteManagementTabUi() {
        FlowPanel panel = new FlowPanel(); panel.setWidth("100%");
        panel.getElement().getStyle().setProperty("display","grid");
        panel.getElement().getStyle().setProperty("gridTemplateColumns","minmax(0,1fr)");
        panel.getElement().getStyle().setProperty("rowGap","8px");
        panel.getElement().getStyle().setProperty("justifyItems","start");
        panel.getElement().getStyle().setProperty("overflowWrap","anywhere");
        this.readState.setText(MSGS.remoteManagementReadStatus());
        this.readState.addClickHandler(e -> loadRemote(false,true));panel.add(this.readState);panel.add(this.remoteState);
        this.confirmRemote.setText(MSGS.remoteManagementConfirmSwitch());
        this.confirmRemote.setEnabled(false);this.confirmRemote.addValueChangeHandler(e -> updateSwitch());panel.add(this.confirmRemote);
        this.switchRemote.setText(MSGS.remoteManagementEnable());this.switchRemote.setEnabled(false);
        this.switchRemote.addClickHandler(e -> changeRemote());panel.add(this.switchRemote);
        Paragraph note = new Paragraph(); note.setText(MSGS.remoteManagementIntro()); panel.add(note);
        panel.add(new Label(MSGS.remoteManagementExistingRequests()));
        this.requests.getElement().setAttribute("aria-label",MSGS.remoteManagementExistingRequests());
        this.requests.addItem(MSGS.remoteManagementSelectRequest());
        this.requests.addChangeHandler(e -> {
            int selected=this.requests.getSelectedIndex()-1;
            if (selected>=0 && selected<this.identities.size()) { showIdentity(this.identities.get(selected)); }
            else { clearIdentity(); }
        });panel.add(this.requests);
        this.readRequests.setText(MSGS.remoteManagementReadRequests());this.readRequests.addClickHandler(e -> loadRequests());panel.add(this.readRequests);
        this.newRequest.setText(MSGS.remoteManagementNewRequest());this.newRequest.addClickHandler(e -> newIdentityRequest());panel.add(this.newRequest);
        FormPanel requestForm=new FormPanel();requestForm.setWidth("100%");requestForm.getElement().setAttribute("aria-label",MSGS.remoteManagementGenerate());
        requestForm.setAction(GWT.getModuleBaseURL()+"remoteManagement");requestForm.setMethod(FormPanel.METHOD_POST);
        FlowPanel requestFields=new FlowPanel();requestFields.getElement().getStyle().setProperty("display","grid");
        requestFields.getElement().getStyle().setProperty("gap","8px");requestForm.setWidget(requestFields);panel.add(requestForm);
        requestForm.addSubmitHandler(event->{event.cancel();prepare();});
        label(requestFields,this.gateway,MSGS.remoteManagementGateway());
        Label gatewayHelp=new Label(MSGS.remoteManagementGatewayFormat());gatewayHelp.getElement().setId(HTMLPanel.createUniqueId());
        requestFields.add(gatewayHelp);
        this.gateway.getElement().getStyle().setProperty("minHeight","48px");
        this.gateway.setMaxLength(128);this.gateway.setName("gatewayId");requestFields.add(this.gateway);
        this.gateway.getElement().setAttribute("required","");
        this.gateway.getElement().setAttribute("pattern","[A-Za-z0-9][A-Za-z0-9_.\\-]{0,127}");
        this.gateway.getElement().setAttribute("autocorrect","off");this.gateway.getElement().setAttribute("autocapitalize","none");
        this.gateway.getElement().setAttribute("spellcheck","false");
        this.gateway.addValueChangeHandler(e -> { if(retainedRequest==null)clearIdentity();else gateway.setText(retainedRequest.gateway()); });
        this.gateway.addKeyUpHandler(e -> { if("true".equals(gateway.getElement().getAttribute("aria-invalid"))) {
            gateway.getElement().removeAttribute("aria-invalid");originalRequestStatus.setText("");
        }});
        this.prepare.setText(MSGS.remoteManagementGenerate());this.prepare.getElement().setAttribute("type","submit");this.prepare.getElement().getStyle().setProperty("minHeight","48px");requestFields.add(this.prepare);
        label(requestFields,this.originalRequestId,MSGS.remoteManagementOriginalRequest());
        this.originalRequestId.setReadOnly(true);this.originalRequestId.setName("requestId");this.originalRequestId.setWidth("100%");requestFields.add(this.originalRequestId);
        this.originalRequestId.getElement().getStyle().setProperty("boxSizing","border-box");
        this.originalRequestStatus.getElement().setId(HTMLPanel.createUniqueId());
        this.originalRequestStatus.getElement().setAttribute("role","status");
        this.originalRequestStatus.getElement().setAttribute("aria-atomic","true");
        this.gateway.getElement().setAttribute("aria-describedby",gatewayHelp.getElement().getId()+" "+this.originalRequestStatus.getElement().getId());
        requestFields.add(this.originalRequestStatus);
        this.csr.setReadOnly(true); this.csr.setVisibleLines(10); this.csr.setWidth("100%");
        this.csr.getElement().getStyle().setProperty("boxSizing","border-box");
        this.csr.getElement().setAttribute("aria-label", MSGS.remoteManagementCsr()); panel.add(this.csr);
        this.downloadCsr.setText(MSGS.remoteManagementDownloadCsr());
        this.downloadCsr.addClickHandler(e -> {
            if (!PublicPemFiles.downloadCsr(this.csr.getText(), this.preparedRequest)) {
                this.fingerprint.setText(MSGS.remoteManagementPublicFileFailed());
            }
        });panel.add(this.downloadCsr);
        this.fingerprint.setWidth("100%");panel.add(this.fingerprint);
        panel.add(new Label(MSGS.remoteManagementEndpoint()));this.endpoint.setMaxLength(512);
        this.endpoint.getElement().setAttribute("aria-label",MSGS.remoteManagementEndpoint());panel.add(this.endpoint);
        certificateField(panel,this.clientChain,MSGS.remoteManagementClientChain());
        certificateField(panel,this.issuerCa,MSGS.remoteManagementIssuerCa());
        certificateField(panel,this.consoleCa,MSGS.remoteManagementConsoleCa());
        Paragraph certificateHelp=new Paragraph();certificateHelp.setText(MSGS.remoteManagementCertificateHelp());panel.add(certificateHelp);
        Paragraph fileHelp=new Paragraph();fileHelp.setText(MSGS.remoteManagementPublicFileHelp());panel.add(fileHelp);
        this.endpoint.addKeyUpHandler(e -> certificateDraftChanged());this.endpoint.addValueChangeHandler(e -> certificateDraftChanged());
        this.stage.setText(MSGS.remoteManagementStageCertificates());this.stage.setEnabled(false);
        this.stage.addClickHandler(e -> stageCertificates());panel.add(this.stage);panel.add(this.certificateSummary);
        this.readEnrollment.setText(MSGS.remoteManagementReadEnrollment());
        this.readEnrollment.addClickHandler(e -> loadEnrollment(true));panel.add(this.readEnrollment);panel.add(this.enrollmentState);
        this.confirmEnrollment.setText(MSGS.remoteManagementConfirmEnrollment());this.confirmEnrollment.setEnabled(false);
        this.confirmEnrollment.addValueChangeHandler(e -> updateBind());panel.add(this.confirmEnrollment);
        this.bind.setText(MSGS.remoteManagementBindIdentity());this.bind.setEnabled(false);
        this.bind.addClickHandler(e -> bindIdentity());panel.add(this.bind);
        this.renewal=new RemoteIdentityRenewalUi(this.service,this.tokens,()->this.stagedIdentity,
                ()->!this.certificateBusy && !this.enrollmentBusy && !this.certificateDraftChanged,()->renewalLockChanged());
        panel.add(this.renewal);
        Paragraph pending = new Paragraph(); pending.setText(MSGS.remoteManagementPending()); panel.add(pending);
        initWidget(panel);
        this.requestJournal.listen(()->restoreRequestReference(true));restoreRequestReference(false);
        updateStage();
    }

    private static void label(FlowPanel panel,TextBox input,String text) {
        String id=HTMLPanel.createUniqueId();input.getElement().setId(id);
        LabelElement element=Document.get().createLabelElement();element.setHtmlFor(id);element.setInnerText(text);
        HTMLPanel wrapper=new HTMLPanel("");wrapper.getElement().appendChild(element);panel.add(wrapper);
    }

    private void restoreRequestReference(boolean changed) {
        if(changed){this.csrEpoch++;this.requestsEpoch++;this.requestObservedHere=false;}
        try {
            RemoteIdentityRequest stored=this.requestJournal.read();
            if(stored==null && this.retainedRequest!=null && !this.requestObservedHere)throw new IllegalStateException();
            this.retainedRequest=stored;
            if(stored!=null){this.requestId=stored.id();this.requestGateway=stored.gateway();this.gateway.setText(stored.gateway());
                this.originalRequestId.setText(stored.id());this.originalRequestStatus.setText(MSGS.remoteManagementOriginalUnknown());}
            certificateBusy(false);
        } catch(RuntimeException unavailable){requestReferenceUnavailable();}
    }

    private void requestReferenceUnavailable() {
        this.requestStorageBlocked=true;this.requestObservedHere=false;
        this.originalRequestStatus.setText(MSGS.remoteManagementReferenceUnavailable());certificateBusy(false);
    }

    private void newIdentityRequest() {
        if(this.certificateBusy || this.requestStorageBlocked)return;
        if(this.retainedRequest==null){clearIdentity();return;}
        if(!this.requestObservedHere || !this.retainedRequest.observed())return;
        this.requestJournal.withLock(()->{
            try {this.requestJournal.acknowledgeObserved(this.retainedRequest);this.retainedRequest=null;this.requestObservedHere=false;
                this.originalRequestId.setText("");this.originalRequestStatus.setText("");clearIdentity();certificateBusy(false);
            }catch(RuntimeException uncertain){requestReferenceUnavailable();}
        },()->requestReferenceUnavailable());
    }

    private void prepare() {
        if(this.certificateBusy || this.retainedRequest!=null || this.requestStorageBlocked)return;
        final String value = this.gateway.getText();
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            this.originalRequestStatus.setText(MSGS.remoteManagementInvalidGateway());
            this.gateway.getElement().setAttribute("aria-invalid","true");this.gateway.setFocus(true);return;
        }
        this.preparedRequest=null;this.stagedIdentity=null;this.confirmEnrollment.setValue(false);
        this.requestsEpoch++;final int epoch=++this.csrEpoch;certificateBusy(true);
        Timer deadline=new Timer(){@Override public void run(){if(epoch==csrEpoch){csrEpoch++;csrUnknown();}}};deadline.schedule(15000);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable e) { if(epoch==csrEpoch){deadline.cancel();csrUnknown();} }
            @Override public void onSuccess(GwtXSRFToken token) {
                if(epoch!=csrEpoch)return;
                service.getIdentityRequestContext(token,new AsyncCallback<String>() {
                    @Override public void onFailure(Throwable error){if(epoch==csrEpoch){deadline.cancel();csrUnknown();}}
                    @Override public void onSuccess(String context){
                        if(epoch!=csrEpoch)return;
                        requestJournal.withLock(()->{
                            if(epoch!=csrEpoch)return;
                            try {
                                RemoteIdentityRequest original=new RemoteIdentityRequest(context==null?RemoteIdentityRequestJournal.newId():context,
                                        RemoteIdentityRequestJournal.newId(),value);
                                requestJournal.reserve(original);retainedRequest=original;requestId=original.id();requestGateway=original.gateway();
                                originalRequestId.setText(original.id());originalRequestStatus.setText(MSGS.remoteManagementOriginalUnknown());certificateBusy(true);
                                // Only this original click retains a submission closure. Reload/recovery never sends it.
                                service.prepareIdentityInContext(token,original.context(),original.id(),original.gateway(),new AsyncCallback<GwtRemoteIdentity>() {
                                    @Override public void onFailure(Throwable error){if(epoch==csrEpoch){deadline.cancel();csrUnknown();}}
                                    @Override public void onSuccess(GwtRemoteIdentity result){if(epoch==csrEpoch){deadline.cancel();observeOriginal(result,()->{showIdentity(result);certificateBusy(false);});}}
                                });
                            }catch(RuntimeException unavailable){deadline.cancel();requestReferenceUnavailable();}
                        },()->{deadline.cancel();requestReferenceUnavailable();});
                    }
                });
            }
        });
    }

    private void csrUnknown() {
        certificateBusy(false);this.requestObservedHere=false;
        this.originalRequestStatus.setText(this.retainedRequest==null?MSGS.remoteManagementRequestPreflightFailed():MSGS.remoteManagementOriginalUnknown());
    }

    private void observeOriginal(GwtRemoteIdentity result,Runnable observed) {
        final RemoteIdentityRequest original=this.retainedRequest;
        if(original==null){csrUnknown();return;}
        try {
            RemoteIdentityRequest next=original.observe(result.getRequestContext(),result.getRequestId(),result.getGatewayId(),
                    result.getPublicKeySha256(),PublicPemFiles.isPublicCsr(result.getCsrPem()) && !"RECOVERY_REQUIRED".equals(result.getStageState()));
            this.requestJournal.withLock(()->{
                try {this.requestJournal.observe(original,next);this.retainedRequest=next;this.requestObservedHere=true;
                    this.originalRequestStatus.setText(MSGS.remoteManagementOriginalObserved());observed.run();
                }catch(RuntimeException changed){requestReferenceUnavailable();}
            },()->requestReferenceUnavailable());
        }catch(RuntimeException mismatch){csrUnknown();}
    }
    private void failed(Throwable e) { certificateBusy(false);FailureHandler.handle(e); }
    private void certificateField(FlowPanel panel,TextArea field,String label) {
        panel.add(new Label(label));field.setVisibleLines(5);field.setWidth("100%");
        FileUpload file=new FileUpload();file.setWidth("100%");
        file.getElement().setAttribute("aria-label",MSGS.remoteManagementChoosePublicFile(label));
        file.getElement().setAttribute("accept",".pem,.crt,.cer,application/x-pem-file,application/pkix-cert");
        file.addChangeHandler(e -> readCertificateFile(file,field));
        this.certificateFiles.add(file);panel.add(file);
        field.getElement().setAttribute("aria-label",label);field.getElement().setAttribute("maxlength","65536");
        field.addKeyUpHandler(e -> certificateDraftChanged());field.addValueChangeHandler(e -> certificateDraftChanged());panel.add(field);
    }
    private void readCertificateFile(FileUpload file,TextArea field) {
        if(this.certificateBusy || this.preparedRequest==null) { return; }
        final String selected=this.preparedRequest;
        final int epoch=++this.publicFileEpoch;this.requestsEpoch++;
        this.publicFileReading=true;this.confirmEnrollment.setValue(false);certificateBusy(true);
        PublicPemFiles.readCertificate(file,new PublicPemFiles.Result() {
            private boolean current() { return epoch==publicFileEpoch && selected.equals(preparedRequest); }
            @Override public void loaded(String text) {
                if(!current()) { return; }
                publicFileReading=false;field.setText(text);
                if(stagedIdentity==null) { certificateSummary.setText(""); }
                certificateDraftChanged();certificateBusy(false);
            }
            @Override public void failed() {
                if(!current()) { return; }
                publicFileReading=false;certificateSummary.setText(MSGS.remoteManagementPublicFileFailed());certificateBusy(false);
            }
        });
    }
    private void cancelPublicFileRead() {
        this.publicFileEpoch++;
        if(this.publicFileReading) { this.publicFileReading=false;certificateBusy(false); }
        for(FileUpload file:this.certificateFiles) { file.getElement().setPropertyString("value",""); }
    }
    private void certificateDraftChanged() {
        if(this.renewal!=null) {this.renewal.identityChanged();}
        this.certificateDraftChanged=this.stagedIdentity==null || !this.endpoint.getText().trim().equals(this.stagedIdentity.getEndpoint())
                || !this.clientChain.getText().trim().isEmpty() || !this.issuerCa.getText().trim().isEmpty() || !this.consoleCa.getText().trim().isEmpty();
        if(this.stagedIdentity!=null) {this.certificateSummary.setText(this.certificateDraftChanged ? MSGS.remoteManagementCertificateDraft() : stageSummary(this.stagedIdentity));}
        this.confirmEnrollment.setValue(false);updateStage();
    }
    private String stageSummary(GwtRemoteIdentity view) {
        return MSGS.remoteManagementCertificatesStaged()+" · "+view.getEndpoint()+" · "+view.getClientCertificateSha256()+" · "+view.getNotAfter();
    }
    private void clearIdentity() {
        if(this.retainedRequest!=null || this.certificateBusy)return;
        if(this.renewal!=null) {this.renewal.identityChanged();}
        cancelPublicFileRead();
        this.requestsEpoch++;this.readRequests.setEnabled(true);
        this.stagedIdentity=null;this.confirmEnrollment.setValue(false);this.certificateDraftChanged=false;
        this.endpoint.setText("");this.clientChain.setText("");this.issuerCa.setText("");this.consoleCa.setText("");
        this.requestId=null;this.requestGateway=null;this.preparedRequest=null;this.csr.setText("");
        this.fingerprint.setText("");this.certificateSummary.setText("");this.requests.setSelectedIndex(0);updateStage();
    }
    private void showIdentity(GwtRemoteIdentity view) {
        if(this.renewal!=null) {this.renewal.identityChanged();}
        cancelPublicFileRead();
        this.stagedIdentity="CERTIFICATES_STAGED".equals(view.getStageState()) ? view : null;
        this.confirmEnrollment.setValue(false);this.certificateDraftChanged=false;
        this.clientChain.setText("");this.issuerCa.setText("");this.consoleCa.setText("");this.endpoint.setText("");
        this.requestId=view.getRequestId();this.requestGateway=view.getGatewayId();
        boolean publicCsr=PublicPemFiles.isPublicCsr(view.getCsrPem());
        this.preparedRequest=publicCsr && !"RECOVERY_REQUIRED".equals(view.getStageState()) ? view.getRequestId() : null;
        this.gateway.setText(view.getGatewayId()==null ? "" : view.getGatewayId());this.csr.setText(publicCsr ? view.getCsrPem() : "");
        if(view.getEndpoint()!=null) { this.endpoint.setText(view.getEndpoint()); }
        this.fingerprint.setText(view.getPublicKeySha256()==null ? "" : MSGS.remoteManagementFingerprint()+": "+view.getPublicKeySha256());
        this.certificateSummary.setText("RECOVERY_REQUIRED".equals(view.getStageState()) ? MSGS.remoteManagementRequestRecovery()
                : view.getClientCertificateSha256()!=null ? stageSummary(view) : "");
        updateStage();
    }
    private void updateStage() {
        this.downloadCsr.setEnabled(!this.certificateBusy && !this.renewalLocked && this.preparedRequest!=null);
        for(FileUpload file:this.certificateFiles) { file.setEnabled(!this.certificateBusy && !this.renewalLocked && this.preparedRequest!=null); }
        this.stage.setEnabled(!this.certificateBusy && !this.renewalLocked && this.preparedRequest!=null && !this.endpoint.getText().trim().isEmpty()
                && !this.clientChain.getText().trim().isEmpty() && !this.issuerCa.getText().trim().isEmpty() && !this.consoleCa.getText().trim().isEmpty());
        updateBind();
        if(this.renewal!=null) { this.renewal.updateAvailability(); }
    }
    private void certificateBusy(boolean value) {
        this.certificateBusy=value;boolean available=!value && !this.renewalLocked;
        boolean fresh=available && this.retainedRequest==null && !this.requestStorageBlocked;
        this.prepare.setEnabled(fresh);this.gateway.setEnabled(fresh);
        this.requests.setEnabled(available && this.retainedRequest==null);this.readRequests.setEnabled(available && !this.requestStorageBlocked);
        this.newRequest.setEnabled(available && !this.requestStorageBlocked
                && (this.retainedRequest==null || this.requestObservedHere && this.retainedRequest.observed()));
        this.endpoint.setEnabled(available);this.clientChain.setEnabled(available);this.issuerCa.setEnabled(available);this.consoleCa.setEnabled(available);updateStage();
    }
    private void renewalLockChanged() {
        boolean wasLocked=this.renewalLocked;this.renewalLocked=this.renewal!=null && this.renewal.blocksControls();
        if(this.renewalLocked) {this.confirmRemote.setValue(false);this.confirmRemote.setEnabled(false);}
        certificateBusy(this.certificateBusy);updateSwitch();
        if(wasLocked && !this.renewalLocked && !this.enrollmentBusy) {loadRemote(false);}
    }
    private void loadRequests() {
        if (this.certificateBusy || this.requestStorageBlocked) { return; }
        final int epoch=++this.requestsEpoch;this.readRequests.setEnabled(false);
        this.tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { requestReadFailed(epoch); }
            @Override public void onSuccess(GwtXSRFToken token) {
                if(epoch!=requestsEpoch)return;
                service.getIdentityRequestContext(token,new AsyncCallback<String>() {
                    @Override public void onFailure(Throwable error){requestReadFailed(epoch);}
                    @Override public void onSuccess(String context) {
                        if(epoch!=requestsEpoch || certificateBusy || renewalLocked)return;
                        if(retainedRequest!=null && !retainedRequest.sameContext(context)) {
                            requestObservedHere=false;certificateBusy(false);
                            originalRequestStatus.setText(context==null?MSGS.remoteManagementOriginalUnknown():MSGS.remoteManagementRequestContextMismatch());
                            return; // Never send the old request identity to another gateway context.
                        }
                        AsyncCallback<List<GwtRemoteIdentity>> callback=new AsyncCallback<List<GwtRemoteIdentity>>() {
                            @Override public void onFailure(Throwable error){requestReadFailed(epoch);}
                            @Override public void onSuccess(List<GwtRemoteIdentity> values){showRequests(epoch,values);}
                        };
                        if(context==null)service.listIdentityRequests(token,callback);
                        else service.listIdentityRequestsInContext(token,context,callback);
                    }
                });
            }
        });
    }

    private void requestReadFailed(int epoch) {
        if(epoch!=this.requestsEpoch)return;
        this.requestObservedHere=false;certificateBusy(false);
        this.originalRequestStatus.setText(MSGS.remoteManagementRequestPreflightFailed());
    }

    private void showRequests(int epoch,List<GwtRemoteIdentity> values) {
        if(epoch!=this.requestsEpoch || this.certificateBusy || this.renewalLocked)return;
        this.identities=values;this.requests.clear();this.requests.addItem(MSGS.remoteManagementSelectRequest());int selected=0;
        for(int i=0;i<values.size();i++) {
            GwtRemoteIdentity value=values.get(i);this.requests.addItem((value.getGatewayId()==null?MSGS.remoteManagementRequestRecovery():value.getGatewayId())+" · "+value.getRequestId().substring(0,8));
            if(value.getRequestId().equals(this.requestId))selected=i+1;
        }
        this.requests.setSelectedIndex(selected);certificateBusy(false);
        if(selected>0) {
            GwtRemoteIdentity value=values.get(selected-1);
            if(this.retainedRequest!=null)observeOriginal(value,()->{showIdentity(value);certificateBusy(false);});
            else showIdentity(value);
        } else if(this.retainedRequest!=null) {
            this.requestObservedHere=false;this.originalRequestStatus.setText(MSGS.remoteManagementOriginalUnknown());certificateBusy(false);
        }
    }
    private void stageCertificates() {
        if(!this.stage.isEnabled()) { return; }
        final String id=this.preparedRequest, address=this.endpoint.getText().trim(), leaf=this.clientChain.getText(), issuer=this.issuerCa.getText(), trust=this.consoleCa.getText();
        this.stagedIdentity=null;this.confirmEnrollment.setValue(false);
        this.requestsEpoch++;certificateBusy(true);
        this.tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { certificateSummary.setText(MSGS.remoteManagementStageFailed());failed(error); }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.stageCertificates(token,id,address,leaf,issuer,trust,new AsyncCallback<GwtRemoteIdentity>() {
                    @Override public void onFailure(Throwable error) { certificateSummary.setText(MSGS.remoteManagementStageFailed());failed(error); }
                    @Override public void onSuccess(GwtRemoteIdentity result) { showIdentity(result);certificateBusy(false);loadRequests(); }
                });
            }
        });
    }
    private void updateBind() {
        boolean available=!this.enrollmentBusy && !this.certificateBusy && !this.renewalLocked && !this.enrollmentReadRequired && !this.enrollmentStatusReadRequired
                && this.enrollment!=null && this.enrollment.canEnroll() && !this.enrollment.isRecoveryRequired()
                && this.current!=null && !this.current.isBound() && !this.current.isRecoveryRequired() && this.current.getActiveRequests()==0
                && !this.certificateDraftChanged && this.stagedIdentity!=null && this.stagedIdentity.getCertificateStageSha256()!=null
                && this.stagedIdentity.getEndpoint()!=null && this.stagedIdentity.getEndpoint().equals(this.endpoint.getText().trim());
        this.confirmEnrollment.setEnabled(available);
        this.bind.setEnabled(available && Boolean.TRUE.equals(this.confirmEnrollment.getValue()));
    }
    private void enrollmentText() {
        if(this.enrollmentReadRequired) { this.enrollmentState.setText(MSGS.remoteManagementEnrollmentUnknown());return; }
        if(this.enrollment==null) { this.enrollmentState.setText(MSGS.remoteManagementEnrollmentUnavailable());return; }
        if(this.enrollment.isRecoveryRequired()) {this.enrollmentState.setText(MSGS.remoteManagementEnrollmentRecovery());}
        else if(this.enrollment.getAcceptedRequestId()!=null) {
            this.enrollmentState.setText(MSGS.remoteManagementEnrollmentAccepted()+" · "+this.enrollment.getAcceptedRequestId()
                    +" · "+this.enrollment.getAcceptedStageSha256()+" · "+this.enrollment.getClientCertificateSha256());
        } else if(this.enrollment.isBound() || this.enrollment.isLegacyIdentity()) {this.enrollmentState.setText(MSGS.remoteManagementEnrollmentExisting());}
        else {this.enrollmentState.setText(this.enrollment.canEnroll() ? MSGS.remoteManagementEnrollmentReady() : MSGS.remoteManagementEnrollmentNotGranted());}
    }
    private void loadEnrollment(boolean explicit) {
        if(this.enrollmentBusy) {return;}
        final int epoch=++this.enrollmentEpoch;this.enrollment=null;this.confirmEnrollment.setValue(false);
        this.readEnrollment.setEnabled(false);updateBind();
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { receiptFailure(error,epoch,explicit); }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.getEnrollmentStatus(token,new AsyncCallback<GwtRemoteEnrollment>() {
                    @Override public void onFailure(Throwable error) { receiptFailure(error,epoch,explicit); }
                    @Override public void onSuccess(GwtRemoteEnrollment result) {
                        if(epoch!=enrollmentEpoch) {return;}
                        enrollment=result;if(explicit) {enrollmentReadRequired=false;}
                        readEnrollment.setEnabled(true);enrollmentText();updateSwitch();
                    }
                });
            }
        });
    }
    private void receiptFailure(Throwable error,int epoch,boolean explicit) {
        if(epoch!=this.enrollmentEpoch) {return;}
        this.enrollment=null;this.readEnrollment.setEnabled(true);enrollmentText();updateBind();
        reportAgentFailure(error, explicit);
    }
    private void bindIdentity() {
        if(!this.bind.isEnabled() || this.current==null || this.stagedIdentity==null) {return;}
        final String revision=this.current.getRevision(),id=this.stagedIdentity.getRequestId(),digest=this.stagedIdentity.getCertificateStageSha256();
        final int epoch=++this.enrollmentEpoch;this.requestsEpoch++;this.enrollmentBusy=true;
        certificateBusy(true);this.confirmEnrollment.setValue(false);this.readEnrollment.setEnabled(false);
        this.current=null;this.confirmRemote.setValue(false);this.confirmRemote.setEnabled(false);
        this.readState.setEnabled(false);updateSwitch();updateBind();
        this.enrollmentState.setText(MSGS.remoteManagementEnrollmentSubmitting());
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { bindFailure(error,epoch); }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.bindIdentity(token,revision,id,digest,new AsyncCallback<GwtRemoteEnrollment>() {
                    @Override public void onFailure(Throwable error) { bindFailure(error,epoch); }
                    @Override public void onSuccess(GwtRemoteEnrollment result) {
                        if(epoch!=enrollmentEpoch) {return;}
                        enrollmentBusy=false;enrollment=result;enrollmentReadRequired=false;
                        certificateBusy(false);readEnrollment.setEnabled(true);readState.setEnabled(true);enrollmentText();updateBind();
                        loadRemote(false);
                    }
                });
            }
        });
    }
    private void bindFailure(Throwable error,int epoch) {
        if(epoch!=this.enrollmentEpoch) {return;}
        this.enrollmentBusy=false;this.enrollment=null;this.enrollmentReadRequired=true;this.enrollmentStatusReadRequired=true;
        certificateBusy(false);this.readEnrollment.setEnabled(true);this.readState.setEnabled(true);
        enrollmentText();updateBind();FailureHandler.handle(error);
    }
    @Override public void refresh() {
        if(this.enrollmentBusy) {return;}
        loadRemote(false);loadRequests();loadEnrollment(false);
        if(this.renewal!=null) {this.renewal.refresh();}
    }
    private void changeRemote() {
        if (this.current == null || !Boolean.TRUE.equals(this.confirmRemote.getValue()) || !this.switchRemote.isEnabled()) { return; }
        loadRemote(true);
    }
    private void updateSwitch() {
        this.switchRemote.setEnabled(!this.enrollmentBusy && !this.renewalLocked && !this.enrollmentReadRequired && !this.enrollmentStatusReadRequired && this.current != null && this.current.canControl() && !this.current.isRecoveryRequired()
                && this.current.getActiveRequests() == 0 && (this.current.isEnabled() || this.current.isBound())
                && Boolean.TRUE.equals(this.confirmRemote.getValue()));
        updateBind();
    }
    private void loadRemote(boolean mutation) { loadRemote(mutation,false); }
    private void loadRemote(boolean mutation,boolean explicit) {
        if(this.enrollmentBusy) {return;}
        final GwtRemoteStatus previous = this.current;
        this.current=null;this.confirmRemote.setValue(false);this.confirmRemote.setEnabled(false);
        this.switchRemote.setEnabled(false);this.readState.setEnabled(false);updateBind();
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { remoteFailure(error,mutation,explicit); }
            @Override public void onSuccess(GwtXSRFToken token) {
                AsyncCallback<GwtRemoteStatus> callback = new AsyncCallback<GwtRemoteStatus>() {
                    @Override public void onFailure(Throwable error) { remoteFailure(error,mutation,explicit); }
                    @Override public void onSuccess(GwtRemoteStatus status) {
                        current=status;if(explicit) {enrollmentStatusReadRequired=false;}
                        readState.setEnabled(true);confirmRemote.setEnabled(!renewalLocked && status.canControl() && !status.isRecoveryRequired());
                        switchRemote.setText(status.isEnabled() ? MSGS.remoteManagementDisable() : MSGS.remoteManagementEnable());
                        String text=stateText(status.getConnectionState());
                        if (status.getEndpoint()!=null) { text += " · " + status.getEndpoint() + " · " + status.getGatewayId(); }
                        if (!status.canControl()) { text += " · " + MSGS.remoteManagementNoDelegation(); }
                        remoteState.setText(text);updateSwitch();
                    }
                };
                if (mutation) { service.setRemoteEnabled(token,previous.getRevision(),!previous.isEnabled(),callback); }
                else { service.getRemoteStatus(token,callback); }
            }
        });
    }
    private void remoteFailure(Throwable error,boolean mutation,boolean explicit) {
        this.readState.setEnabled(true);this.remoteState.setText(mutation ? MSGS.remoteManagementSwitchUnknown() : MSGS.remoteManagementUnavailable());
        reportAgentFailure(error, mutation || explicit);
    }

    private static void reportAgentFailure(Throwable error, boolean requestedByUser) {
        // Automatic refresh already shows an unavailable agent inline.
        if (!requestedByUser && error instanceof GwtKuraException
                && ((GwtKuraException) error).getCode() == GwtKuraErrorCode.CONNECTION_FAILURE) {
            return;
        }
        FailureHandler.handle(error);
    }
    private String stateText(String state) {
        switch(state) {
            case "UNBOUND": return MSGS.remoteManagementUnbound();
            case "DISABLED": return MSGS.remoteManagementDisabled();
            case "CONNECTING": return MSGS.remoteManagementConnecting();
            case "CONNECTED": return MSGS.remoteManagementConnected();
            case "DISCONNECTED": return MSGS.remoteManagementDisconnected();
            case "RECOVERY_REQUIRED": return MSGS.remoteManagementRecoveryRequired();
            default: return MSGS.remoteManagementUnavailable();
        }
    }
    @Override public void clear() { }
    @Override public boolean isDirty() { return false; }
    @Override public void setDirty(boolean value) { }
    @Override public boolean isValid() { return true; }
}
