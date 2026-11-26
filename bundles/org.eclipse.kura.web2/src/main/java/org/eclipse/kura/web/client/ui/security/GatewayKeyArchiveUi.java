/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import java.util.ArrayList;
import java.util.List;
import com.google.gwt.core.client.GWT;
import com.google.gwt.dom.client.Document;
import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.StyleInjector;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Button;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.ListBox;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.Widget;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** One explicit metadata RPC after review; unknown outcomes recover only through original reads. */
public final class GatewayKeyArchiveUi extends Composite {
    private static final Messages MSGS=GWT.create(Messages.class);
    private static final String[] KINDS={"LEGACY","GENERATION","HANDOFF","ADMISSION","NOT_DISPATCHED"};
    private static boolean styled;
    private final GwtGatewayKeyServiceAsync service=GWT.create(GwtGatewayKeyService.class);
    private final GwtSecurityTokenServiceAsync tokens=GWT.create(GwtSecurityTokenService.class);
    private final ListBox history=new ListBox(),kind=new ListBox();
    private final TextBox original=new TextBox();
    private final Label notice=new Label(),identity=new Label();
    private final Button refresh=button(MSGS.gatewayArchiveRefresh()),previous=button(MSGS.gatewayArchivePrevious()),next=button(MSGS.gatewayArchiveNext()),
            query=button(MSGS.gatewayArchiveQuery()),archive=button(MSGS.gatewayArchiveArchive()),continuation=button(MSGS.gatewayArchiveContinue());
    private final FlowPanel progress=new FlowPanel("progress");
    private final GatewayKeyArchiveDialog confirmation=new GatewayKeyArchiveDialog();
    private final List<GwtGatewayKeyArchive> rows=new ArrayList<>();
    private final List<String> pages=new ArrayList<>();
    private GwtGatewayKeyArchive reviewed;
    private String nextCursor;
    private int page,epoch;
    private boolean enabled,activated,busy;

