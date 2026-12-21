/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.*;

public class GatewayKeyHandoffServiceImpl extends KeyAccess implements GatewayKeyHandoffService {
    protected GatewayKeyHandoff call(JsonObject request) throws Exception { return new GatewayKeyHandoffClient().call(request); }
    protected GatewayKeyGeneration callGeneration(JsonObject request) throws Exception { return new GatewayKeyGenerationClient().call(request); }
    protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
        return new GatewayKeySenderNamespace(directory).call(request, action);
    }
    protected GatewayKeyGenerationJournal generationJournal(Path directory) throws Exception {
        return new GatewayKeyGenerationJournal(directory.resolve("gateway-key-generations"));
    }
    protected GatewayKeyHandoffJournal journal(Path directory) throws Exception { return new GatewayKeyHandoffJournal(directory.resolve("gateway-key-handoffs")); }
    protected GatewayKeySenderAdmission senderAdmission(Path directory) {
        return new GatewayKeySenderAdmission(directory);
    }
    protected GatewayKeyWorkflowAdmission admission(Path directory) throws Exception {
        return new GatewayKeyWorkflowAdmission(directory, id -> {
            JsonObject request = GatewayKeyProtocol.request("operation-read"); request.addProperty("operationId",id);
            return withSenderNamespace(directory,request,() -> new GatewayKeyClient().call(request));
        },request -> withSenderNamespace(directory,request,() -> callGeneration(request)),
            request -> withSenderNamespace(directory,request,() -> call(request)),senderAdmission(directory));
    }
    @Override public GatewayKeyGeneration getGenerationSource(String principal) throws KeyException {
        authorize(principal); return readGeneration(GatewayKeyProtocol.request("core-validation-info"));
    }
    @Override public GatewayKeyGeneration prepareGeneration(String principal, String id, String key, String ring,
            String passphrase) throws KeyException {
        authorize(principal); String user = principal; JsonObject request = GatewayKeyProtocol.request("generation-prepare");
        request.addProperty("operationId", id); request.addProperty("passphrase", passphrase);
        JsonObject source = new JsonObject(); source.addProperty("keySha256", key); source.addProperty("ringSha256", ring);
        request.add("expectedSource", source); validateGeneration(request); return submitGeneration(request, id, user);
    }
    @Override public GatewayKeyGeneration verifyGenerationBackup(String principal, String id, String preparation,
            String ring, String encryptedBackup, String passphrase) throws KeyException {
        authorize(principal); String user = principal; JsonObject request = GatewayKeyProtocol.request("generation-backup-verify");
        request.addProperty("operationId", id); request.addProperty("preparationId", preparation);
        request.addProperty("expectedRingSha256", ring); request.addProperty("passphrase", passphrase);
        try { request.add("backup", GatewayKeyGenerationProtocol.backup(encryptedBackup)); }
        catch (Exception failure) { request.remove("passphrase"); throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
        validateGeneration(request); return submitGeneration(request, id, user);
    }
    @Override public GatewayKeyGeneration getGenerationOperation(String principal, String id) throws KeyException {
        authorize(principal); id(id); String user = principal;
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,user);
              return receipt==null?generationJournal(directory).original(id,user,
                      request -> withSenderNamespace(directory,request,() -> callGeneration(request))):receipt.generationResult();
        }
        catch (Exception failure) { return generationUnknown(id, "operation-read"); }
    }
    @Override public List<GatewayKeyGeneration> listGenerationOperations(String principal) throws KeyException {
        authorize(principal); String user = principal;
        try {
            Path directory=dataDirectory(); List<GatewayKeyGeneration> rows=new java.util.ArrayList<>(generationJournal(directory).list(user));
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.GENERATION,user)) {
                GatewayKeyGeneration value=receipt.generationResult();rows.removeIf(row->java.util.Objects.equals(row.operationId,value.operationId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
    @Override public GatewayKeyGeneration getPublicationPlan(String principal, String preparation, String verification,
            String ring) throws KeyException {
        authorize(principal); id(preparation); id(verification); String user = principal;
        if (!GatewayKeyInputs.digest(ring) || preparation.equals(verification)) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
          try { Path directory=dataDirectory(); return generationJournal(directory).plan(preparation, verification, ring, user,
                  request -> withSenderNamespace(directory,request,() -> callGeneration(request))); }
        catch (Exception failure) { return generationUnknown(null, "generation-publication-plan"); }
    }
    private GatewayKeyGeneration submitGeneration(JsonObject request, String id, String user) {
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,request,user,
                      () -> generationJournal(directory).submit(request,user, value -> withSenderNamespace(directory, value, () -> callGeneration(value))));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.generationResult(); }
        catch (Exception failure) { return generationUnknown(id, request.get("action").getAsString()); }
        finally { request.remove("passphrase"); request.remove("backup"); }
    }
    private GatewayKeyGeneration readGeneration(JsonObject request) {
        try { return callGeneration(request); }
        catch (Exception failure) { return generationUnknown(null, request.get("action").getAsString()); }
    }
    private static void validateGeneration(JsonObject request) throws KeyException {
        try { GatewayKeyGenerationProtocol.validate(request); }
        catch (Exception failure) { request.remove("passphrase"); request.remove("backup"); throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
    }
    private static GatewayKeyGeneration generationUnknown(String id, String action) {
        GatewayKeyGeneration result = new GatewayKeyGeneration(); result.operationId = id; result.action = action;
        result.state = id == null ? "UNAVAILABLE" : "UNKNOWN"; result.resultSource = "SENDER_INTENT"; result.error = "UNAVAILABLE"; return result;
    }

    @Override public GatewayKeyHandoff createHandoff(String principal, GatewayKeyHandoffRequest input) throws KeyException {
        authorize(principal); String user = principal; JsonObject request;
        try { request = GatewayKeyHandoffProtocol.create(input, user); }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
        final JsonObject bound = request;
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.HANDOFF,input.handoffId,bound,user,
                      () -> journal(directory).submit(bound, value -> withSenderNamespace(directory, value, () -> call(value))));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.handoffResult(); }
        catch (Exception failure) { return unknown(input.handoffId); }
    }
    @Override public GatewayKeyHandoff getHandoff(String principal, String id) throws KeyException {
        authorize(principal); id(id);
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id,null);
              return receipt==null?journal(directory).original(id,request -> withSenderNamespace(directory,request,() -> call(request))):receipt.handoffResult();
        }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public GatewayKeyHandoff getHandoffToken(String principal, String id) throws KeyException {
        authorize(principal); id(id); String user = principal;
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id,user);
              return receipt==null?journal(directory).token(id,user,request -> withSenderNamespace(directory,request,() -> call(request))):receipt.handoffResult();
        }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public List<GatewayKeyHandoff> listHandoffs(String principal) throws KeyException {
        authorize(principal);
        try {
            Path directory=dataDirectory(); List<GatewayKeyHandoff> rows=new java.util.ArrayList<>(journal(directory).list());
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.HANDOFF,null)) {
                GatewayKeyHandoff value=receipt.handoffResult();rows.removeIf(row->java.util.Objects.equals(row.handoffId,value.handoffId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
    private static void id(String value) throws KeyException {
        if (!GatewayKeyInputs.id(value)) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
    }
    private static GatewayKeyHandoff unknown(String id) {
        GatewayKeyHandoff result = new GatewayKeyHandoff(); result.handoffId = id;
        result.state = "UNKNOWN"; result.scope = "ORIGINAL_AUTHORIZATION_ONLY"; result.resultSource = "SENDER_INTENT";
        result.error = "UNAVAILABLE"; return result;
    }
}
