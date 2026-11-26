/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import com.google.gson.JsonObject;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.keybackup.GatewayKeyClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyJournal;
import org.eclipse.kura.web.server.keybackup.GatewayKeyWorkflowAdmission;
import org.eclipse.kura.web.server.keybackup.GatewayKeyGenerationClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyProtocol;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.session.Attributes;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Admin-only local key operations. No agent, center, current-key inference, or retry dependency. */
public class GwtGatewayKeyServiceImpl extends OsgiRemoteServiceServlet implements GwtGatewayKeyService {
    private static final long serialVersionUID = 1L;

    protected void requireAdmin() {
        requirePermissions(getThreadLocalRequest(), RequiredPermissions.Mode.ALL, new String[] {KuraPermission.ADMIN});
    }
    private void authorize(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token); requireAdmin();
        if (!isSecureChannel()) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
    }
    protected boolean isSecureChannel() { return getThreadLocalRequest() != null && getThreadLocalRequest().isSecure(); }
    protected GwtGatewayKeyResult call(JsonObject request) throws Exception { return new GatewayKeyClient().call(request); }
    protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
        return new org.eclipse.kura.web.server.keybackup.GatewayKeySenderNamespace(directory).call(request, action);
    }
    protected Path dataDirectory() throws Exception {
        String directory = ServiceLocator.getInstance().getService(SystemService.class).getKuraDataDirectory();
        if (directory == null || !Path.of(directory).isAbsolute()) { throw new IllegalStateException(); }
        return Path.of(directory).toRealPath();
    }
    protected GatewayKeyJournal journal(Path directory) throws Exception { return new GatewayKeyJournal(directory.resolve("gateway-key-operations")); }
    protected org.eclipse.kura.web.server.keybackup.GatewayKeySenderAdmission senderAdmission(Path directory) {
        return new org.eclipse.kura.web.server.keybackup.GatewayKeySenderAdmission(directory);
    }
    protected GatewayKeyWorkflowAdmission admission(Path directory) throws Exception {
        return new GatewayKeyWorkflowAdmission(directory,id -> original(directory,id),
                request -> withSenderNamespace(directory,request,() -> new GatewayKeyGenerationClient().call(request)),
                request -> withSenderNamespace(directory,request,() -> new GatewayKeyHandoffClient().call(request)),senderAdmission(directory));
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

    @Override public GwtGatewayKeyResult getStatus(GwtXSRFToken token) throws GwtKuraException {
        authorize(token); return read(GatewayKeyProtocol.request("status"));
    }
    @Override public GwtGatewayKeyResult inspectBackup(GwtXSRFToken token, String backup, String passphrase) throws GwtKuraException {
        authorize(token); JsonObject request = GatewayKeyProtocol.request("backup-inspect");
        request.add("backup", backup(backup)); password(passphrase); request.addProperty("passphrase", passphrase);
        return read(request);
    }
    @Override public GwtGatewayKeyResult createBackup(GwtXSRFToken token, String operationId, String passphrase) throws GwtKuraException {
        authorize(token); id(operationId); password(passphrase); String user = operator();
        JsonObject request = GatewayKeyProtocol.request("backup-create"); request.addProperty("operationId", operationId);
        request.addProperty("passphrase", passphrase);
        return submit(request, operationId, "backup-create", user, null, null);
    }
    @Override public GwtGatewayKeyResult restoreBackup(GwtXSRFToken token, String operationId, String backup, String passphrase,
            String expectedKeySha256) throws GwtKuraException {
        authorize(token); id(operationId); password(passphrase);
        if (!GatewayKeyInputs.digest(expectedKeySha256)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        JsonObject encrypted = backup(backup); String user = operator();
        JsonObject request = GatewayKeyProtocol.request("restore"); request.addProperty("operationId", operationId);
        request.addProperty("passphrase", passphrase); request.addProperty("expectedKeySha256", expectedKeySha256); request.add("backup", encrypted);
        String backupHash;
        try { backupHash = GatewayKeyJournal.hash(encrypted.toString().getBytes(StandardCharsets.UTF_8)); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
        return submit(request, operationId, "restore", user, backupHash, expectedKeySha256);
    }
    @Override public GwtGatewayKeyResult getOperation(GwtXSRFToken token, String operationId) throws GwtKuraException {
        authorize(token); id(operationId);
        try {
            Path directory=dataDirectory();
            GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,operationId,null);
              return receipt==null?journal(directory).original(operationId,id -> original(directory,id)):receipt.legacyResult();
        }
        catch (Exception failure) { return GatewayKeyJournal.unknown(operationId, null); }
    }
    @Override public List<GwtGatewayKeyResult> listOperations(GwtXSRFToken token) throws GwtKuraException {
        authorize(token);
        try {
            Path directory=dataDirectory(); List<GwtGatewayKeyResult> rows=new java.util.ArrayList<>(journal(directory).list());
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.LEGACY,null)) {
                GwtGatewayKeyResult value=receipt.legacyResult();rows.removeIf(row->java.util.Objects.equals(row.operationId,value.operationId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    @Override public List<org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission> listAdmissions(GwtXSRFToken token) throws GwtKuraException {
        authorize(token);String user=operator();
        try { Path directory=dataDirectory();return admission(directory).senderAdmissions(user); }
        catch(Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    @Override public void closeAdmission(GwtXSRFToken token,String kind,String operationId) throws GwtKuraException {
        authorize(token);id(operationId);String user=operator();GatewayKeyWorkflowAdmission.Kind type;
        try { type=GatewayKeyWorkflowAdmission.Kind.valueOf(kind); }
        catch(Exception invalid) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        try { Path directory=dataDirectory();admission(directory).closeSenderAdmission(type,operationId,user); }
        catch(Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage listArchives(GwtXSRFToken token,String cursor)throws GwtKuraException{
        authorize(token);if(!org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs.cursor(cursor))throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        String user=operator();try{Path directory=dataDirectory();return admission(directory).listArchives(user,cursor);}
        catch(Exception failure){throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE);}
    }
    @Override public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive getArchive(GwtXSRFToken token,String kind,String operationId)throws GwtKuraException{
        authorize(token);archiveSelector(kind,operationId);String user=operator();
        try{Path directory=dataDirectory();return admission(directory).reviewArchive(kind,operationId,user);}
        catch(Exception failure){throw archiveFailure(failure);}
    }
    @Override public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive archiveRecord(GwtXSRFToken token,String kind,String operationId,
            String expectedReviewSha256,boolean continueMetadata)throws GwtKuraException{
        authorize(token);archiveSelector(kind,operationId);
        if(!GatewayKeyInputs.digest(expectedReviewSha256))throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        String user=operator();try{Path directory=dataDirectory();return admission(directory).archiveRecord(kind,operationId,user,expectedReviewSha256,continueMetadata);}
        catch(Exception failure){throw archiveFailure(failure);}
    }
    private static void archiveSelector(String kind,String operationId)throws GwtKuraException{
        id(operationId);if(!org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs.kind(kind))throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
    }
    private static GwtKuraException archiveFailure(Exception failure){
        return new GwtKuraException("FORBIDDEN".equals(failure.getMessage())?GwtKuraErrorCode.ILLEGAL_ACCESS:GwtKuraErrorCode.CONNECTION_FAILURE);
    }
    private GwtGatewayKeyResult submit(JsonObject request, String id, String action, String user, String backupHash, String expectedHash) {
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,request,user,
                  () -> journal(directory).submit(id, action, user, backupHash, expectedHash,
                          () -> withSenderNamespace(directory, request, () -> call(request)), identity -> original(directory,identity)));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.legacyResult(); }
        catch (Exception failure) { return GatewayKeyJournal.unknown(id, action); }
        finally { request.remove("passphrase"); request.remove("backup"); }
    }
    private GwtGatewayKeyResult original(Path directory,String id) throws Exception {
        JsonObject request = GatewayKeyProtocol.request("operation-read"); request.addProperty("operationId", id);
        return withSenderNamespace(directory,request,() -> call(request));
    }
    private GwtGatewayKeyResult read(JsonObject request) {
        try { return call(request); }
        catch (Exception failure) {
            GwtGatewayKeyResult result = new GwtGatewayKeyResult(); result.action = request.get("action").getAsString();
            result.state = "REJECTED"; result.resultSource = "SERVER_READ"; result.error = "UNAVAILABLE"; return result;
        } finally { request.remove("passphrase"); }
    }
    private static JsonObject backup(String raw) throws GwtKuraException {
        try { return GatewayKeyProtocol.backup(raw); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
    private static void id(String value) throws GwtKuraException {
        if (!GatewayKeyInputs.id(value)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
    private static void password(String value) throws GwtKuraException {
        if (!GatewayKeyInputs.password(value)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
}
