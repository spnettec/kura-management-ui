/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.settings;

import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.Tab;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.PublicPemFiles;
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
import com.google.gwt.user.client.Random;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.TextArea;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.VerticalPanel;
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

    public RemoteManagementTabUi() {
        VerticalPanel panel = new VerticalPanel(); panel.setWidth("100%"); panel.setSpacing(8);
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
        this.newRequest.setText(MSGS.remoteManagementNewRequest());this.newRequest.addClickHandler(e -> clearIdentity());panel.add(this.newRequest);
        Label label = new Label(MSGS.remoteManagementGateway()); panel.add(label);
        this.gateway.getElement().setAttribute("aria-label", MSGS.remoteManagementGateway());
        this.gateway.setMaxLength(128); panel.add(this.gateway);
        this.gateway.addValueChangeHandler(e -> clearIdentity());
        this.prepare.setText(MSGS.remoteManagementGenerate()); this.prepare.addClickHandler(e -> prepare()); panel.add(this.prepare);
        this.csr.setReadOnly(true); this.csr.setVisibleLines(10); this.csr.setWidth("100%");
        this.csr.getElement().setAttribute("aria-label", MSGS.remoteManagementCsr()); panel.add(this.csr);
        this.downloadCsr.setText(MSGS.remoteManagementDownloadCsr());
        this.downloadCsr.addClickHandler(e -> {
            if (!PublicPemFiles.downloadCsr(this.csr.getText(), this.preparedRequest)) {
                this.fingerprint.setText(MSGS.remoteManagementPublicFileFailed());
            }
        });panel.add(this.downloadCsr);
        panel.add(this.fingerprint);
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
        updateStage();
    }

    private void prepare() {
        String value = this.gateway.getText();
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            this.fingerprint.setText(MSGS.remoteManagementInvalidGateway()); return;
        }
        if (!value.equals(this.requestGateway)) {
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 32; i++) { hex.append("0123456789abcdef".charAt(Random.nextInt(16))); }
            String id = hex.toString();
            this.requestId = id.substring(0, 8) + "-" + id.substring(8, 12) + "-" + id.substring(12, 16)
                    + "-" + id.substring(16, 20) + "-" + id.substring(20);
            this.requestGateway = value;
        }
        this.preparedRequest=null;this.stagedIdentity=null;this.confirmEnrollment.setValue(false);
        this.requestsEpoch++;certificateBusy(true);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable e) { failed(e); }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.prepareIdentity(token, requestId, requestGateway, new AsyncCallback<GwtRemoteIdentity>() {
                    @Override public void onFailure(Throwable e) { failed(e); }
                    @Override public void onSuccess(GwtRemoteIdentity result) {
                        showIdentity(result);certificateBusy(false);loadRequests();
                    }
                });
            }
        });
    }
    private void failed(Throwable e) { certificateBusy(false);FailureHandler.handle(e); }
    private void certificateField(VerticalPanel panel,TextArea field,String label) {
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
        this.prepare.setEnabled(available);this.gateway.setEnabled(available);
        this.requests.setEnabled(available);this.readRequests.setEnabled(available);this.newRequest.setEnabled(available);
        this.endpoint.setEnabled(available);this.clientChain.setEnabled(available);this.issuerCa.setEnabled(available);this.consoleCa.setEnabled(available);updateStage();
    }
    private void renewalLockChanged() {
        boolean wasLocked=this.renewalLocked;this.renewalLocked=this.renewal!=null && this.renewal.blocksControls();
        if(this.renewalLocked) {this.confirmRemote.setValue(false);this.confirmRemote.setEnabled(false);}
        certificateBusy(this.certificateBusy);updateSwitch();
        if(wasLocked && !this.renewalLocked && !this.enrollmentBusy) {loadRemote(false);}
    }
    private void loadRequests() {
        if (this.certificateBusy) { return; }
        final int epoch=++this.requestsEpoch;this.readRequests.setEnabled(false);
        this.tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { if(epoch==requestsEpoch) { readRequests.setEnabled(true);FailureHandler.handle(error); } }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.listIdentityRequests(token,new AsyncCallback<List<GwtRemoteIdentity>>() {
                    @Override public void onFailure(Throwable error) { if(epoch==requestsEpoch) { readRequests.setEnabled(true);FailureHandler.handle(error); } }
                    @Override public void onSuccess(List<GwtRemoteIdentity> values) {
                          if(epoch!=requestsEpoch || certificateBusy || renewalLocked) { return; }
                        identities=values;requests.clear();requests.addItem(MSGS.remoteManagementSelectRequest());int selected=0;
                        for(int i=0;i<values.size();i++) {
                            GwtRemoteIdentity v=values.get(i);requests.addItem((v.getGatewayId()==null ? MSGS.remoteManagementRequestRecovery() : v.getGatewayId())+" · "+v.getRequestId().substring(0,8));
                            if(v.getRequestId().equals(requestId)) { selected=i+1; }
                        }
                        requests.setSelectedIndex(selected);readRequests.setEnabled(true);
                        if(selected>0) { showIdentity(values.get(selected-1)); }
                    }
                });
            }
        });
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
            @Override public void onFailure(Throwable error) { receiptFailure(error,epoch); }
            @Override public void onSuccess(GwtXSRFToken token) {
                service.getEnrollmentStatus(token,new AsyncCallback<GwtRemoteEnrollment>() {
                    @Override public void onFailure(Throwable error) { receiptFailure(error,epoch); }
                    @Override public void onSuccess(GwtRemoteEnrollment result) {
                        if(epoch!=enrollmentEpoch) {return;}
                        enrollment=result;if(explicit) {enrollmentReadRequired=false;}
                        readEnrollment.setEnabled(true);enrollmentText();updateSwitch();
                    }
                });
            }
        });
    }
    private void receiptFailure(Throwable error,int epoch) {
        if(epoch!=this.enrollmentEpoch) {return;}
        this.enrollment=null;this.readEnrollment.setEnabled(true);enrollmentText();updateBind();FailureHandler.handle(error);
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
            @Override public void onFailure(Throwable error) { remoteFailure(error,mutation); }
            @Override public void onSuccess(GwtXSRFToken token) {
                AsyncCallback<GwtRemoteStatus> callback = new AsyncCallback<GwtRemoteStatus>() {
                    @Override public void onFailure(Throwable error) { remoteFailure(error,mutation); }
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
    private void remoteFailure(Throwable error,boolean mutation) {
        this.readState.setEnabled(true);this.remoteState.setText(mutation ? MSGS.remoteManagementSwitchUnknown() : MSGS.remoteManagementUnavailable());
        // No retry and no inferred outcome. An explicit status read is required.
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
