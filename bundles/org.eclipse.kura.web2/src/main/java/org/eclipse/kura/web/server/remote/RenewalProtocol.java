/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.remote;

import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;

/** Strict public data at the GWT boundary. A receipt is operator confirmation, not a signature. */
public final class RenewalProtocol {
    private RenewalProtocol() { }
    static final Set<String> PREPARED=Set.of("requestId","stageSha256","revision","previousReceiptSha256","centerOperationId",
            "previousCertificateSha256","certificateSha256","previousBindingGeneration","bindingGeneration","gatewayId","endpoint","operator");
    public static Map<String,String> eligibility(Map<String,String> values) {
        Map<String,String> result=new HashMap<>();
        if(!"1".equals(values.get("version"))) { throw invalid(); }result.put("version","1");
        for(String key:Set.of("canRenew","recoveryRequired","legacyIdentity","remoteEnabled")) { bool(values,key);result.put(key,values.get(key)); }
        long active=integer(values.get("activeRequests"),0,16);result.put("activeRequests",Long.toString(active));
        id(values.get("revision"));result.put("revision",values.get("revision"));int count=0;
        for(String key:Set.of("currentReceiptSha256","currentRequestId","clientCertificateSha256","clientCertificateNotAfter","bindingGeneration","gatewayId","endpoint")) {
            if(values.containsKey(key)) { text(values.get(key),512);result.put(key,values.get(key));count++; }
        }
        if(count!=0 && count!=7) { throw invalid(); }
        if(count==7) {
            hash(result.get("currentReceiptSha256"));id(result.get("currentRequestId"));hash(result.get("clientCertificateSha256"));
            integer(result.get("bindingGeneration"),1,Long.MAX_VALUE);binding(result.get("endpoint"),result.get("gatewayId"));
        }
        if(bool(result,"canRenew") && (count!=7 || bool(result,"recoveryRequired") || bool(result,"legacyIdentity") || bool(result,"remoteEnabled") || active!=0)) { throw invalid(); }
        return Map.copyOf(result);
    }
    public static Map<String,String> review(String raw,GwtRemoteIdentity staged,Map<String,String> status,String operator) throws Exception {
        Map<String,String> current=eligibility(status);text(operator,128);
        if(!bool(current,"canRenew") || !"CERTIFICATES_STAGED".equals(staged.getStageState())) { throw new java.io.IOException("CONFLICT"); }
        JsonObject receipt=strict(raw,8192);
        Set<String> keys=Set.of("receiptVersion","id","operationId","state","previousCertificateSha256","certificateSha256","certificatePemSha256",
                "previousBindingGeneration","bindingGeneration","revision","bundleRequested","identityBundleTokenRecoverable");
        Set<String> actualKeys = new HashSet<>(receipt.keySet());
        boolean tagged = actualKeys.remove("schema");
        actualKeys.remove("rejectionCode");
        JsonElement rejectionCode = receipt.get("rejectionCode");
        // The certificate-operation API emits a nullable rejectionCode but does not wrap the body in a schema.
        if (!actualKeys.equals(keys) || (rejectionCode != null && !rejectionCode.isJsonNull())
                || (tagged ? !"yofc.console.gateway-certificate-rotation.v2".equals(string(receipt,"schema")) : rejectionCode == null)
                || numeric(receipt,"receiptVersion",2,2)!=2 || !"APPLIED".equals(string(receipt,"state"))
                || booleanField(receipt,"bundleRequested") || booleanField(receipt,"identityBundleTokenRecoverable")) { throw invalid(); }
        String center=string(receipt,"operationId"),previous=string(receipt,"previousCertificateSha256"),next=string(receipt,"certificateSha256");
        id(center);hash(previous);hash(next);hash(string(receipt,"certificatePemSha256"));numeric(receipt,"revision",1,Long.MAX_VALUE);
        long before=numeric(receipt,"previousBindingGeneration",1,Long.MAX_VALUE-1),after=numeric(receipt,"bindingGeneration",2,Long.MAX_VALUE);
        if(after!=before+1 || previous.equals(next) || !string(receipt,"id").equals(current.get("gatewayId"))
                || !staged.getGatewayId().equals(current.get("gatewayId")) || !staged.getEndpoint().equals(current.get("endpoint"))
                || !previous.equals(current.get("clientCertificateSha256")) || !next.equals(staged.getClientCertificateSha256())
                || before!=integer(current.get("bindingGeneration"),1,Long.MAX_VALUE)) { throw new java.io.IOException("CONFLICT"); }
        Map<String,String> result=new HashMap<>();result.put("requestId",staged.getRequestId());result.put("stageSha256",staged.getCertificateStageSha256());
        result.put("revision",current.get("revision"));result.put("previousReceiptSha256",current.get("currentReceiptSha256"));result.put("centerOperationId",center);
        result.put("previousCertificateSha256",previous);result.put("certificateSha256",next);result.put("previousBindingGeneration",Long.toString(before));
        result.put("bindingGeneration",Long.toString(after));result.put("gatewayId",current.get("gatewayId"));result.put("endpoint",current.get("endpoint"));result.put("operator",operator);
        return prepared(result);
    }
    static Map<String,String> prepared(Map<String,String> value) {
        if(!value.keySet().equals(PREPARED)) { throw invalid(); }
        for(String key:Set.of("requestId","revision","centerOperationId")) { id(value.get(key)); }
        for(String key:Set.of("stageSha256","previousReceiptSha256","previousCertificateSha256","certificateSha256")) { hash(value.get(key)); }
        text(value.get("operator"),128);binding(value.get("endpoint"),value.get("gatewayId"));
        long before=integer(value.get("previousBindingGeneration"),1,Long.MAX_VALUE-1),after=integer(value.get("bindingGeneration"),2,Long.MAX_VALUE);
        if(after!=before+1 || value.get("previousCertificateSha256").equals(value.get("certificateSha256"))) { throw invalid(); }
        return Map.copyOf(value);
    }
    static Map<String,String> agent(Map<String,String> value,String operation,Map<String,String> expected) {
        id(operation);if(!operation.equals(value.get("operationId"))) { throw invalid(); }
        String state=value.get("state");if(!Set.of("UNKNOWN","APPLIED","REJECTED").contains(state)) { throw invalid(); }
        Map<String,String> result=new HashMap<>();result.put("operationId",operation);result.put("state",state);result.put("resultSource","AGENT_ORIGINAL");
        if("UNKNOWN".equals(state)) { return Map.copyOf(result); }
        for(String key:Set.of("previousReceiptSha256","stageSha256","previousCertificateSha256","certificateSha256")) { hash(value.get(key));result.put(key,value.get(key)); }
        for(String key:Set.of("requestId","centerOperationId")) { id(value.get(key));result.put(key,value.get(key)); }
        for(String key:Set.of("operator","actor")) { text(value.get(key),key.equals("actor")?160:128);result.put(key,value.get(key)); }
        result.put("previousBindingGeneration",Long.toString(integer(value.get("previousBindingGeneration"),1,Long.MAX_VALUE)));
        for(String key:Set.of("previousReceiptSha256","requestId","stageSha256","centerOperationId","operator")) {
            if(!expected.get(key).equals(result.get(key))) { throw invalid(); }
        }
        if("APPLIED".equals(state)) {
            for(String key:Set.of("previousCertificateSha256","certificateSha256","previousBindingGeneration","bindingGeneration")) {
                if(!expected.get(key).equals(value.get(key))) { throw invalid(); }result.put(key,value.get(key));
            }
            hash(value.get("receiptSha256"));result.put("receiptSha256",value.get("receiptSha256"));
            result.put("acceptedAtUnixMs",Long.toString(integer(value.get("acceptedAtUnixMs"),1,Long.MAX_VALUE)));
            if(bool(value,"remoteEnabledAtCommit") || value.containsKey("rejectionCode") || value.containsKey("rejectionSource")) { throw invalid(); }
            result.put("remoteEnabledAtCommit","false");
        } else {
            if(!Set.of("INVALID_ARGUMENT","FORBIDDEN","CONFLICT").contains(value.get("rejectionCode"))
                    || value.containsKey("bindingGeneration") || value.containsKey("receiptSha256") || value.containsKey("acceptedAtUnixMs")) { throw invalid(); }
            result.put("rejectionCode",value.get("rejectionCode"));
            if(value.containsKey("rejectionSource")) {
                if(!"ADMISSION".equals(value.get("rejectionSource")) || value.containsKey("remoteEnabledAtCommit")) { throw invalid(); }result.put("rejectionSource","ADMISSION");
            } else { if(bool(value,"remoteEnabledAtCommit")) { throw invalid(); }result.put("remoteEnabledAtCommit","false"); }
        }
        return Map.copyOf(result);
    }
    static JsonObject strict(String raw,int limit) throws Exception {
        if(raw==null || raw.length()>limit || raw.getBytes(StandardCharsets.UTF_8).length>limit) { throw invalid(); }
        try(JsonReader reader=new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);JsonObject value=object(reader,0);
            if(reader.peek()!=JsonToken.END_DOCUMENT) { throw invalid(); }return value;
        }
    }
    private static JsonObject object(JsonReader reader,int depth) throws Exception {
        if(depth>3 || reader.peek()!=JsonToken.BEGIN_OBJECT) { throw invalid(); }reader.beginObject();JsonObject result=new JsonObject();
        while(reader.hasNext()) {
            String name=reader.nextName();if(result.has(name) || name.length()>128) { throw invalid(); }
            switch(reader.peek()) {
                case STRING: result.addProperty(name,reader.nextString());break;
                case NUMBER:
                    String number=reader.nextString();if(!number.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
                    result.addProperty(name,Long.parseLong(number));break;
                case BOOLEAN: result.addProperty(name,reader.nextBoolean());break;
                case NULL: reader.nextNull();result.add(name,JsonNull.INSTANCE);break;
                case BEGIN_OBJECT: result.add(name,object(reader,depth+1));break;
                default: throw invalid();
            }
        }
        reader.endObject();return result;
    }
    static String string(JsonObject value,String key) {
        JsonElement field=value.get(key);if(field==null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) { throw invalid(); }
        return field.getAsString();
    }
    static Map<String,String> strings(JsonObject value) {
        Map<String,String> result=new HashMap<>();for(String key:value.keySet()) { result.put(key,string(value,key)); }return result;
    }
    private static long numeric(JsonObject value,String key,long min,long max) {
        JsonElement field=value.get(key);if(field==null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) { throw invalid(); }
        return integer(field.getAsString(),min,max);
    }
    private static boolean booleanField(JsonObject value,String key) {
        JsonElement field=value.get(key);if(field==null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isBoolean()) { throw invalid(); }return field.getAsBoolean();
    }
    static boolean bool(Map<String,String> value,String key) {
        if(!"true".equals(value.get(key)) && !"false".equals(value.get(key))) { throw invalid(); }return Boolean.parseBoolean(value.get(key));
    }
    static long integer(String value,long min,long max) {
        if(value==null || !value.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }long number=Long.parseLong(value);if(number<min || number>max) { throw invalid(); }return number;
    }
    static void id(String value) { if(value==null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") || UUID.fromString(value).equals(new UUID(0,0))) { throw invalid(); } }
    static void hash(String value) { if(value==null || !value.matches("[0-9a-f]{64}")) { throw invalid(); } }
    static void text(String value,int limit) { if(value==null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length>limit || value.chars().anyMatch(Character::isISOControl)) { throw invalid(); } }
    private static void binding(String endpoint,String gateway) {
        text(endpoint,512);URI uri=URI.create(endpoint);
        if(!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/")) || uri.getPort()==0 || uri.getPort()>65535 || gateway==null || !gateway.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) { throw invalid(); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_ARGUMENT"); }
}
