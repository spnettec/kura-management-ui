/*******************************************************************************
 * Copyright (c) 2025 Eurotech and/or its affiliates and others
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
package org.eclipse.kura.web.client.ui.wires;

import org.eclipse.kura.web.Console;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.request.RequestQueue;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;
import org.gwtbootstrap3.client.ui.Button;
import org.gwtbootstrap3.client.ui.Modal;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;

public class WiregraphDownloadModal extends Composite {

    private static final String XML_DOWNLOAD_FORMAT = "XML";
    private static final String JSON_DOWNLOAD_FORMAT = "JSON";

    private static final Messages MSGS = GWT.create(Messages.class);
    private static WiregraphDownloadModalUiBinder uiBinder = GWT.create(WiregraphDownloadModalUiBinder.class);
    private final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);

    interface WiregraphDownloadModalUiBinder extends UiBinder<Widget, WiregraphDownloadModal> {
    }

    @UiField
    Modal wiregraphModal;
    @UiField
    Button downloadXml;
    @UiField
    Button downloadJson;
    @UiField
    Button cancelButton;

    public WiregraphDownloadModal() {
        initWidget(uiBinder.createAndBindUi(this));
        this.wiregraphModal.setTitle(MSGS.deviceWiregraphDownloadModalTitle());
        this.cancelButton.addClickHandler(event -> this.wiregraphModal.hide());
        this.downloadXml.addClickHandler(event -> onWiregraphDownload(XML_DOWNLOAD_FORMAT));
        this.downloadJson.addClickHandler(event -> onWiregraphDownload(JSON_DOWNLOAD_FORMAT));
    }

    public void show() {
        this.wiregraphModal.show();
    }

    private void onWiregraphDownload(String format) {
        RequestQueue.submit(context -> this.gwtXSRFService.generateSecurityToken(context.callback(token ->
                download(Console.ADMIN_ROOT + '/' + GWT.getModuleName() + "/wiresSnapshot", token.getToken(), format))));
        this.wiregraphModal.hide();
    }

    private static void failed(int status) {
        FailureHandler.showErrorMessage(status == 503 ? MSGS.wireGraphDownloadServiceUnavailable()
                : MSGS.fileDownloadFailure());
    }

    private static native void download(String endpoint, String token, String format) /*-{
        var failure = $entry(function(status) {
            @org.eclipse.kura.web.client.ui.wires.WiregraphDownloadModal::failed(I)(status);
        });
        $wnd.fetch(endpoint, {
            method: "POST",
            credentials: "same-origin",
            redirect: "error",
            cache: "no-store",
            headers: {"Content-Type": "application/x-www-form-urlencoded"},
            body: "xsrfToken=" + encodeURIComponent(token) + "&downloadFormat=" + encodeURIComponent(format)
        }).then(function(response) {
            if (!response.ok) {
                failure(response.status);
                return;
            }
            var disposition = response.headers.get("Content-Disposition") || "";
            var filename = /filename\s*=\s*"?([a-zA-Z0-9_.-]+)"?/i.exec(disposition);
            if (!filename || !/^graph_snapshot_[0-9]+\.(xml|json)$/.test(filename[1])) {
                failure(0);
                return;
            }
            return response.blob().then(function(blob) {
                var url = $wnd.URL.createObjectURL(blob);
                var link = $doc.createElement("a");
                try {
                    link.href = url;
                    link.download = filename[1];
                    $doc.body.appendChild(link);
                    link.click();
                } finally {
                    if (link.parentNode) link.parentNode.removeChild(link);
                    $wnd.setTimeout(function() { $wnd.URL.revokeObjectURL(url); }, 1000);
                }
            });
        })['catch'](function() { failure(0); });
    }-*/;
}