    public GatewayKeyArchiveUi(){
        styles();FlowPanel panel=new FlowPanel();panel.setStyleName("gateway-key-archive");
        Element title=Document.get().createElement("h2");title.setInnerText(MSGS.gatewayArchiveTitle());panel.getElement().appendChild(title);
        panel.add(new Label(MSGS.gatewayArchiveHelp()));field(panel,MSGS.gatewayArchiveRecords(),history);
        actions(panel,refresh,previous,next);
        for(String value:KINDS)kind.addItem(kindLabel(value),value);
        field(panel,MSGS.gatewayArchiveKind(),kind);original.setMaxLength(36);original.getElement().setAttribute("spellcheck","false");
        original.getElement().setAttribute("autocapitalize","none");original.getElement().setAttribute("autocomplete","off");
        field(panel,MSGS.gatewayArchiveOperation(),original);actions(panel,query,archive,continuation);
        progress.getElement().setAttribute("aria-label",MSGS.gatewayArchiveBusy());panel.add(progress);
        identity.setStyleName("gateway-key-archive-identities");panel.add(identity);notice.getElement().setAttribute("role","status");notice.getElement().setAttribute("aria-atomic","true");panel.add(notice);panel.add(confirmation);
        refresh.addClickHandler(event->{if(ready()){pages.clear();pages.add("");page=0;load();}});
        previous.addClickHandler(event->{if(ready()&&page>0){page--;load();}});
        next.addClickHandler(event->{if(ready()&&nextCursor!=null){while(pages.size()>page+1)pages.remove(pages.size()-1);pages.add(nextCursor);page++;load();}});
        history.addChangeHandler(event->{if(!ready())return;int selected=history.getSelectedIndex()-1;if(selected>=0&&selected<rows.size()){
            GwtGatewayKeyArchive row=rows.get(selected);selectKind(row.kind);original.setText(row.operationId);invalidate();
        }});
        kind.addChangeHandler(event->invalidate());original.addValueChangeHandler(event->invalidate());listenInput(original.getElement(),this);
        query.addClickHandler(event->{if(canQuery())read();});archive.addClickHandler(event->confirm(false));continuation.addClickHandler(event->confirm(true));
        pages.add("");initWidget(panel);render();
    }
    public void enableForAdmin(){enabled=true;render();}
    public void refresh(){if(!enabled||!isAttached())return;epoch++;confirmation.cancel();activated=true;busy=false;reviewed=null;identity.setText("");pages.clear();pages.add("");page=0;load();}
    @Override protected void onDetach(){epoch++;confirmation.cancel();activated=false;busy=false;reviewed=null;super.onDetach();}
    private boolean live(int generation){return enabled&&activated&&isAttached()&&generation==epoch&&visible(getElement());}
    private boolean ready(){return enabled&&activated&&isAttached()&&!busy&&visible(getElement());}
    private String selectedKind(){return kind.getSelectedIndex()<0?"":kind.getSelectedValue();}
    private boolean canQuery(){return ready()&&GatewayKeyArchiveInputs.kind(selectedKind())&&GatewayKeyInputs.id(original.getText());}
    private boolean matches(){return reviewed!=null&&selectedKind().equals(reviewed.kind)&&original.getText().equals(reviewed.operationId)&&GatewayKeyInputs.digest(reviewed.reviewSha256);}
    private void invalidate(){epoch++;confirmation.cancel();busy=false;reviewed=null;identity.setText("");notice.setText(MSGS.gatewayArchiveLocal());render();}
    private void selectKind(String value){for(int i=0;i<kind.getItemCount();i++)if(value.equals(kind.getValue(i))){kind.setSelectedIndex(i);return;}}
    private void render(){
        boolean ready=ready();disabled(refresh,!ready);disabled(previous,!ready||page==0);disabled(next,!ready||nextCursor==null);
        disabled(query,!canQuery());disabled(archive,!ready||!matches()||!reviewed.archiveAllowed);disabled(continuation,!ready||!matches()||!reviewed.continueAllowed);
        original.setEnabled(ready);kind.setEnabled(ready);history.setEnabled(ready);progress.setVisible(busy);
    }
    private void load(){
        if(!ready())return;final int generation=++epoch;final String cursor=pages.get(page);busy=true;confirmation.cancel();reviewed=null;identity.setText("");render();
        token(generation,value->service.listArchives(value,cursor,new AsyncCallback<GwtGatewayKeyArchivePage>(){
            @Override public void onFailure(Throwable failure){unavailable(generation);}
            @Override public void onSuccess(GwtGatewayKeyArchivePage result){
                if(!live(generation))return;busy=false;
                if(result==null||result.records==null||result.records.size()>20||(result.nextCursor!=null&&(!GatewayKeyArchiveInputs.cursor(result.nextCursor)||result.nextCursor.isEmpty()))){unavailable(generation);return;}
                for(GwtGatewayKeyArchive row:result.records)if(!valid(row)){unavailable(generation);return;}
                rows.clear();rows.addAll(result.records);history.clear();history.addItem(MSGS.gatewayArchiveRecords(),"");
                for(GwtGatewayKeyArchive row:rows)history.addItem(kindLabel(row.kind)+" · "+actionLabel(row.action)+" · "+row.operationId,row.kind+":"+row.operationId);
                nextCursor=result.nextCursor;notice.setText(rows.isEmpty()?MSGS.gatewayArchiveEmpty():MSGS.gatewayArchiveLoaded());render();
            }
        }));
    }
    private void read(){
        if(!canQuery())return;final int generation=++epoch;final String type=selectedKind(),id=original.getText();busy=true;reviewed=null;confirmation.cancel();render();
        token(generation,value->service.getArchive(value,type,id,new AsyncCallback<GwtGatewayKeyArchive>(){
            @Override public void onFailure(Throwable failure){unavailable(generation);}
            @Override public void onSuccess(GwtGatewayKeyArchive result){if(live(generation)){busy=false;show(result,type,id);}}
        }));
    }
    private void confirm(boolean continuing){
        if(!ready()||!matches()||(continuing?!reviewed.continueAllowed:!reviewed.archiveAllowed))return;
        final int generation=epoch;final GwtGatewayKeyArchive snapshot=reviewed;
        String ids=MSGS.gatewayArchiveKind()+": "+kindLabel(snapshot.kind)+"\n"+MSGS.gatewayArchiveOperation()+": "+snapshot.operationId;
        if(GatewayKeyInputs.id(snapshot.archiveId))ids+="\n"+MSGS.gatewayArchiveOriginal()+": "+snapshot.archiveId;
        if(!confirmation.show(continuing?MSGS.gatewayArchiveContinueTitle():MSGS.gatewayArchiveConfirmTitle(),
            continuing?MSGS.gatewayArchiveContinueHelp():MSGS.gatewayArchiveConfirmHelp(),ids,MSGS.gatewayArchiveCancel(),
            continuing?MSGS.gatewayArchiveApplyContinue():MSGS.gatewayArchiveApply(),()->{
                if(live(generation)&&ready()&&reviewed==snapshot&&matches())submit(snapshot,continuing);
            }))notice.setText(MSGS.gatewayArchiveBrowser());
    }
    private void submit(GwtGatewayKeyArchive snapshot,boolean continuing){
        if(!ready()||!matches())return;final int generation=++epoch;busy=true;render();
        token(generation,value->service.archiveRecord(value,snapshot.kind,snapshot.operationId,snapshot.reviewSha256,continuing,new AsyncCallback<GwtGatewayKeyArchive>(){
            @Override public void onFailure(Throwable failure){if(live(generation)){busy=false;reviewed=null;notice.setText(MSGS.gatewayArchivePending());render();}}
            @Override public void onSuccess(GwtGatewayKeyArchive result){if(live(generation)){busy=false;show(result,snapshot.kind,snapshot.operationId);}}
        }));
    }
    private void show(GwtGatewayKeyArchive result,String type,String id){
        if(!valid(result)||!type.equals(result.kind)||!id.equals(result.operationId)){unavailable(epoch);return;}
        reviewed=result;String text=MSGS.gatewayArchiveOperation()+": "+id;
        if(GatewayKeyInputs.id(result.archiveId))text+="\n"+MSGS.gatewayArchiveOriginal()+": "+result.archiveId;identity.setText(text);
        if(result.archived)notice.setText(MSGS.gatewayArchiveDone());
        else if("STALE_REVIEW".equals(result.error))notice.setText(MSGS.gatewayArchiveStale());
        else if("ARCHIVE_PREFLIGHT_REFUSED".equals(result.error)||"ARCHIVE_NOT_ALLOWED".equals(result.error))notice.setText(MSGS.gatewayArchiveRefused());
        else if(result.continueAllowed)notice.setText(MSGS.gatewayArchiveContinuable());
        else if(result.privateAttempt)notice.setText(MSGS.gatewayArchivePending());
        else if(result.archiveAllowed)notice.setText("LOCAL_RECEIPT".equals(result.state)?MSGS.gatewayArchiveNoDispatchReady():MSGS.gatewayArchiveReady());
        else notice.setText(MSGS.gatewayArchiveUnavailable());render();
    }
    private void unavailable(int generation){if(live(generation)){busy=false;reviewed=null;notice.setText(MSGS.gatewayArchiveUnavailable());render();}}
    private static boolean valid(GwtGatewayKeyArchive value){return value!=null&&GatewayKeyArchiveInputs.kind(value.kind)&&GatewayKeyInputs.id(value.operationId)
            &&(value.archiveId==null||GatewayKeyInputs.id(value.archiveId))&&(value.reviewSha256==null||GatewayKeyInputs.digest(value.reviewSha256))
            &&value.state!=null&&(!(value.archiveAllowed||value.continueAllowed)||GatewayKeyInputs.digest(value.reviewSha256))&&!(value.archiveAllowed&&value.continueAllowed)
            &&(!value.privateAttempt||GatewayKeyInputs.id(value.archiveId))&&(!value.archiveAllowed||!value.privateAttempt)
            &&(!value.continueAllowed||value.privateAttempt)&&(!value.archived||(value.privateAttempt&&!value.archiveAllowed&&!value.continueAllowed));}
    @FunctionalInterface private interface TokenAction{void run(GwtXSRFToken token);}
    private void token(int generation,TokenAction action){tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>(){
        @Override public void onFailure(Throwable failure){unavailable(generation);}
        @Override public void onSuccess(GwtXSRFToken value){if(live(generation))action.run(value);}
    });}
    private static Button button(String text){Button value=new Button(text);value.getElement().setAttribute("type","button");return value;}
    private static void disabled(Button value,boolean disabled){value.getElement().setAttribute("aria-disabled",Boolean.toString(disabled));}
    private static void actions(FlowPanel panel,Button...buttons){FlowPanel actions=new FlowPanel();actions.setStyleName("gateway-key-archive-actions");for(Button button:buttons)actions.add(button);panel.add(actions);}
    private static void field(FlowPanel panel,String text,Widget widget){
        String id=Document.get().createUniqueId();widget.getElement().setId(id);Element label=Document.get().createElement("label");label.setAttribute("for",id);label.setInnerText(text);
        FlowPanel field=new FlowPanel();field.setStyleName("gateway-key-archive-field");field.getElement().appendChild(label);field.add(widget);panel.add(field);
    }
    private static String kindLabel(String kind){switch(kind){case "LEGACY":return MSGS.gatewayArchiveLegacy();case "GENERATION":return MSGS.gatewayArchiveGeneration();case "HANDOFF":return MSGS.gatewayArchiveHandoff();case "ADMISSION":return MSGS.gatewayArchiveAdmission();default:return MSGS.gatewayArchiveNoDispatch();}}
    private static String actionLabel(String action){if("backup-create".equals(action))return MSGS.gatewayArchiveActionBackup();if("restore".equals(action))return MSGS.gatewayArchiveActionRestore();if("generation-prepare".equals(action))return MSGS.gatewayArchiveActionPrepare();if("generation-backup-verify".equals(action))return MSGS.gatewayArchiveActionVerify();return MSGS.gatewayArchiveActionHandoff();}
    private static native void listenInput(Element input,GatewayKeyArchiveUi owner) /*-{input.addEventListener('input',function(){owner.@org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveUi::invalidate()();});}-*/;
    private static native boolean visible(Element element) /*-{return !!element&&element.getClientRects().length>0;}-*/;
    private static void styles(){if(styled)return;styled=true;StyleInjector.inject(
        ".gateway-key-archive{margin-block:1.25rem;max-inline-size:54rem}.gateway-key-archive-field{margin-block:.75rem}.gateway-key-archive-field>label{display:block;font-weight:600;margin-block-end:.25rem}"
        +".gateway-key-archive-field>select,.gateway-key-archive-field>input{box-sizing:border-box;max-inline-size:100%;inline-size:100%;min-block-size:2.25rem}.gateway-key-archive-actions{display:flex;flex-wrap:wrap;gap:.5rem;margin-block:.75rem}"
        +".gateway-key-archive button,.gateway-key-archive-dialog button{min-block-size:2.25rem;min-inline-size:2.25rem;padding:.4rem .9rem}.gateway-key-archive button[aria-disabled=true]{opacity:.65;cursor:default}"
        +".gateway-key-archive button:focus-visible,.gateway-key-archive-dialog button:focus-visible{outline:auto;outline-offset:3px}.gateway-key-archive-identities{overflow-wrap:anywhere;white-space:pre-wrap}"
        +".gateway-key-archive-dialog{box-sizing:border-box;max-inline-size:42rem;inline-size:calc(100% - 2rem);max-block-size:calc(100dvh - 2rem);overflow:auto;margin:auto;padding:1.25rem;border-radius:.5rem}"
        +".gateway-key-archive-dialog:modal{overscroll-behavior:contain}.gateway-key-archive-dialog::backdrop{background:rgb(0 0 0 / .35);overflow:hidden;overscroll-behavior:contain}"
        +"@media(pointer:coarse){.gateway-key-archive button,.gateway-key-archive-dialog button{min-block-size:44px}}",true);}
}
