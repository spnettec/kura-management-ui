/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;

import java.util.*;
import com.google.gwt.core.client.GWT;
import com.google.gwt.storage.client.Storage;
import com.google.gwt.user.client.Window;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.*;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt.State;
import org.eclipse.kura.web.shared.service.*;

/** A pending action survives reload. Only metadata is stored; no code here can replay a payload. */
public final class ConfigurationOperationsUi {
    public interface Submission { void send(ConfigurationOperation operation); }
    private interface LockAction { void run(); }
    private static ConfigurationOperationsUi instance;
    private static final Messages M=GWT.create(Messages.class);
    private final GwtComponentServiceAsync service=GWT.create(GwtComponentService.class);
    private final GwtDriverAndAssetServiceAsync driverAssets=GWT.create(GwtDriverAndAssetService.class);
    private final GwtSecurityTokenServiceAsync tokens=GWT.create(GwtSecurityTokenService.class);
    private final String prefix="kura.configuration.operations.v1:"+GWT.getModuleBaseURL()+":";
    private final DialogBox dialog=new DialogBox(false,true);
    private final Label identity=new Label(),status=new Label(),observation=new Label();
    private final Button query=new Button(),inspect=new Button(),acknowledge=new Button(),cancel=new Button();
    private Storage storage;
    private ConfigurationOperation operation;
    private GwtConfigurationOperationReceipt receipt;
    private boolean busy,originalReplyReceived;
    private Runnable reviewedContinuation;
    private int queryGeneration;
    private ConfigurationOperationsUi() {
        // Avoid the legacy .gwt-DialogBox width rule: it clips a receipt and leaves buttons outside its background.
        dialog.setStyleName("configuration-operation-dialog");
        dialog.setGlassEnabled(true);dialog.setText(M.configurationOperationTitle());
        dialog.getElement().getStyle().setZIndex(20001);
        dialog.getElement().getStyle().setBackgroundColor("white");
        dialog.getElement().getStyle().setProperty("border","1px solid #b6c4cf");
        dialog.getElement().getStyle().setProperty("borderRadius","6px");
        dialog.getElement().getStyle().setProperty("padding","18px");
        dialog.getElement().getStyle().setProperty("boxShadow","0 8px 32px rgba(0,0,0,0.25)");
        dialog.setWidth("640px");
        FlowPanel body=new FlowPanel();body.setWidth("600px");
        body.add(new Label(M.configurationOperationExplanation()));body.add(identity);body.add(status);body.add(observation);
        query.setText(M.configurationOperationQuery());inspect.setText(M.configurationOperationInspect());
        acknowledge.setText(M.configurationOperationAcknowledge());cancel.setText(M.configurationOperationCancelUnreserved());
        for(Button button:Arrays.asList(query,inspect,acknowledge,cancel)) {
            button.setStyleName("btn btn-default");
            button.getElement().getStyle().setProperty("margin","8px 4px 0 0");
        }
        for(Label label:Arrays.asList(identity,status,observation))label.getElement().getStyle().setProperty("marginTop","12px");
        body.add(query);body.add(inspect);body.add(acknowledge);body.add(cancel);dialog.setWidget(body);
        query.addClickHandler(e->read(false));inspect.addClickHandler(e->read(true));
        acknowledge.addClickHandler(e->{if(receipt!=null&&receipt.getState()==State.RECOVERED)acknowledgeRecovered();else acknowledge();});cancel.addClickHandler(e->cancel());
        listen(this,prefix);refresh();
    }
    private static ConfigurationOperationsUi get(){if(instance==null)instance=new ConfigurationOperationsUi();return instance;}
    public static void init(){get().refresh();}
    public static boolean hasPending(){return get().pending();}
    public static void begin(String kind,String pid,String factory,Submission submission) {
        begin(ConfigurationOperation.Domain.GENERIC,kind,pid,factory,submission);
    }
    public static void beginDriverAsset(String kind,String pid,String factory,Submission submission) {
        begin(ConfigurationOperation.Domain.DRIVER_ASSET_V1,kind,pid,factory,submission);
    }
    private static void begin(ConfigurationOperation.Domain domain,String kind,String pid,String factory,Submission submission) {
        ConfigurationOperationsUi ui=get();
        withLock(ui.prefix,()->ui.reserve(domain,kind,pid,factory,submission),()->{
            ui.refresh();if(!ui.pending())Window.alert(M.configurationOperationStorageUnavailable());
        });
    }
    public static void originalSucceeded(String id){
        originalSucceeded(id,null);
    }
    public static void originalSucceeded(String id,Runnable continuation){
        ConfigurationOperationsUi ui=get();
        if(ui.operation!=null&&ui.operation.id().equals(id)){ui.originalReplyReceived=true;ui.reviewedContinuation=continuation;ui.read(true);}
    }
    public static void originalFailed(String id){
        ConfigurationOperationsUi ui=get();
        if(ui.operation!=null&&ui.operation.id().equals(id)){ui.originalReplyReceived=false;ui.reviewedContinuation=null;ui.read(false);}
    }
    private boolean pending() {
        try {
            Storage current=Storage.getLocalStorageIfSupported();
            if(current==null)return true;
            for(int i=0;i<current.getLength();i++)if(current.key(i).startsWith(prefix))return true;
            return false;
        }catch(RuntimeException unavailable){return true;}
    }
    private void reserve(ConfigurationOperation.Domain domain,String kind,String pid,String factory,Submission submission) {
        if(pending()){refresh();return;}
        try {
            storage=Storage.getLocalStorageIfSupported();
            if(storage==null)throw new IllegalStateException();
            String id=newId();ConfigurationOperation next=new ConfigurationOperation(id,kind,pid,factory,domain);
            String key=prefix+id;
            storage.setItem(key,next.encode());
            if(!next.encode().equals(storage.getItem(key)))throw new IllegalStateException();
            queryGeneration++;busy=false;operation=next;receipt=null;originalReplyReceived=false;reviewedContinuation=null;
            show();status.setText(M.configurationOperationSending());buttons();
            // Only this original user action owns the submission callback. It is never retained or retried.
            submission.send(next);
        }catch(RuntimeException uncertain){refresh();if(!pending())Window.alert(M.configurationOperationStorageUnavailable());}
    }
    private void refresh() {
        try {
            storage=Storage.getLocalStorageIfSupported();if(storage==null)throw new IllegalStateException();
            List<String> keys=new ArrayList<>();
            for(int i=0;i<storage.getLength();i++)if(storage.key(i).startsWith(prefix))keys.add(storage.key(i));
            Collections.sort(keys);
            if(keys.isEmpty()){queryGeneration++;busy=false;operation=null;receipt=null;reviewedContinuation=null;dialog.hide();return;}
            String key=keys.get(0);ConfigurationOperation next=ConfigurationOperation.decode(storage.getItem(key));
            if(!key.equals(prefix+next.id()))throw new IllegalArgumentException();
            if(operation==null||!operation.encode().equals(next.encode())){queryGeneration++;busy=false;receipt=null;originalReplyReceived=false;reviewedContinuation=null;}
            operation=next;show();status.setText(M.configurationOperationUnresolved());buttons();
        }catch(RuntimeException unsafe){queryGeneration++;busy=false;operation=null;receipt=null;reviewedContinuation=null;show();status.setText(M.configurationOperationReferenceInvalid());buttons();}
    }
    private void show(){identity.setText(operation==null?"":operation.id()+" — "+operation.pid());dialog.center();}
    private void buttons() {
        boolean matches=operation!=null&&operation.matches(receipt);
        query.setEnabled(!busy&&operation!=null);inspect.setEnabled(!busy&&matches
                &&(receipt.getState()==State.CORE_COMMITTED||receipt.getState()==State.RECOVERED));
        acknowledge.setText(receipt!=null&&receipt.getState()==State.RECOVERED
                ?M.configurationOperationAcknowledgeRecovered():M.configurationOperationAcknowledge());
        acknowledge.setEnabled(!busy&&operation!=null
                &&(operation.canAcknowledge(receipt)||operation.canAcknowledgeRecovered(receipt)));
        cancel.setEnabled(!busy&&operation!=null&&operation.canRequestCancellation(receipt));
    }
    private interface ReadAction { void run(GwtXSRFToken token,AsyncCallback<GwtConfigurationOperationReceipt> callback); }
    private void request(ReadAction action) {
        if(busy||operation==null)return;
        String id=operation.id();int generation=++queryGeneration;busy=true;buttons();
        Timer deadline=new Timer(){@Override public void run(){
            if(generation==queryGeneration){queryGeneration++;failed(id);}
        }};
        deadline.schedule(15000);
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error){if(generation==queryGeneration){deadline.cancel();failed(id);}}
            @Override public void onSuccess(GwtXSRFToken token){
                if(generation!=queryGeneration)return;
                action.run(token,new AsyncCallback<GwtConfigurationOperationReceipt>() {
                @Override public void onFailure(Throwable error){if(generation==queryGeneration){deadline.cancel();failed(id);}}
                @Override public void onSuccess(GwtConfigurationOperationReceipt result){
                    if(generation!=queryGeneration)return;deadline.cancel();
                    busy=false;if(operation==null||!operation.id().equals(id))return;
                    receipt=result;
                    // An unknown/corrupt receipt may lack metadata: preserve its ID and the gate.
                    if(result==null||!id.equals(result.getOperationId())){receipt=null;status.setText(M.configurationOperationUnresolved());}
                    else {status.setText(stateText(result.getState()));observation.setText(observationText(result.getCurrentObservation()));}
                    buttons();
                    if(originalReplyReceived&&operation.canAcknowledge(receipt))acknowledge();
                }
            });}
        });
    }
    private void failed(String id){busy=false;if(operation!=null&&operation.id().equals(id)){receipt=null;status.setText(M.configurationOperationQueryUnavailable());buttons();}}
    private void read(boolean inspectCurrent) {
        if(operation==null||busy)return;final String id=operation.id();
        request((token,callback)->{
            if(operation.domain()==ConfigurationOperation.Domain.DRIVER_ASSET_V1) {
                if(inspectCurrent)driverAssets.inspectDriverAssetOperation(token,id,callback);
                else driverAssets.getDriverAssetOperationReceipt(token,id,callback);
            } else {
                if(inspectCurrent)service.inspectConfigurationOperation(token,id,callback);
                else service.getConfigurationOperationReceipt(token,id,callback);
            }
        });
    }
    private void cancel() {
        if(operation==null||busy||!operation.canRequestCancellation(receipt))return;
        ConfigurationOperation original=operation;originalReplyReceived=false;reviewedContinuation=null;
        request((token,callback)->{
            int generation=queryGeneration;
            withLock(prefix,()->{
                if(generation!=queryGeneration||!busy)return;
                try {
                    ConfigurationOperation saved=ConfigurationOperation.decode(storage.getItem(prefix+original.id()));
                    if(!saved.encode().equals(original.encode())||saved.cancellationIssued())throw new IllegalStateException();
                    ConfigurationOperation marked=saved.markCancellationIssued();storage.setItem(prefix+saved.id(),marked.encode());
                    if(!marked.encode().equals(storage.getItem(prefix+saved.id())))throw new IllegalStateException();
                    operation=marked;buttons();
                    if(marked.domain()==ConfigurationOperation.Domain.DRIVER_ASSET_V1)
                        driverAssets.cancelUnreservedDriverAssetOperation(token,marked.id(),callback);
                    else service.cancelUnreservedConfigurationOperation(token,marked.id(),callback);
                }catch(RuntimeException uncertain){callback.onFailure(uncertain);}
            },()->callback.onFailure(new IllegalStateException("Operation reference unavailable")));
        });
    }
    private void acknowledge() {
        if(operation==null||busy||!operation.canAcknowledge(receipt))return;
        forgetReviewedReference();
    }
    private void acknowledgeRecovered() {
        if(operation==null||busy||!operation.canAcknowledgeRecovered(receipt))return;
        // Only the explicit recovery-labelled click reaches this path; never an original RPC callback.
        forgetReviewedReference();
    }
    private void forgetReviewedReference() {
        ConfigurationOperation accepted=operation;
        Runnable continuation=accepted.canContinueOriginalFlow(receipt,originalReplyReceived)?reviewedContinuation:null;
        withLock(prefix,()->{
            try {
                if(!accepted.encode().equals(ConfigurationOperation.decode(storage.getItem(prefix+accepted.id())).encode()))throw new IllegalStateException();
                storage.removeItem(prefix+accepted.id());
                if(storage.getItem(prefix+accepted.id())!=null)throw new IllegalStateException();
                reviewedContinuation=null;
                operation=null;receipt=null;originalReplyReceived=false;busy=false;queryGeneration++;dialog.hide();
                if(continuation==null)Window.Location.reload();else continuation.run();
            }catch(RuntimeException changed){refresh();}
        },()->refresh());
    }
    private static String stateText(State state) {
        if(state==null)return M.configurationOperationUnresolved();
        switch(state) {
        case NOT_FOUND:return M.configurationOperationNotFound();
        case RESERVED:return M.configurationOperationReserved();
        case REJECTED:return M.configurationOperationRejected();
        case CORE_COMMITTED:return M.configurationOperationCoreCommitted();
        case RECOVERED:return M.configurationOperationRecovered();
        case CANCELLED:return M.configurationOperationCancelled();
        default:return M.configurationOperationUnresolved();
        }
    }
    private static String observationText(String value) {
        if("CURRENT_INSTANCE_READY".equals(value))return M.configurationOperationCurrentReady();
        if("CURRENT_INSTANCE_ABSENT".equals(value))return M.configurationOperationCurrentAbsent();
        if("NOT_CHECKED".equals(value))return M.configurationOperationNotInspected();
        return M.configurationOperationInspectionUnavailable();
    }
    private static native String newId() /*-{
        if(!$wnd.crypto||!$wnd.crypto.randomUUID)throw new Error("secure operation ID unavailable");
        return "op-"+$wnd.crypto.randomUUID();
    }-*/;
    private static native void withLock(String name,LockAction action,LockAction unavailable) /*-{
        var fail=$entry(function(){unavailable.@org.eclipse.kura.web.client.util.ConfigurationOperationsUi.LockAction::run()();});
        if(!$wnd.navigator.locks){fail();return;}
        $wnd.navigator.locks.request(name,{ifAvailable:true},$entry(function(lock){
            if(!lock){fail();return;}
            action.@org.eclipse.kura.web.client.util.ConfigurationOperationsUi.LockAction::run()();
        }))["catch"](fail);
    }-*/;
    private static native void listen(ConfigurationOperationsUi ui,String prefix) /*-{
        $wnd.addEventListener("storage",$entry(function(event){
            if(event.key===null||event.key.indexOf(prefix)===0)
                ui.@org.eclipse.kura.web.client.util.ConfigurationOperationsUi::refresh()();
        }));
    }-*/;
}
