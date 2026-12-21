/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.local.*;

public class GatewayKeyServiceImpl extends KeyAccess implements GatewayKeyService {
    protected GatewayKeyResult call(JsonObject request) throws Exception { return new GatewayKeyClient().call(request); }
    protected <T> T withSenderNamespace(Path directory, JsonObject request, java.util.concurrent.Callable<T> action) throws Exception {
        return new GatewayKeySenderNamespace(directory).call(request, action);
    }
    protected GatewayKeyJournal journal(Path directory) throws Exception { return new GatewayKeyJournal(directory.resolve("gateway-key-operations")); }
    protected GatewayKeySenderAdmission senderAdmission(Path directory) {
        return new GatewayKeySenderAdmission(directory);
    }
    protected GatewayKeyWorkflowAdmission admission(Path directory) throws Exception {
        return new GatewayKeyWorkflowAdmission(directory,id -> original(directory,id),
                request -> withSenderNamespace(directory,request,() -> new GatewayKeyGenerationClient().call(request)),
                request -> withSenderNamespace(directory,request,() -> new GatewayKeyHandoffClient().call(request)),senderAdmission(directory));
    }
    @Override public GatewayKeyResult getStatus(String principal) throws KeyException {
        authorize(principal); return read(GatewayKeyProtocol.request("status"));
    }
    @Override public GatewayKeyResult inspectBackup(String principal, String backup, String passphrase) throws KeyException {
        authorize(principal); JsonObject request = GatewayKeyProtocol.request("backup-inspect");
        request.add("backup", backup(backup)); password(passphrase); request.addProperty("passphrase", passphrase);
        return read(request);
    }
    @Override public GatewayKeyResult createBackup(String principal, String operationId, String passphrase) throws KeyException {
        authorize(principal); id(operationId); password(passphrase); String user = principal;
        JsonObject request = GatewayKeyProtocol.request("backup-create"); request.addProperty("operationId", operationId);
        request.addProperty("passphrase", passphrase);
        return submit(request, operationId, "backup-create", user, null, null);
    }
    @Override public GatewayKeyResult restoreBackup(String principal, String operationId, String backup, String passphrase,
            String expectedKeySha256) throws KeyException {
        authorize(principal); id(operationId); password(passphrase);
        if (!GatewayKeyInputs.digest(expectedKeySha256)) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
        JsonObject encrypted = backup(backup); String user = principal;
        JsonObject request = GatewayKeyProtocol.request("restore"); request.addProperty("operationId", operationId);
        request.addProperty("passphrase", passphrase); request.addProperty("expectedKeySha256", expectedKeySha256); request.add("backup", encrypted);
        String backupHash;
        try { backupHash = GatewayKeyJournal.hash(encrypted.toString().getBytes(StandardCharsets.UTF_8)); }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.INTERNAL_ERROR); }
        return submit(request, operationId, "restore", user, backupHash, expectedKeySha256);
    }
    @Override public GatewayKeyResult getOperation(String principal, String operationId) throws KeyException {
        authorize(principal); id(operationId);
        try {
            Path directory=dataDirectory();
            GatewayKeyWorkflowAdmission.NotDispatched receipt=admission(directory).originalReceipt(GatewayKeyWorkflowAdmission.Kind.LEGACY,operationId,null);
              return receipt==null?journal(directory).original(operationId,id -> original(directory,id)):receipt.legacyResult();
        }
        catch (Exception failure) { return GatewayKeyJournal.unknown(operationId, null); }
    }
    @Override public List<GatewayKeyResult> listOperations(String principal) throws KeyException {
        authorize(principal);
        try {
            Path directory=dataDirectory(); List<GatewayKeyResult> rows=new java.util.ArrayList<>(journal(directory).list());
            for (GatewayKeyWorkflowAdmission.NotDispatched receipt:admission(directory).receipts(GatewayKeyWorkflowAdmission.Kind.LEGACY,null)) {
                GatewayKeyResult value=receipt.legacyResult();rows.removeIf(row->java.util.Objects.equals(row.operationId,value.operationId));rows.add(value);
            }
            return rows;
        }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
    @Override public List<GatewayKeyAdmission> listAdmissions(String principal) throws KeyException {
        authorize(principal);String user=principal;
        try { Path directory=dataDirectory();return admission(directory).senderAdmissions(user); }
        catch(Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
    @Override public void closeAdmission(String principal,String kind,String operationId) throws KeyException {
        authorize(principal);id(operationId);String user=principal;GatewayKeyWorkflowAdmission.Kind type;
        try { type=GatewayKeyWorkflowAdmission.Kind.valueOf(kind); }
        catch(Exception invalid) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
        try { Path directory=dataDirectory();admission(directory).closeSenderAdmission(type,operationId,user); }
        catch(Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
    @Override public GatewayKeyArchivePage listArchives(String principal,String cursor)throws KeyException{
        authorize(principal);if(!GatewayKeyArchiveInputs.cursor(cursor))throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT);
        String user=principal;try{Path directory=dataDirectory();return admission(directory).listArchives(user,cursor);}
        catch(Exception failure){throw new KeyException(KeyException.Reason.CONNECTION_FAILURE);}
    }
    @Override public GatewayKeyArchive getArchive(String principal,String kind,String operationId)throws KeyException{
        authorize(principal);archiveSelector(kind,operationId);String user=principal;
        try{Path directory=dataDirectory();return admission(directory).reviewArchive(kind,operationId,user);}
        catch(Exception failure){throw archiveFailure(failure);}
    }
    @Override public GatewayKeyArchive archiveRecord(String principal,String kind,String operationId,
            String expectedReviewSha256,boolean continueMetadata)throws KeyException{
        authorize(principal);archiveSelector(kind,operationId);
        if(!GatewayKeyInputs.digest(expectedReviewSha256))throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT);
        String user=principal;try{Path directory=dataDirectory();return admission(directory).archiveRecord(kind,operationId,user,expectedReviewSha256,continueMetadata);}
        catch(Exception failure){throw archiveFailure(failure);}
    }
    private static void archiveSelector(String kind,String operationId)throws KeyException{
        id(operationId);if(!GatewayKeyArchiveInputs.kind(kind))throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT);
    }
    private static KeyException archiveFailure(Exception failure){
        return new KeyException("FORBIDDEN".equals(failure.getMessage())?KeyException.Reason.ILLEGAL_ACCESS:KeyException.Reason.CONNECTION_FAILURE);
    }
    private GatewayKeyResult submit(JsonObject request, String id, String action, String user, String backupHash, String expectedHash) {
        try {
            Path directory=dataDirectory(); return admission(directory).submit(GatewayKeyWorkflowAdmission.Kind.LEGACY,id,request,user,
                  () -> journal(directory).submit(id, action, user, backupHash, expectedHash,
                          () -> withSenderNamespace(directory, request, () -> call(request)), identity -> original(directory,identity)));
        } catch (GatewayKeyWorkflowAdmission.NotDispatched denied) { return denied.legacyResult(); }
        catch (Exception failure) { return GatewayKeyJournal.unknown(id, action); }
        finally { request.remove("passphrase"); request.remove("backup"); }
    }
    private GatewayKeyResult original(Path directory,String id) throws Exception {
        JsonObject request = GatewayKeyProtocol.request("operation-read"); request.addProperty("operationId", id);
        return withSenderNamespace(directory,request,() -> call(request));
    }
    private GatewayKeyResult read(JsonObject request) {
        try { return call(request); }
        catch (Exception failure) {
            GatewayKeyResult result = new GatewayKeyResult(); result.action = request.get("action").getAsString();
            result.state = "REJECTED"; result.resultSource = "SERVER_READ"; result.error = "UNAVAILABLE"; return result;
        } finally { request.remove("passphrase"); }
    }
    private static JsonObject backup(String raw) throws KeyException {
        try { return GatewayKeyProtocol.backup(raw); }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
    }
    private static void id(String value) throws KeyException {
        if (!GatewayKeyInputs.id(value)) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
    }
    private static void password(String value) throws KeyException {
        if (!GatewayKeyInputs.password(value)) { throw new KeyException(KeyException.Reason.ILLEGAL_ARGUMENT); }
    }

    @Override public String getRecoveryInfo(String principal) throws KeyException {
        authorize(principal);
        try { return new GatewayRecoveryClient().call(); }
        catch (Exception failure) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
    }
}
