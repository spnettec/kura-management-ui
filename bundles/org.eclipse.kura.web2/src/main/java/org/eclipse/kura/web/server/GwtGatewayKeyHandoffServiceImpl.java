/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import com.google.gson.JsonObject;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyGenerationClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyGenerationJournal;
import org.eclipse.kura.web.server.keybackup.GatewayKeyGenerationProtocol;
import org.eclipse.kura.web.server.keybackup.GatewayKeyProtocol;
import org.eclipse.kura.web.server.keybackup.GatewayKeyWorkflowAdmission;
import org.eclipse.kura.web.server.keybackup.GatewayKeyClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffJournal;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffProtocol;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.session.Attributes;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Human ADMIN/XSRF boundary. Root still independently verifies the actual Core peer PID. */
public class GwtGatewayKeyHandoffServiceImpl extends OsgiRemoteServiceServlet implements GwtGatewayKeyHandoffService {
    private static final long serialVersionUID = 1L;
    protected void requireAdmin() {
        requirePermissions(getThreadLocalRequest(), RequiredPermissions.Mode.ALL, new String[] {KuraPermission.ADMIN});
    }
    private void authorize(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token); requireAdmin();
        if (!isSecureChannel()) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
    }
    protected boolean isSecureChannel() { return getThreadLocalRequest() != null && getThreadLocalRequest().isSecure(); }
    protected GwtGatewayKeyHandoff call(JsonObject request) throws Exception { return new GatewayKeyHandoffClient().call(request); }
    protected GwtGatewayKeyGeneration callGeneration(JsonObject request) throws Exception { return new GatewayKeyGenerationClient().call(request); }
    protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
        return new org.eclipse.kura.web.server.keybackup.GatewayKeySenderNamespace(directory).call(request, action);
    }
    protected GatewayKeyGenerationJournal generationJournal(Path directory) throws Exception {
        return new GatewayKeyGenerationJournal(directory.resolve("gateway-key-generations"));
    }
    protected Path dataDirectory() throws Exception {
        String directory = ServiceLocator.getInstance().getService(SystemService.class).getKuraDataDirectory();
        if (directory == null || !Path.of(directory).isAbsolute()) { throw new IllegalStateException(); }
        return Path.of(directory).toRealPath();
    }
    protected GatewayKeyHandoffJournal journal(Path directory) throws Exception { return new GatewayKeyHandoffJournal(directory.resolve("gateway-key-handoffs")); }
    protected org.eclipse.kura.web.server.keybackup.GatewayKeySenderAdmission senderAdmission(Path directory) {
        return new org.eclipse.kura.web.server.keybackup.GatewayKeySenderAdmission(directory);
    }
    protected GatewayKeyWorkflowAdmission admission(Path directory) throws Exception {
        return new GatewayKeyWorkflowAdmission(directory, id -> {
            JsonObject request = GatewayKeyProtocol.request("operation-read"); request.addProperty("operationId",id);
            return withSenderNamespace(directory,request,() -> new GatewayKeyClient().call(request));
        },request -> withSenderNamespace(directory,request,() -> callGeneration(request)),
            request -> withSenderNamespace(directory,request,() -> call(request)),senderAdmission(directory));
    }
    protected String operator() throws GwtKuraException {
        var request = getThreadLocalRequest(); var session = request == null ? null : request.getSession(false);
        Object value = session == null ? null : session.getAttribute(Attributes.AUTORIZED_USER.getValue());
        if (!(value instanceof String)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        String user = (String) value;
        if (user.isBlank() || user.getBytes(StandardCharsets.UTF_8).length > 128 || user.chars().anyMatch(Character::isISOControl)) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        return user;
    }

    @Override public GwtGatewayKeyGeneration getGenerationSource(GwtXSRFToken token) throws GwtKuraException {
        authorize(token); return readGeneration(GatewayKeyProtocol.request("core-validation-info"));
    }
    @Override public GwtGatewayKeyGeneration prepareGeneration(GwtXSRFToken token, String id, String key, String ring,
            String passphrase) throws GwtKuraException {
        authorize(token); String user = operator(); JsonObject request = GatewayKeyProtocol.request("generation-prepare");
        request.addProperty("operationId", id); request.addProperty("passphrase", passphrase);
        JsonObject source = new JsonObject(); source.addProperty("keySha256", key); source.addProperty("ringSha256", ring);
        request.add("expectedSource", source); validateGeneration(request); return submitGeneration(request, id, user);
    }
    @Override public GwtGatewayKeyGeneration verifyGenerationBackup(GwtXSRFToken token, String id, String preparation,
            String ring, String encryptedBackup, String passphrase) throws GwtKuraException {
        authorize(token); String user = operator(); JsonObject request = GatewayKeyProtocol.request("generation-backup-verify");
        request.addProperty("operationId", id); request.addProperty("preparationId", preparation);
        request.addProperty("expectedRingSha256", ring); request.addProperty("passphrase", passphrase);
        try { request.add("backup", GatewayKeyGenerationProtocol.backup(encryptedBackup)); }
        catch (Exception failure) { request.remove("passphrase"); throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        validateGeneration(request); return submitGeneration(request, id, user);
    }
    @Override public GwtGatewayKeyGeneration getGenerationOperation(GwtXSRFToken token, String id) throws GwtKuraException {
        authorize(token); id(id); String user = operator();
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,user);
              return receipt==null?generationJournal(directory).original(id,user,
                      request -> withSenderNamespace(directory,request,() -> callGeneration(request))):receipt.generationResult();
        }
        catch (Exception failure) { return generationUnknown(id, "operation-read"); }
    }
    @Override public List<GwtGatewayKeyGeneration> listGenerationOperations(GwtXSRFToken token) throws GwtKuraException {
        authorize(token); String user = operator();
        try {
            Path directory=dataDirectory(); List<GwtGatewayKeyGeneration> rows=new java.util.ArrayList<>(generationJournal(directory).list(user));
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.GENERATION,user)) {
                GwtGatewayKeyGeneration value=receipt.generationResult();rows.removeIf(row->java.util.Objects.equals(row.operationId,value.operationId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    @Override public GwtGatewayKeyGeneration getPublicationPlan(GwtXSRFToken token, String preparation, String verification,
            String ring) throws GwtKuraException {
        authorize(token); id(preparation); id(verification); String user = operator();
        if (!GatewayKeyInputs.digest(ring) || preparation.equals(verification)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
          try { Path directory=dataDirectory(); return generationJournal(directory).plan(preparation, verification, ring, user,
                  request -> withSenderNamespace(directory,request,() -> callGeneration(request))); }
        catch (Exception failure) { return generationUnknown(null, "generation-publication-plan"); }
    }
    private GwtGatewayKeyGeneration submitGeneration(JsonObject request, String id, String user) {
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.GENERATION,id,request,user,
                      () -> generationJournal(directory).submit(request,user, value -> withSenderNamespace(directory, value, () -> callGeneration(value))));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.generationResult(); }
        catch (Exception failure) { return generationUnknown(id, request.get("action").getAsString()); }
        finally { request.remove("passphrase"); request.remove("backup"); }
    }
    private GwtGatewayKeyGeneration readGeneration(JsonObject request) {
        try { return callGeneration(request); }
        catch (Exception failure) { return generationUnknown(null, request.get("action").getAsString()); }
    }
    private static void validateGeneration(JsonObject request) throws GwtKuraException {
        try { GatewayKeyGenerationProtocol.validate(request); }
        catch (Exception failure) { request.remove("passphrase"); request.remove("backup"); throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
    private static GwtGatewayKeyGeneration generationUnknown(String id, String action) {
        GwtGatewayKeyGeneration result = new GwtGatewayKeyGeneration(); result.operationId = id; result.action = action;
        result.state = id == null ? "UNAVAILABLE" : "UNKNOWN"; result.resultSource = "SENDER_INTENT"; result.error = "UNAVAILABLE"; return result;
    }

    @Override public GwtGatewayKeyHandoff createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest input) throws GwtKuraException {
        authorize(token); String user = operator(); JsonObject request;
        try { request = GatewayKeyHandoffProtocol.create(input, user); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        final JsonObject bound = request;
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.HANDOFF,input.handoffId,bound,user,
                      () -> journal(directory).submit(bound, value -> withSenderNamespace(directory, value, () -> call(value))));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.handoffResult(); }
        catch (Exception failure) { return unknown(input.handoffId); }
    }
    @Override public GwtGatewayKeyHandoff getHandoff(GwtXSRFToken token, String id) throws GwtKuraException {
        authorize(token); id(id);
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id,null);
              return receipt==null?journal(directory).original(id,request -> withSenderNamespace(directory,request,() -> call(request))):receipt.handoffResult();
        }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public GwtGatewayKeyHandoff getHandoffToken(GwtXSRFToken token, String id) throws GwtKuraException {
        authorize(token); id(id); String user = operator();
        try {
            Path directory=dataDirectory(); GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.HANDOFF,id,user);
              return receipt==null?journal(directory).token(id,user,request -> withSenderNamespace(directory,request,() -> call(request))):receipt.handoffResult();
        }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public List<GwtGatewayKeyHandoff> listHandoffs(GwtXSRFToken token) throws GwtKuraException {
        authorize(token);
        try {
            Path directory=dataDirectory(); List<GwtGatewayKeyHandoff> rows=new java.util.ArrayList<>(journal(directory).list());
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.HANDOFF,null)) {
                GwtGatewayKeyHandoff value=receipt.handoffResult();rows.removeIf(row->java.util.Objects.equals(row.handoffId,value.handoffId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    private static void id(String value) throws GwtKuraException {
        if (!GatewayKeyInputs.id(value)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
    private static GwtGatewayKeyHandoff unknown(String id) {
        GwtGatewayKeyHandoff result = new GwtGatewayKeyHandoff(); result.handoffId = id;
        result.state = "UNKNOWN"; result.scope = "ORIGINAL_AUTHORIZATION_ONLY"; result.resultSource = "SENDER_INTENT";
        result.error = "UNAVAILABLE"; return result;
    }
}
