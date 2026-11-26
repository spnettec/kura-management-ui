/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;

import com.google.gwt.dom.client.Element;
import com.google.gwt.user.client.ui.FileUpload;

/** Local public-file operations only. Cryptographic certificate validation remains on the server. */
public final class PublicPemFiles {
    public interface Result {
        void loaded(String text);
        void failed();
    }

    private PublicPemFiles() { }

    public static boolean isPublicCsr(String text) {
        return isPem(text, "CERTIFICATE REQUEST", 16384, false);
    }

    public static boolean isCertificateDraft(String text) {
        return isPem(text, "CERTIFICATE", 65536, true);
    }

    // A bounded, linear format check. No private keys, other PEM blocks or non-ASCII data enter the draft.
    private static boolean isPem(String text, String kind, int maximum, boolean chain) {
        if (text == null || text.isEmpty() || text.length() > maximum) { return false; }
        String begin = "-----BEGIN " + kind + "-----", end = "-----END " + kind + "-----";
        int position = 0, blocks = 0;
        while (position < text.length()) {
            while (position < text.length() && whitespace(text.charAt(position))) { position++; }
            if (position == text.length()) { break; }
            if (!text.startsWith(begin, position) || (!chain && blocks != 0)) { return false; }
            position += begin.length();
            int finish = text.indexOf(end, position), count = 0, padding = 0;
            if (finish < 0) { return false; }
            while (position < finish) {
                char c = text.charAt(position++);
                if (whitespace(c)) { continue; }
                if (c == '=') { if (++padding > 2) { return false; } }
                else if (padding != 0 || !(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'
                        || c >= '0' && c <= '9' || c == '+' || c == '/')) { return false; }
                count++;
            }
            if (count < 4 || count % 4 != 0) { return false; }
            position = finish + end.length();
            blocks++;
        }
        return blocks > 0;
    }

    private static boolean whitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    public static void readCertificate(FileUpload input, Result result) {
        read(input.getElement(), new Result() {
            @Override public void loaded(String text) {
                if (isCertificateDraft(text)) { result.loaded(text); }
                else { result.failed(); }
            }
            @Override public void failed() { result.failed(); }
        });
    }

    private static native void read(Element input, Result result) /*-{
        var finished = false;
        function fail() {
            if (!finished) {
                finished = true;
                result.@org.eclipse.kura.web.client.util.PublicPemFiles$Result::failed()();
            }
        }
        try {
            var file = input.files && input.files.length === 1 ? input.files[0] : null;
            input.value = '';
            if (!file || file.size < 1 || file.size > 65536 || !$wnd.FileReader) { fail(); return; }
            var reader = new $wnd.FileReader();
            reader.onerror = reader.onabort = $entry(fail);
            reader.onload = $entry(function() {
                if (finished) { return; }
                if (typeof reader.result !== 'string') { fail(); return; }
                finished = true;
                result.@org.eclipse.kura.web.client.util.PublicPemFiles$Result::loaded(Ljava/lang/String;)(reader.result);
            });
            reader.readAsText(file, 'UTF-8');
        } catch (error) { fail(); }
    }-*/;

    public static boolean downloadCsr(String text, String requestId) {
        return isPublicCsr(text) && requestId != null
                && requestId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && download(text, "kura-agent-" + requestId + ".csr");
    }

    private static native boolean download(String text, String filename) /*-{
        var url = null, link = null;
        try {
            if (!$wnd.Blob || !$wnd.URL || !$wnd.URL.createObjectURL) { return false; }
            url = $wnd.URL.createObjectURL(new $wnd.Blob([text], {type: 'application/pkcs10'}));
            link = $doc.createElement('a');
            if (!('download' in link)) { return false; }
            link.href = url; link.download = filename; link.style.display = 'none';
            $doc.body.appendChild(link); link.click();
            return true;
        } catch (error) { return false; }
        finally {
            if (link && link.parentNode) { link.parentNode.removeChild(link); }
            if (url) {
                var savedUrl = url;
                $wnd.setTimeout(function() { $wnd.URL.revokeObjectURL(savedUrl); }, 1000);
            }
        }
    }-*/;
}
