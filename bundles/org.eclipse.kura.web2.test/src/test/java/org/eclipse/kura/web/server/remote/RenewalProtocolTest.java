/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.function.Consumer;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;
import org.junit.jupiter.api.Test;

class RenewalProtocolTest {
    static final String REQUEST=UUID.randomUUID().toString(),REVISION=UUID.randomUUID().toString(),CENTER=UUID.randomUUID().toString();
    static String hash(char value) { return String.valueOf(value).repeat(64); }
    static GwtRemoteIdentity staged() {
        GwtRemoteIdentity result=new GwtRemoteIdentity();result.set("requestId",REQUEST);result.set("gatewayId","gateway-review");
        result.set("stageState","CERTIFICATES_STAGED");result.set("certificateStageSha256",hash('c'));result.set("clientCertificateSha256",hash('d'));
        result.set("endpoint","https://center.invalid:28444");return result;
    }
    static Map<String,String> status() {
        Map<String,String> value=new HashMap<>();value.put("version","1");value.put("canRenew","true");value.put("recoveryRequired","false");value.put("legacyIdentity","false");
        value.put("remoteEnabled","false");value.put("activeRequests","0");value.put("revision",REVISION);value.put("currentReceiptSha256",hash('a'));
        value.put("currentRequestId",UUID.randomUUID().toString());value.put("clientCertificateSha256",hash('b'));value.put("clientCertificateNotAfter","Nov 15 00:00:00 2027 GMT");
        value.put("bindingGeneration","4");value.put("gatewayId","gateway-review");value.put("endpoint","https://center.invalid:28444");return value;
    }
    static JsonObject receipt() {
        JsonObject value=new JsonObject();value.addProperty("schema","yofc.console.gateway-certificate-rotation.v2");value.addProperty("receiptVersion",2);
        value.addProperty("id","gateway-review");value.addProperty("operationId",CENTER);value.addProperty("state","APPLIED");
        value.addProperty("previousCertificateSha256",hash('b'));value.addProperty("certificateSha256",hash('d'));value.addProperty("certificatePemSha256",hash('f'));
        value.addProperty("previousBindingGeneration",4);value.addProperty("bindingGeneration",5);value.addProperty("revision",9);
        value.addProperty("bundleRequested",false);value.addProperty("identityBundleTokenRecoverable",false);return value;
    }
    static Map<String,String> fields() throws Exception { return RenewalProtocol.review(receipt().toString(),staged(),status(),"session-admin"); }
    static Map<String,String> applied(String operation,Map<String,String> fields) {
        Map<String,String> value=new HashMap<>();value.put("operationId",operation);value.put("state","APPLIED");
        for(String key:List.of("requestId","stageSha256","previousReceiptSha256","centerOperationId","previousCertificateSha256","certificateSha256","previousBindingGeneration","bindingGeneration","operator")) { value.put(key,fields.get(key)); }
        value.put("receiptSha256",hash('e'));value.put("acceptedAtUnixMs","1750000000000");value.put("remoteEnabledAtCommit","false");value.put("actor","uid:501/application:admin");return value;
    }
    @Test void publicReceiptMatchesStagedDerAndActualBindingWithoutExportingKeys() throws Exception {
        Map<String,String> current=status();current.put("privateKey","NEVER_EXPORT");Map<String,String> view=RenewalProtocol.review(receipt().toString(),staged(),current,"session-admin");
        assertEquals(RenewalProtocol.PREPARED,view.keySet());assertEquals(hash('d'),view.get("certificateSha256"));assertEquals("5",view.get("bindingGeneration"));
        assertFalse(view.toString().contains("NEVER_EXPORT"));assertThrows(UnsupportedOperationException.class,()->view.put("operator","browser-user"));
        // The original PEM hash is not the staged chain's DER hash; they identify different public objects.
        assertEquals(hash('f'),receipt().get("certificatePemSha256").getAsString());
    }
    @Test
    void appliedCenterReceiptAcceptsTheSerializedNullRejectionCode() throws Exception {
        JsonObject applied = receipt();
        applied.add("rejectionCode", JsonNull.INSTANCE);
        assertEquals(fields(), RenewalProtocol.review(applied.toString(), staged(), status(), "session-admin"));
    }

    @Test
    void appliedCenterReceiptAcceptsTheUnwrappedCertificateOperationResponse() throws Exception {
        JsonObject response = receipt();
        response.remove("schema");
        response.add("rejectionCode", JsonNull.INSTANCE);
        assertEquals(fields(), RenewalProtocol.review(response.toString(), staged(), status(), "session-admin"));
    }

