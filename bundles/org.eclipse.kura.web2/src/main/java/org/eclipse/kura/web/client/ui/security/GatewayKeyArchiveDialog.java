/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import com.google.gwt.dom.client.Document;
import com.google.gwt.dom.client.Element;
import com.google.gwt.user.client.ui.Widget;

/** Native modal ownership/focus and one cleared return value per explicit choice. */
final class GatewayKeyArchiveDialog extends Widget {
    private final Element title=Document.get().createElement("h2"),description=Document.get().createElement("p"),
            details=Document.get().createElement("p"),cancel=Document.get().createElement("button"),confirm=Document.get().createElement("button");
    private Runnable pending;
    GatewayKeyArchiveDialog(){
        Element dialog=Document.get().createElement("dialog"),form=Document.get().createElement("form"),actions=Document.get().createDivElement();
        setElement(dialog);setStyleName("gateway-key-archive-dialog");title.setId(Document.get().createUniqueId());description.setId(Document.get().createUniqueId());
        dialog.setAttribute("aria-labelledby",title.getId());dialog.setAttribute("aria-describedby",description.getId());
        form.setAttribute("method","dialog");actions.setClassName("gateway-key-archive-actions");details.setClassName("gateway-key-archive-identities");
        for(Element button:new Element[]{cancel,confirm})button.setAttribute("type","submit");
        cancel.setAttribute("value","cancel");cancel.setAttribute("autofocus","");cancel.setClassName("btn btn-default");
        confirm.setAttribute("value","confirm");confirm.setClassName("btn btn-primary");
        actions.appendChild(cancel);actions.appendChild(confirm);form.appendChild(actions);
        dialog.appendChild(title);dialog.appendChild(description);dialog.appendChild(details);dialog.appendChild(form);listen(dialog,this);
    }
    boolean show(String heading,String help,String identity,String cancelText,String confirmText,Runnable action){
        cancel();title.setInnerText(heading);description.setInnerText(help);details.setInnerText(identity);cancel.setInnerText(cancelText);confirm.setInnerText(confirmText);
        pending=action;if(!open(getElement())){pending=null;return false;}return true;
    }
    void cancel(){pending=null;close(getElement());}
    private void chosen(boolean confirmed){Runnable action=pending;pending=null;if(confirmed&&action!=null)action.run();}
    @Override protected void onDetach(){cancel();super.onDetach();}
    private static native boolean open(Element dialog) /*-{
        if (typeof dialog.showModal !== 'function') return false;
        dialog.returnValue = '';
        dialog.showModal();
        return true;
    }-*/;
    private static native void close(Element dialog) /*-{ if (dialog.open) dialog.close(); }-*/;
    private static native void listen(Element dialog,GatewayKeyArchiveDialog owner) /*-{
        dialog.addEventListener('close', function () {
            if (dialog.open) return;
            var choice = dialog.returnValue;
            dialog.returnValue = '';
            owner.@org.eclipse.kura.web.client.ui.security.GatewayKeyArchiveDialog::chosen(Z)(choice === 'confirm');
        });
    }-*/;
}
