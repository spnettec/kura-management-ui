/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.JavaScriptObject;
import com.google.gwt.json.client.*;
import com.google.gwt.storage.client.Storage;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.*;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.util.PublicJsonFiles;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.*;
import org.gwtbootstrap3.client.ui.Button;

/** An uncertain renewal stays locked to its saved public operation ID. */
final class RemoteIdentityRenewalUi extends Composite {
    private static final Messages MSGS=GWT.create(Messages.class);
    private static final String STORAGE="yofc.kura.identity-renewal.intent.v1";
    private static final String[] REFERENCES={"requestId","stageSha256","previousReceiptSha256","centerOperationId","previousCertificateSha256","certificateSha256","previousBindingGeneration","bindingGeneration"};
    private final GwtRemoteManagementServiceAsync service;
    private final GwtSecurityTokenServiceAsync tokens;
    private final Supplier<GwtRemoteIdentity> selected;
    private final Supplier<Boolean> available;
    private final Runnable lockChanged;
    private final FileUpload receiptFile=new FileUpload();
    private final Label status=new Label(),summary=new Label(),operation=new Label(),storageNotice=new Label();
    private final Button readStatus=new Button(),review=new Button(),submit=new Button(),readOriginal=new Button(),acknowledge=new Button(),readHistory=new Button(),recover=new Button();
    private final CheckBox confirmed=new CheckBox();
    private final ListBox history=new ListBox();
    private final List<GwtRemoteRenewal> records=new ArrayList<>();
    private GwtRemoteRenewal reviewed,result;
    private JSONObject intent;
    private String rawReceipt="",reviewedRaw="";
    private boolean busy,storageFault,submitting;
    private int epoch,historyEpoch;
    private JavaScriptObject listener;

