/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import java.util.ArrayList;
import java.util.List;
import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.JavaScriptObject;
import com.google.gwt.dom.client.Document;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.Button;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.HTMLPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.ListBox;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;

/** Original reservation metadata only. This panel never creates or retries a key operation. */
public final class GatewayKeyAdmissionUi extends Composite {
    private static final Messages M=GWT.create(Messages.class);
    private final GwtGatewayKeyServiceAsync service=GWT.create(GwtGatewayKeyService.class);
    private final GwtSecurityTokenServiceAsync tokens=GWT.create(GwtSecurityTokenService.class);
    private final ListBox choices=new ListBox();
    private final Button read=new Button(M.gatewayKeyAdmissionRead()),close=new Button(M.gatewayKeyAdmissionClose());
    private final Label state=new Label(),notice=new Label();
    private final HTMLPanel progress=new HTMLPanel("progress","");
    private List<GwtGatewayKeyAdmission> rows=new ArrayList<>();
    private boolean enabled,busy;
    private int epoch;
    private JavaScriptObject confirmation;

    public GatewayKeyAdmissionUi() {
        installStyle();
        FlowPanel panel=new FlowPanel();panel.setStyleName("gateway-key-admissions");
        panel.add(new HTMLPanel("h3",SafeHtmlUtils.htmlEscape(M.gatewayKeyAdmissionTitle())));
        panel.add(new Label(M.gatewayKeyAdmissionHelp()));
        String id=Document.get().createUniqueId();choices.getElement().setId(id);
        HTMLPanel label=new HTMLPanel("label",SafeHtmlUtils.htmlEscape(M.gatewayKeyAdmissionSelect()));label.getElement().setAttribute("for",id);
        state.getElement().setId(Document.get().createUniqueId());choices.getElement().setAttribute("aria-describedby",state.getElement().getId());
        choices.getElement().getStyle().setProperty("maxWidth","100%");
        notice.getElement().setAttribute("role","status");notice.getElement().setAttribute("aria-atomic","true");
        state.getElement().getStyle().setProperty("overflowWrap","anywhere");
        read.getElement().setAttribute("type","button");close.getElement().setAttribute("type","button");
        progress.getElement().setAttribute("aria-label",M.gatewayKeyAdmissionRead());progress.setVisible(false);
        panel.add(read);panel.add(progress);panel.add(label);panel.add(choices);panel.add(state);panel.add(close);panel.add(notice);
        read.addClickHandler(event->refresh());choices.addChangeHandler(event->render());close.addClickHandler(event->confirm());
        initWidget(panel);getElement().setId(Document.get().createUniqueId());render();
    }
    public void enableForAdmin() { enabled=true;render(); }
    public void refresh() {
        if(!enabled || !isAttached() || busy) { return; }
        dispose(confirmation);confirmation=null;int current=++epoch;busy=true;render();
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { failed(current); }
            @Override public void onSuccess(GwtXSRFToken token) {
                if(!live(current)) { return; }
                service.listAdmissions(token,new AsyncCallback<List<GwtGatewayKeyAdmission>>() {
                    @Override public void onFailure(Throwable error) { if(live(current)) { rows.clear();choices.clear();failed(current); } }
                    @Override public void onSuccess(List<GwtGatewayKeyAdmission> result) {
                        if(!live(current)) { return; }
                        rows=result==null?new ArrayList<>():result;choices.clear();
                        for(GwtGatewayKeyAdmission row:rows) { choices.addItem(kind(row.kind)+" — "+row.operationId); }
                        busy=false;notice.setText(rows.isEmpty()?M.gatewayKeyAdmissionEmpty():"");render();
                    }
                });
            }
        });
    }
    private boolean live(int value) { return enabled && isAttached() && value==epoch; }
    private GwtGatewayKeyAdmission selected() { int i=choices.getSelectedIndex();return i<0 || i>=rows.size()?null:rows.get(i); }
    private void render() {
        GwtGatewayKeyAdmission row=selected();read.setEnabled(enabled && !busy);choices.setEnabled(enabled && !busy && !rows.isEmpty());
        close.setEnabled(enabled && !busy && row!=null && row.closeAllowed && ("RESERVED".equals(row.state) || "NOT_ADMITTED".equals(row.state)));
        progress.setVisible(busy);getElement().setAttribute("aria-busy",Boolean.toString(busy));
        state.setText(row==null?"":message(row.state));
    }
    private static String kind(String value) {
        if("LEGACY".equals(value)) { return M.gatewayKeyAdmissionLegacy(); }
        if("GENERATION".equals(value)) { return M.gatewayKeyAdmissionGeneration(); }
        return M.gatewayKeyAdmissionHandoff();
    }
    private static String message(String value) {
        if("RESERVED".equals(value)) { return M.gatewayKeyAdmissionReserved(); }
        if("NOT_ADMITTED".equals(value)) { return M.gatewayKeyAdmissionNotSent(); }
        if("TERMINAL".equals(value)) { return M.gatewayKeyAdmissionTerminal(); }
        return M.gatewayKeyAdmissionUnknown();
    }
    private void failed(int current) {
        if(live(current)) { busy=false;for(var row:rows) { row.closeAllowed=false; }notice.setText(M.gatewayKeyAdmissionUnavailable());render(); }
    }
    private void confirm() {
        GwtGatewayKeyAdmission row=selected();if(row==null || !close.isEnabled()) { return; }
        confirmation=showConfirmation(this,row.kind,row.operationId,epoch,M.gatewayKeyAdmissionConfirm(),M.gatewayKeyAdmissionConfirmHelp(),M.gatewayKeyAdmissionCancel(),M.gatewayKeyAdmissionClose());
        if(confirmation==null) { notice.setText(M.gatewayKeyAdmissionUnavailable()); }
    }
    private void confirmed(String kind,String id,int current) {
        if(!live(current) || busy) { return; }confirmation=null;busy=true;render();
        tokens.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable error) { failed(current); }
            @Override public void onSuccess(GwtXSRFToken token) {
                if(!live(current)) { return; }
                service.closeAdmission(token,kind,id,new AsyncCallback<Void>() {
                    @Override public void onFailure(Throwable error) { failed(current); }
                    @Override public void onSuccess(Void ignored) {
                        if(!live(current)) { return; }busy=false;for(var row:rows) { row.closeAllowed=false;if(id.equals(row.operationId) && kind.equals(row.kind))row.state="NOT_ADMITTED"; }render();
                        notice.setText(M.gatewayKeyAdmissionClosed());
                        read.setFocus(true);
                    }
                });
            }
        });
    }
    @Override protected void onDetach() { epoch++;busy=false;rows.clear();choices.clear();dispose(confirmation);confirmation=null;super.onDetach(); }
    private static native JavaScriptObject showConfirmation(GatewayKeyAdmissionUi self,String kind,String id,int current,String title,String description,String cancel,String accept) /*-{
        var doc=$doc,d=doc.createElement('dialog');if(typeof d.showModal!=='function'){return null;}
        var host=self.@com.google.gwt.user.client.ui.UIObject::getElement()(),h=doc.createElement('h3'),p=doc.createElement('p'),identity=doc.createElement('p');
        d.className='gateway-key-admission-confirm';h.id=host.id+'-confirm-title';h.textContent=title;p.textContent=description;identity.textContent=id;
        d.setAttribute('aria-labelledby',h.id);d.appendChild(h);d.appendChild(p);d.appendChild(identity);
        var form=doc.createElement('form');form.method='dialog';
        var no=doc.createElement('button');no.type='submit';no.value='cancel';no.autofocus=true;no.textContent=cancel;
        var yes=doc.createElement('button');yes.type='submit';yes.value='close';yes.textContent=accept;
        form.appendChild(no);form.appendChild(yes);d.appendChild(form);
        d.returnValue='';d.addEventListener('close',$entry(function(){var chosen=d.returnValue;d.returnValue='';d.remove();if(chosen==='close'){self.@org.eclipse.kura.web.client.ui.security.GatewayKeyAdmissionUi::confirmed(Ljava/lang/String;Ljava/lang/String;I)(kind,id,current);}}));
        host.appendChild(d);d.showModal();return d;
    }-*/;
    private static native void installStyle() /*-{
        var doc=$doc;
        if(!doc.getElementById('gateway-key-admission-style')){
            var css=doc.createElement('style');css.id='gateway-key-admission-style';
            css.textContent='.gateway-key-admissions{display:grid;gap:.75rem;min-inline-size:0}.gateway-key-admissions button,.gateway-key-admission-confirm button{min-block-size:24px;padding:.5rem .75rem}.gateway-key-admission-confirm{box-sizing:border-box;max-inline-size:min(36rem,calc(100vw - 2rem));overflow-wrap:anywhere}.gateway-key-admission-confirm:modal{overscroll-behavior:contain}.gateway-key-admission-confirm::backdrop{overflow:hidden;overscroll-behavior:contain}.gateway-key-admissions select{min-inline-size:0;box-sizing:border-box}.gateway-key-admission-confirm form{display:flex;flex-wrap:wrap;justify-content:flex-end;gap:.75rem}';doc.head.appendChild(css);
        }
    }-*/;
    private static native void dispose(JavaScriptObject dialog) /*-{
        if(dialog){dialog.returnValue='';if(dialog.open){dialog.close();}dialog.remove();}
    }-*/;
}
