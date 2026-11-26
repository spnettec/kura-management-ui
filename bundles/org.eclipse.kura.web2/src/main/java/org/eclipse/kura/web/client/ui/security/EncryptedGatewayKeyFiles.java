/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.security;

import com.google.gwt.user.client.ui.FileUpload;

/** Browser files contain encrypted JSON only; passwords never enter URLs or downloads. */
final class EncryptedGatewayKeyFiles {
    interface Callback { void loaded(String raw); void failed(); }
    private EncryptedGatewayKeyFiles() { }
    static void read(FileUpload upload, Callback callback) { read(upload.getElement(), callback); }
    private static native void read(com.google.gwt.dom.client.Element input, Callback callback) /*-{
        var file = input.files && input.files[0];
        if (!file || file.size < 1 || file.size > 49152 || !$wnd.FileReader) {
            callback.@org.eclipse.kura.web.client.ui.security.EncryptedGatewayKeyFiles.Callback::failed()(); return;
        }
        var reader = new $wnd.FileReader();
        reader.onerror = $entry(function() { callback.@org.eclipse.kura.web.client.ui.security.EncryptedGatewayKeyFiles.Callback::failed()(); });
        reader.onload = $entry(function() {
            var value = reader.result;
            if (typeof value !== 'string' || value.length > 49152) {
                callback.@org.eclipse.kura.web.client.ui.security.EncryptedGatewayKeyFiles.Callback::failed()(); return;
            }
            callback.@org.eclipse.kura.web.client.ui.security.EncryptedGatewayKeyFiles.Callback::loaded(Ljava/lang/String;)(value);
        });
        reader.readAsText(file, 'UTF-8');
    }-*/;
    static native boolean download(String raw, String id) /*-{
        try {
            var blob = new $wnd.Blob([raw], {type: 'application/json;charset=utf-8'});
            var url = $wnd.URL.createObjectURL(blob), link = $doc.createElement('a');
            link.href = url; link.download = 'kura-master-key-' + id + '.json';
            $doc.body.appendChild(link); link.click(); link.remove();
            $wnd.setTimeout(function() { $wnd.URL.revokeObjectURL(url); }, 1000); return true;
        } catch (error) { return false; }
    }-*/;
}