    RemoteIdentityRenewalUi(GwtRemoteManagementServiceAsync service,GwtSecurityTokenServiceAsync tokens,Supplier<GwtRemoteIdentity> selected,Supplier<Boolean> available,Runnable lockChanged) {
        this.service=service;this.tokens=tokens;this.selected=selected;this.available=available;this.lockChanged=lockChanged;
        VerticalPanel panel=new VerticalPanel();panel.setWidth("100%");panel.setSpacing(8);
        panel.getElement().setAttribute("role","region");panel.getElement().setAttribute("aria-label",MSGS.remoteRenewalTitle());
        panel.add(new Label(MSGS.remoteRenewalTitle()));panel.add(new Label(MSGS.remoteRenewalHelp()));panel.add(new Label(MSGS.remoteRenewalPublicConfirmation()));
        readStatus.setText(MSGS.remoteRenewalReadStatus());readStatus.addClickHandler(event->loadEligibility());panel.add(readStatus);panel.add(status);panel.add(storageNotice);
        receiptFile.getElement().setAttribute("accept",".json,application/json");receiptFile.getElement().setAttribute("aria-label",MSGS.remoteRenewalReceiptFile());
        receiptFile.addChangeHandler(event->upload());panel.add(new Label(MSGS.remoteRenewalReceiptFile()));panel.add(receiptFile);
        review.setText(MSGS.remoteRenewalReview());review.addClickHandler(event->review());panel.add(review);
        summary.getElement().getStyle().setProperty("overflowWrap","anywhere");panel.add(summary);
        confirmed.setText(MSGS.remoteRenewalConfirm());confirmed.addValueChangeHandler(event->render());panel.add(confirmed);
        submit.setText(MSGS.remoteRenewalSubmit());submit.addClickHandler(event->submit());panel.add(submit);
        operation.getElement().getStyle().setProperty("overflowWrap","anywhere");panel.add(operation);
        readOriginal.setText(MSGS.remoteRenewalReadOriginal());readOriginal.addClickHandler(event->readOriginal());panel.add(readOriginal);
        acknowledge.setText(MSGS.remoteRenewalAcknowledge());acknowledge.addClickHandler(event->acknowledge());panel.add(acknowledge);
        readHistory.setText(MSGS.remoteRenewalReadHistory());readHistory.addClickHandler(event->loadHistory());panel.add(readHistory);
        history.getElement().setAttribute("aria-label",MSGS.remoteRenewalHistory());history.addItem(MSGS.remoteRenewalHistory());history.addChangeHandler(event->render());panel.add(history);
        recover.setText(MSGS.remoteRenewalRecover());recover.addClickHandler(event->recover());panel.add(recover);
        initWidget(panel);renderControls();
    }
    boolean isLocked() { return this.busy || this.intent!=null || this.storageFault; }
    boolean blocksControls() { return this.submitting || this.intent!=null; }
    void updateAvailability() { renderControls(); }
    void identityChanged() {
        if(this.intent!=null) { return; }
        this.epoch++;this.busy=false;this.submitting=false;this.reviewed=null;this.reviewedRaw="";this.rawReceipt="";
        this.confirmed.setValue(false);this.summary.setText("");render();
    }
    void refresh() { if(!busy) { if(intent!=null) {readOriginal();}else{loadEligibility();}loadHistory(); } }
    @Override protected void onAttach() {
        super.onAttach();this.busy=false;this.submitting=false;this.reviewed=null;this.confirmed.setValue(false);this.listener=listen(this);restore();
    }
    @Override protected void onDetach() { this.epoch++;this.historyEpoch++;unlisten(this.listener);this.listener=null;super.onDetach(); }
    private void restore() {
        try {
            Storage storage=Storage.getLocalStorageIfSupported();if(storage==null) {throw new IllegalStateException();}
            String raw=storage.getItem(STORAGE);this.intent=raw==null?null:parseIntent(raw);this.storageFault=false;
        }catch(Exception error){this.storageFault=true;this.status.setText(MSGS.remoteRenewalStorageFailed());}
        render();if(this.intent!=null){readOriginal();}else if(!this.storageFault){loadEligibility();}loadHistory();
    }
    private void storageChanged() {
        if(this.intent!=null || this.busy) {this.storageFault=true;this.status.setText(MSGS.remoteRenewalStorageChanged());render();return;}
        restore();
    }
    private void render() {renderControls();this.lockChanged.run();}
    private void renderControls() {
        boolean draft=!isLocked() && Boolean.TRUE.equals(this.available.get()) && this.selected.get()!=null;
        receiptFile.setEnabled(draft);review.setEnabled(draft && selected.get()!=null && !rawReceipt.isEmpty());
        confirmed.setEnabled(draft && reviewed!=null && reviewedRaw.equals(rawReceipt));
        submit.setEnabled(confirmed.isEnabled() && Boolean.TRUE.equals(confirmed.getValue()));
        readStatus.setEnabled(!busy && intent==null);readOriginal.setEnabled(!busy && intent!=null);
        acknowledge.setEnabled(!busy && !storageFault && intent!=null && terminal());
        readHistory.setEnabled(!busy);history.setEnabled(!busy && intent==null);recover.setEnabled(!busy && intent==null && history.getSelectedIndex()>0);
        storageNotice.setText(this.storageFault?MSGS.remoteRenewalStorageBlocked():"");
        if(intent!=null) {operation.setText(MSGS.remoteRenewalOperation()+" · "+string(intent,"operationId"));}else{operation.setText("");}
    }
    private boolean terminal() {return result!=null && ("APPLIED".equals(result.getState()) || "REJECTED".equals(result.getState()));}
    private void busy(boolean value) {this.busy=value;render();}
    private void upload() {
        if(isLocked()){return;}final int selectedEpoch=++epoch;this.reviewed=null;this.confirmed.setValue(false);busy(true);
        PublicJsonFiles.read(receiptFile,new PublicJsonFiles.Result(){
            @Override public void loaded(String value){if(selectedEpoch!=epoch){return;}rawReceipt=value;reviewedRaw="";summary.setText(MSGS.remoteRenewalFileLoaded());busy(false);}
            @Override public void failed(){if(selectedEpoch!=epoch){return;}rawReceipt="";status.setText(MSGS.remoteRenewalFileFailed());busy(false);}
        });
    }
    private void loadEligibility() {
        if(busy || intent!=null){return;}final int selectedEpoch=++epoch;this.reviewed=null;this.confirmed.setValue(false);busy(true);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
            @Override public void onFailure(Throwable error){eligibilityFailed(selectedEpoch);}
            @Override public void onSuccess(GwtXSRFToken token){if(selectedEpoch!=epoch){return;}service.getIdentityRenewalStatus(token,null,new AsyncCallback<GwtRemoteRenewal>(){
                @Override public void onFailure(Throwable error){eligibilityFailed(selectedEpoch);}
                @Override public void onSuccess(GwtRemoteRenewal value){if(selectedEpoch!=epoch){return;}status.setText(value.canRenew()?MSGS.remoteRenewalReady():MSGS.remoteRenewalNotReady());busy(false);}
            });}
        });
    }
    private void eligibilityFailed(int selectedEpoch){if(selectedEpoch!=epoch){return;}status.setText(MSGS.remoteRenewalUnavailable());busy(false);}
    private void review() {
        if(!review.isEnabled()){return;}GwtRemoteIdentity identity=selected.get();if(identity==null){return;}
        final String request=identity.getRequestId(),stage=identity.getCertificateStageSha256(),raw=rawReceipt;
        final int selectedEpoch=++epoch;confirmed.setValue(false);busy(true);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
            @Override public void onFailure(Throwable error){eligibilityFailed(selectedEpoch);}
            @Override public void onSuccess(GwtXSRFToken token){if(selectedEpoch!=epoch){return;}service.reviewIdentityRenewal(token,request,stage,raw,new AsyncCallback<GwtRemoteRenewal>(){
                @Override public void onFailure(Throwable error){if(selectedEpoch!=epoch){return;}reviewed=null;status.setText(MSGS.remoteRenewalReviewFailed());busy(false);}
                @Override public void onSuccess(GwtRemoteRenewal value){if(selectedEpoch!=epoch){return;}GwtRemoteIdentity current=selected.get();
                    if(current==null || !request.equals(current.getRequestId()) || !stage.equals(current.getCertificateStageSha256())) {reviewed=null;busy(false);return;}
                    reviewed=value;reviewedRaw=raw;summary.setText(value.getField("endpoint")+" · "+value.getField("gatewayId")+" · "+value.getField("previousCertificateSha256")+" → "+value.getField("certificateSha256")+" · "+value.getField("previousBindingGeneration")+" → "+value.getField("bindingGeneration"));
                    status.setText(MSGS.remoteRenewalReady());busy(false);
                }
            });}
        });
    }
    private void submit() {
        if(!submit.isEnabled() || reviewed==null){return;}GwtRemoteIdentity identity=selected.get();
        if(identity==null || !reviewed.getRequestId().equals(identity.getRequestId()) || !reviewed.getStageSha256().equals(identity.getCertificateStageSha256())){identityChanged();return;}
        final GwtRemoteRenewal acceptedReview=reviewed;final String raw=reviewedRaw;final int selectedEpoch=++epoch;this.submitting=true;confirmed.setValue(false);busy(true);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
            @Override public void onFailure(Throwable error){if(selectedEpoch!=epoch){return;}submitting=false;status.setText(MSGS.remoteRenewalNotSubmitted());busy(false);}
            @Override public void onSuccess(GwtXSRFToken token){if(selectedEpoch!=epoch){return;}
                final String id=uuid();
                try {
                    if(id==null){throw new IllegalStateException();}Storage storage=Storage.getLocalStorageIfSupported();if(storage==null || storage.getItem(STORAGE)!=null){throw new IllegalStateException();}
                    JSONObject saved=new JSONObject();saved.put("schema",new JSONString(STORAGE));saved.put("operationId",new JSONString(id));saved.put("operator",new JSONString(acceptedReview.getOperator()));
                    saved.put("kind",new JSONString("CONFIRMED"));for(String key:REFERENCES){saved.put(key,new JSONString(acceptedReview.getField(key)));}
                    String text=saved.toString();parseIntent(text);storage.setItem(STORAGE,text);if(!text.equals(storage.getItem(STORAGE))){throw new IllegalStateException();}
                    intent=saved;result=null;render();
                }catch(Exception error){submitting=false;storageFault=true;status.setText(MSGS.remoteRenewalStorageFailed());busy(false);return;}
                service.renewIdentity(token,id,acceptedReview.getRevision(),acceptedReview.getPreviousReceiptSha256(),acceptedReview.getRequestId(),acceptedReview.getStageSha256(),raw,new AsyncCallback<GwtRemoteRenewal>(){
                    @Override public void onFailure(Throwable error){originalFailed(selectedEpoch);}
                    @Override public void onSuccess(GwtRemoteRenewal value){accept(value,selectedEpoch);}
                });
            }
        });
    }
    private void readOriginal() {
        if(busy || intent==null){return;}final String id=string(intent,"operationId");final int selectedEpoch=++epoch;busy(true);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
            @Override public void onFailure(Throwable error){originalFailed(selectedEpoch);}
            @Override public void onSuccess(GwtXSRFToken token){if(selectedEpoch!=epoch){return;}service.getIdentityRenewalStatus(token,id,new AsyncCallback<GwtRemoteRenewal>(){
                @Override public void onFailure(Throwable error){originalFailed(selectedEpoch);}
                @Override public void onSuccess(GwtRemoteRenewal value){accept(value,selectedEpoch);}
            });}
        });
    }
    private void accept(GwtRemoteRenewal value,int selectedEpoch) {
        if(selectedEpoch!=epoch || intent==null){return;}
        try {
            if(!string(intent,"operationId").equals(value.getOperationId()) || !("UNKNOWN".equals(value.getState()) || "APPLIED".equals(value.getState()) || "REJECTED".equals(value.getState()))){throw new IllegalArgumentException();}
            if("APPLIED".equals(value.getState()) || "REJECTED".equals(value.getState())) {
                String source=value.getResultSource();if(!("AGENT_ORIGINAL".equals(source)||"SERVER_PREFLIGHT".equals(source)||"AGENT_REJECTION".equals(source))){throw new IllegalArgumentException();}
                if("APPLIED".equals(value.getState()) && (!"AGENT_ORIGINAL".equals(source)||!"false".equals(value.getField("remoteEnabledAtCommit")))){throw new IllegalArgumentException();}
                if("CONFIRMED".equals(string(intent,"kind"))) {
                    if(!string(intent,"operator").equals(value.getOperator())){throw new IllegalArgumentException();}
                    if("AGENT_ORIGINAL".equals(source)){
                        for(String key:REFERENCES){if("REJECTED".equals(value.getState()) && (key.equals("bindingGeneration")||key.equals("previousCertificateSha256")||key.equals("previousBindingGeneration"))){continue;}
                            if(!string(intent,key).equals(value.getField(key))){throw new IllegalArgumentException();}}
                    }
                }
            }
            result=value;status.setText("APPLIED".equals(value.getState())?MSGS.remoteRenewalApplied():"REJECTED".equals(value.getState())?MSGS.remoteRenewalRejected():MSGS.remoteRenewalUnknown());busy(false);
        }catch(Exception error){originalFailed(selectedEpoch);}
    }
    private void originalFailed(int selectedEpoch){if(selectedEpoch!=epoch){return;}this.result=null;status.setText(MSGS.remoteRenewalUnknown());busy(false);}
    private void acknowledge() {
        if(!acknowledge.isEnabled()){return;}
        try {
            Storage storage=Storage.getLocalStorageIfSupported();if(storage==null){throw new IllegalStateException();}
            JSONObject saved=parseIntent(storage.getItem(STORAGE));if(!string(intent,"operationId").equals(string(saved,"operationId"))){throw new IllegalStateException();}
            storage.removeItem(STORAGE);if(storage.getItem(STORAGE)!=null){throw new IllegalStateException();}
            this.intent=null;this.submitting=false;this.result=null;this.reviewed=null;this.rawReceipt="";this.reviewedRaw="";this.summary.setText("");this.confirmed.setValue(false);render();loadEligibility();loadHistory();
        }catch(Exception error){storageFault=true;status.setText(MSGS.remoteRenewalStorageChanged());render();}
    }
    private void loadHistory() {
        if(busy){return;}final int selectedEpoch=++historyEpoch;readHistory.setEnabled(false);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
            @Override public void onFailure(Throwable error){if(selectedEpoch==historyEpoch){readHistory.setEnabled(true);}}
            @Override public void onSuccess(GwtXSRFToken token){if(selectedEpoch!=historyEpoch){return;}service.listIdentityRenewals(token,new AsyncCallback<List<GwtRemoteRenewal>>(){
                @Override public void onFailure(Throwable error){if(selectedEpoch==historyEpoch){readHistory.setEnabled(true);}}
                @Override public void onSuccess(List<GwtRemoteRenewal> values){if(selectedEpoch!=historyEpoch){return;}records.clear();records.addAll(values);history.clear();history.addItem(MSGS.remoteRenewalHistory());
                    for(GwtRemoteRenewal value:values){history.addItem(value.getOperationId()+" · "+value.getState());}render();}
            });}
        });
    }
    private void recover() {
        int index=history.getSelectedIndex()-1;if(busy||intent!=null||index<0||index>=records.size()){return;}GwtRemoteRenewal record=records.get(index);
        try {
            JSONObject saved=new JSONObject();saved.put("schema",new JSONString(STORAGE));saved.put("operationId",new JSONString(record.getOperationId()));
            saved.put("kind",new JSONString("SERVER_HISTORY"));saved.put("operator",new JSONString(record.getOperator()==null?"":record.getOperator()));
            String raw=saved.toString();parseIntent(raw);
            Storage storage=null;String existing=null;
            try{storage=Storage.getLocalStorageIfSupported();if(storage!=null){existing=storage.getItem(STORAGE);}}
            catch(Exception error){storage=null;}
            if(existing!=null){
                boolean valid;try{parseIntent(existing);valid=true;}catch(Exception invalid){valid=false;}
                if(valid){throw new IllegalStateException();}storage=null;
            }
            this.intent=saved;this.result=null;
            try {if(storage==null){throw new IllegalStateException();}storage.setItem(STORAGE,raw);if(!raw.equals(storage.getItem(STORAGE))){throw new IllegalStateException();}this.storageFault=false;}
            catch(Exception error){this.storageFault=true;}
            render();readOriginal();
        }catch(Exception error){storageFault=true;status.setText(MSGS.remoteRenewalStorageFailed());render();}
    }
    private static JSONObject parseIntent(String raw) {
        if(raw==null||raw.length()>8192){throw new IllegalArgumentException();}JSONObject value=JSONParser.parseStrict(raw).isObject();
        if(value==null||!STORAGE.equals(string(value,"schema"))||!string(value,"operationId").matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")){throw new IllegalArgumentException();}
        String kind=string(value,"kind");string(value,"operator");
        if("CONFIRMED".equals(kind)){
            if(value.size()!=12){throw new IllegalArgumentException();}for(String key:REFERENCES){String field=string(value,key);if(key.endsWith("Id")?!field.matches("[0-9a-f-]{36}"):key.endsWith("Sha256")?!field.matches("[0-9a-f]{64}"):!field.matches("[1-9][0-9]{0,18}")){throw new IllegalArgumentException();}}
        }else if(!"SERVER_HISTORY".equals(kind)||value.size()!=4){throw new IllegalArgumentException();}
        return value;
    }
    private static String string(JSONObject value,String key){JSONValue field=value.get(key);if(field==null||field.isString()==null){throw new IllegalArgumentException();}return field.isString().stringValue();}
    private static native String uuid() /*-{
        try {
            if(!$wnd.crypto){return null;}
            if(typeof $wnd.crypto.randomUUID==='function'){return $wnd.crypto.randomUUID();}
            if(!$wnd.crypto.getRandomValues||!$wnd.Uint8Array){return null;}
            var bytes=new $wnd.Uint8Array(16);$wnd.crypto.getRandomValues(bytes);bytes[6]=(bytes[6]&15)|64;bytes[8]=(bytes[8]&63)|128;
            var hex='';for(var i=0;i<16;i++){hex+=('0'+bytes[i].toString(16)).slice(-2);}
            return hex.slice(0,8)+'-'+hex.slice(8,12)+'-'+hex.slice(12,16)+'-'+hex.slice(16,20)+'-'+hex.slice(20);
        }catch(error){return null;}
    }-*/;
    private static native JavaScriptObject listen(RemoteIdentityRenewalUi owner) /*-{
        var listener=$entry(function(event){if(event.key==='yofc.kura.identity-renewal.intent.v1'){owner.@org.eclipse.kura.web.client.ui.settings.RemoteIdentityRenewalUi::storageChanged()();}});
        $wnd.addEventListener('storage',listener);return listener;
    }-*/;
    private static native void unlisten(JavaScriptObject listener) /*-{if(listener){$wnd.removeEventListener('storage',listener);}}-*/;
}