    @Test
    void missingOrMismatchedSchemaCannotConcealAMalformedResponse() {
        JsonObject response = receipt();
        response.remove("schema");
        assertThrows(IllegalArgumentException.class,
                () -> RenewalProtocol.review(response.toString(), staged(), status(), "session-admin"));
        response.add("rejectionCode", JsonNull.INSTANCE);
        response.addProperty("schema", "yofc.console.gateway-certificate-rotation.v1");
        assertThrows(IllegalArgumentException.class,
                () -> RenewalProtocol.review(response.toString(), staged(), status(), "session-admin"));
        response.add("schema", JsonNull.INSTANCE);
        assertThrows(IllegalArgumentException.class,
                () -> RenewalProtocol.review(response.toString(), staged(), status(), "session-admin"));
    }

    @Test
    void appliedCenterReceiptRejectsNonNullRejectionCodeOrOtherFields() {
        for (Consumer<JsonObject> contradict : List.<Consumer<JsonObject>>of(
                value -> value.addProperty("rejectionCode", "CONFLICT"),
                value -> value.addProperty("rejectionCode", ""),
                value -> value.addProperty("rejectionCode", false),
                value -> value.addProperty("rejectionCode", 0),
                value -> value.add("otherField", JsonNull.INSTANCE))) {
            JsonObject applied = receipt();
            applied.add("rejectionCode", JsonNull.INSTANCE);
            contradict.accept(applied);
            assertThrows(IllegalArgumentException.class,
                    () -> RenewalProtocol.review(applied.toString(), staged(), status(), "session-admin"));
        }
    }

    @Test void duplicateKeysPrivateFieldsAndNonCanonicalNumbersAreRejected() {
        String original=receipt().toString();
        for(String raw:List.of(original.replace("\"state\":\"APPLIED\"","\"state\":\"REJECTED\",\"state\":\"APPLIED\""),
                original.substring(0,original.length()-1)+",\"privateKey\":\"PRIVATE KEY\"}",
                original.replace("\"bindingGeneration\":5","\"bindingGeneration\":5.0"),original.replace("\"bindingGeneration\":5","\"bindingGeneration\":5e0"),
                original.replace("\"bindingGeneration\":5","\"bindingGeneration\":\"5\""),original.replace("\"bindingGeneration\":5","\"bindingGeneration\":9223372036854775808"),
                original+"{}"," ".repeat(8193),"{schema:'non-json'}")) {
            assertThrows(Exception.class,()->RenewalProtocol.review(raw,staged(),status(),"admin"));
        }
    }
    @Test void wrongGatewayFingerprintGenerationAndLegacyReceiptsCannotConfirmRenewal() {
        for(Consumer<JsonObject> change:List.<Consumer<JsonObject>>of(value->value.addProperty("id","other-gateway"),
                value->value.addProperty("certificateSha256",hash('a')),value->value.addProperty("previousCertificateSha256",hash('e')),
                value->value.addProperty("previousBindingGeneration",3),value->value.addProperty("bindingGeneration",7),
                value->value.addProperty("receiptVersion",1),value->value.addProperty("state","UNKNOWN"),
                value->value.addProperty("bundleRequested",true),value->value.addProperty("identityBundleTokenRecoverable",true))) {
            JsonObject value=receipt();change.accept(value);assertThrows(Exception.class,()->RenewalProtocol.review(value.toString(),staged(),status(),"admin"));
        }
        GwtRemoteIdentity staged=staged();staged.set("endpoint","https://other.invalid");assertThrows(Exception.class,()->RenewalProtocol.review(receipt().toString(),staged,status(),"admin"));
    }
    @Test void enabledBusyLegacyOrFaultedBindingsCannotBecomeEligible() {
        for(String key:List.of("remoteEnabled","legacyIdentity","recoveryRequired")) {
            Map<String,String> current=status();current.put(key,"true");assertThrows(Exception.class,()->RenewalProtocol.eligibility(current));
        }
        Map<String,String> busy=status();busy.put("activeRequests","1");assertThrows(Exception.class,()->RenewalProtocol.eligibility(busy));
        Map<String,String> partial=status();partial.remove("currentReceiptSha256");assertThrows(Exception.class,()->RenewalProtocol.eligibility(partial));
    }
    @Test void appliedEvidenceAndKnownAdmissionRejectionStayDistinct() throws Exception {
        Map<String,String> fields=fields();String operation=UUID.randomUUID().toString();Map<String,String> value=applied(operation,fields);
        assertEquals("AGENT_ORIGINAL",RenewalProtocol.agent(value,operation,fields).get("resultSource"));
        value.put("remoteEnabledAtCommit","true");assertThrows(Exception.class,()->RenewalProtocol.agent(value,operation,fields));
        value.put("state","REJECTED");value.put("rejectionCode","CONFLICT");value.put("rejectionSource","ADMISSION");
        for(String key:List.of("bindingGeneration","receiptSha256","acceptedAtUnixMs","remoteEnabledAtCommit")) { value.remove(key); }
        assertFalse(RenewalProtocol.agent(value,operation,fields).containsKey("remoteEnabledAtCommit"));
    }
}
