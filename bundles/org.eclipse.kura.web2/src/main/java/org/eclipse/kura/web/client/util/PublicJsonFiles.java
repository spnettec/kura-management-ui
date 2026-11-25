/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;

import com.google.gwt.dom.client.Element;
import com.google.gwt.json.client.*;
import com.google.gwt.user.client.ui.FileUpload;

/** Bounded public JSON draft. The server performs the authoritative schema check. */
public final class PublicJsonFiles {
    public interface Result { void loaded(String text);void failed(); }
    private PublicJsonFiles() { }
    public static void read(FileUpload input,Result result) {
        read(input.getElement(),new Result(){
            @Override public void loaded(String text){if(isPublicReceiptDraft(text)){result.loaded(text);}else{result.failed();}}
            @Override public void failed(){result.failed();}
        });
    }
    /** Format guard only; binding, signatures, integers and ownership are checked on the server. */
    public static boolean isPublicReceiptDraft(String text) {
        if(text==null || text.length()>8192 || text.contains("PRIVATE KEY") || text.contains("-----BEGIN")){return false;}
        try {
            JSONObject value = JSONParser.parseStrict(text).isObject();
            if (value == null) {
                return false;
            }
            JSONValue schema = value.get("schema");
            JSONValue rejectionCode = value.get("rejectionCode");
            if (value.size() != 12 + (schema == null ? 0 : 1) + (rejectionCode == null ? 0 : 1)
                    || (rejectionCode != null && rejectionCode.isNull() == null)
                    || (schema == null ? rejectionCode == null
                            : !"yofc.console.gateway-certificate-rotation.v2".equals(string(value, "schema")))) {
                return false;
            }
            if(!"APPLIED".equals(string(value,"state"))
                    || !string(value,"id").matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
                    || !string(value,"operationId").matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")){return false;}
            for(String key:new String[]{"previousCertificateSha256","certificateSha256","certificatePemSha256"}){if(!string(value,key).matches("[0-9a-f]{64}")){return false;}}
            for(String key:new String[]{"receiptVersion","previousBindingGeneration","bindingGeneration","revision"}){
                JSONNumber number=value.get(key)==null?null:value.get(key).isNumber();if(number==null || number.doubleValue()<1 || Double.isInfinite(number.doubleValue()) || Double.isNaN(number.doubleValue())){return false;}
                if(key.equals("receiptVersion") && number.doubleValue()!=2){return false;}
            }
            for(String key:new String[]{"bundleRequested","identityBundleTokenRecoverable"}){
                JSONBoolean flag=value.get(key)==null?null:value.get(key).isBoolean();if(flag==null||flag.booleanValue()){return false;}
            }
            return true;
        }catch(Exception failure){return false;}
    }
    private static String string(JSONObject value,String key){JSONValue field=value.get(key);if(field==null||field.isString()==null){throw new IllegalArgumentException();}return field.isString().stringValue();}
    private static native void read(Element input,Result result) /*-{
        var done=false;
        function fail(){if(!done){done=true;result.@org.eclipse.kura.web.client.util.PublicJsonFiles$Result::failed()();}}
        try {
            var file=input.files&&input.files.length===1?input.files[0]:null;input.value='';
            if(!file||file.size<1||file.size>8192||!$wnd.FileReader){fail();return;}
            var reader=new $wnd.FileReader();reader.onerror=reader.onabort=$entry(fail);
            reader.onload=$entry(function(){if(done){return;}if(typeof reader.result!=='string'){fail();return;}done=true;
                result.@org.eclipse.kura.web.client.util.PublicJsonFiles$Result::loaded(Ljava/lang/String;)(reader.result);});
            reader.readAsText(file,'UTF-8');
        }catch(error){fail();}
    }-*/;
}
