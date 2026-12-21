/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.nio.file.Path;
import org.eclipse.kura.management.local.remote.RemoteIdentityStore;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtRemoteManagementService;

/** Agent services are looked up only for requested status/control, never at startup or for key generation. */
public class GwtRemoteManagementServiceImpl extends OsgiRemoteServiceServlet implements GwtRemoteManagementService {
    private static final long serialVersionUID = 1L;
    private static GwtRemoteIdentity view(org.eclipse.kura.management.local.remote.PublicIdentity source) {
        var target = new GwtRemoteIdentity();
        source.getProperties().forEach(target::set);
        return target;
    }
    private java.util.ArrayList<GwtRemoteIdentity> identities() throws Exception {
        var result = new java.util.ArrayList<GwtRemoteIdentity>();
        for (var row : identityStore().list()) result.add(view(row));
        return result;
    }
    protected boolean agentInstalled() { return org.eclipse.kura.management.local.remote.AgentInstallation.isInstalled(); }
    protected org.eclipse.kura.system.SystemService systemService() throws Exception {
        return org.eclipse.kura.web.server.util.ServiceLocator.getInstance().getService(org.eclipse.kura.system.SystemService.class);
    }
    private Path dataDirectory() throws Exception {
        // Installed launchers load kura.properties through SystemService, not
        // necessarily JVM -D flags. Never guess a home or relocate old records.
        String configured=systemService().getKuraDataDirectory();
        if (configured==null || configured.isBlank()) { throw new IllegalStateException(); }
        Path data=Path.of(configured).normalize();
        if (!data.isAbsolute()) { throw new IllegalStateException(); }
        String legacy=System.getProperty("kura.data");
        if (legacy!=null && !legacy.isBlank() && !data.equals(Path.of(legacy).normalize())) {
            throw new IllegalStateException();
        }
        return data;
    }
    protected RemoteIdentityStore identityStore() throws Exception {
        return new RemoteIdentityStore(dataDirectory().resolve("management-enrollment"));
    }
    protected org.eclipse.kura.management.local.remote.RemoteIdentityRequestContext identityRequestContext() throws Exception {
        return new org.eclipse.kura.management.local.remote.RemoteIdentityRequestContext(dataDirectory());
    }
    @Override public String getIdentityRequestContext(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        try { return identityRequestContext().read(); }
        catch (Exception error) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }
    @Override public GwtRemoteIdentity prepareIdentityInContext(GwtXSRFToken token,String contextId,
            String requestId,String gatewayId) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        if (!canonicalUuid(contextId) || !canonicalUuid(requestId) || gatewayId==null
                || !gatewayId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
        try {
            identityRequestContext().requireOrCreate(contextId);
            GwtRemoteIdentity result=view(identityStore().prepare(requestId,gatewayId));
            result.set("requestContext",contextId);return result;
        } catch (Exception error) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }
    @Override public java.util.List<GwtRemoteIdentity> listIdentityRequestsInContext(GwtXSRFToken token,String contextId)
            throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        if (!canonicalUuid(contextId)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        try {
            identityRequestContext().require(contextId);
            var result=identities();
            for (GwtRemoteIdentity row:result) { row.set("requestContext",contextId); }
            return result;
        } catch (Exception error) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }
    protected org.eclipse.kura.management.RemoteManagementService remoteService() throws Exception {
        return org.eclipse.kura.web.server.util.ServiceLocator.getInstance().getService(org.eclipse.kura.management.RemoteManagementService.class);
    }
    protected org.eclipse.kura.management.local.remote.RemoteRenewalJournal renewalJournal() throws Exception {
        return new org.eclipse.kura.management.local.remote.RemoteRenewalJournal(dataDirectory().resolve("management-renewals"));
    }
    private org.eclipse.kura.management.local.remote.RemoteRenewalService renewals() throws Exception {
        String operator=enrollmentOperator();
        return new org.eclipse.kura.management.local.remote.RemoteRenewalService(identityStore(),renewalJournal(),()->remoteService(),operator);
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteRenewal getIdentityRenewalStatus(GwtXSRFToken token,String operationId) throws GwtKuraException {
        checkXSRFToken(token);if(operationId==null) { requireInstallation(); }
        try { return renewalView(renewals().status(operationId)); }catch(Exception error) { throw mapped(error); }
    }
    @Override public java.util.List<org.eclipse.kura.web.shared.model.GwtRemoteRenewal> listIdentityRenewals(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);
        try {
            java.util.List<org.eclipse.kura.web.shared.model.GwtRemoteRenewal> result=new java.util.ArrayList<>();
            for(var row:renewals().list()) { result.add(renewalView(row)); }return result;
        }catch(Exception error) { throw mapped(error); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteRenewal reviewIdentityRenewal(GwtXSRFToken token,String requestId,
            String stageSha256,String receipt) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        try { return renewalView(renewals().review(requestId,stageSha256,receipt)); }catch(Exception error) { throw mapped(error); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteRenewal renewIdentity(GwtXSRFToken token,String operationId,String revision,
            String previousReceipt,String requestId,String stageSha256,String receipt) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        try { return renewalView(renewals().submit(operationId,revision,previousReceipt,requestId,stageSha256,receipt)); }catch(Exception error) { throw mapped(error); }
    }
    private static org.eclipse.kura.web.shared.model.GwtRemoteRenewal renewalView(java.util.Map<String,String> fields) {
        var view=new org.eclipse.kura.web.shared.model.GwtRemoteRenewal();
        for(var entry:fields.entrySet()) {
            if(java.util.Set.of("canRenew","recoveryRequired","legacyIdentity","remoteEnabled").contains(entry.getKey())) { view.set(entry.getKey(),Boolean.valueOf(entry.getValue())); }
            else { view.set(entry.getKey(),entry.getValue()); }
        }
        return view;
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteStatus getRemoteStatus(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token); requireInstallation();
        try { return project(remoteService().getStatus()); }
        catch (Exception error) { throw mapped(error); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteStatus setRemoteEnabled(GwtXSRFToken token, String revision, boolean enabled) throws GwtKuraException {
        checkXSRFToken(token); requireInstallation();
        if (revision == null || !revision.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
        try { return project(remoteService().setEnabled(revision,enabled)); }
        catch (Exception error) { throw mapped(error); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteEnrollment getEnrollmentStatus(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        try { return enrollmentView(remoteService().getEnrollmentStatus()); }
        catch(Exception error) { throw mapped(error); }
    }
    @Override public org.eclipse.kura.web.shared.model.GwtRemoteEnrollment bindIdentity(GwtXSRFToken token,String revision,
            String requestId,String stageSha256) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        if(!canonicalUuid(revision) || !canonicalUuid(requestId) || stageSha256==null || !stageSha256.matches("[0-9a-f]{64}")) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
        String operator=enrollmentOperator();
        try {
            var staged=identityStore().staged(requestId,stageSha256);
            var result=enrollmentView(remoteService().bindIdentity(revision,requestId,stageSha256,operator));
            if(!result.isBound() || result.isLegacyIdentity() || result.isRecoveryRequired()
                    || !requestId.equals(result.getAcceptedRequestId()) || !stageSha256.equals(result.getAcceptedStageSha256())
                    || !staged.getClientCertificateSha256().equals(result.getClientCertificateSha256())) {
                throw new org.eclipse.kura.management.RemoteManagementService.Failure(org.eclipse.kura.management.RemoteManagementService.Reason.UNKNOWN);
            }
            return result;
        } catch(Exception error) { throw mapped(error); }
    }
    protected String enrollmentOperator() throws GwtKuraException {
        var request=getThreadLocalRequest();var session=request==null ? null : request.getSession(false);
        Object raw=session==null ? null : session.getAttribute(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue());
        if(!(raw instanceof String)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        String user=(String)raw;
        if(user.isBlank() || user.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>128 || user.chars().anyMatch(Character::isISOControl)) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        return user;
    }
    private static boolean canonicalUuid(String value) {
        return value!=null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    private static org.eclipse.kura.web.shared.model.GwtRemoteEnrollment enrollmentView(java.util.Map<String,String> values) {
        var result=new org.eclipse.kura.web.shared.model.GwtRemoteEnrollment();
        for(String key:java.util.List.of("bound","legacyIdentity","recoveryRequired","canEnroll")) {
            if(!"true".equals(values.get(key)) && !"false".equals(values.get(key))) {throw new IllegalArgumentException();}
            result.set(key,Boolean.valueOf(values.get(key)));
        }
        int fields=0;
        for(String key:java.util.List.of("acceptedRequestId","acceptedStageSha256","clientCertificateSha256")) {
            if(values.containsKey(key)) {
                String value=values.get(key);
                if(key.equals("acceptedRequestId") ? !canonicalUuid(value) : value==null || !value.matches("[0-9a-f]{64}")) {throw new IllegalArgumentException();}
                result.set(key,value);fields++;
            }
        }
        if(fields!=0 && fields!=3 || result.canEnroll() && (result.isBound() || result.isLegacyIdentity() || result.isRecoveryRequired())
                || result.isBound() && !result.isLegacyIdentity() && !result.isRecoveryRequired() && fields!=3
                || !result.isBound() && !result.isRecoveryRequired() && fields!=0) {throw new IllegalArgumentException();}
        return result;
    }
    private void requireInstallation() throws GwtKuraException {
        if (!agentInstalled()) { throw new GwtKuraException(GwtKuraErrorCode.SERVICE_NOT_ENABLED); }
    }
    private static org.eclipse.kura.web.shared.model.GwtRemoteStatus project(java.util.Map<String,String> values) {
        org.eclipse.kura.web.shared.model.GwtRemoteStatus result = new org.eclipse.kura.web.shared.model.GwtRemoteStatus();
        for (String key : java.util.List.of("enabled","bound","canControl","recoveryRequired")) {
            if (!"true".equals(values.get(key)) && !"false".equals(values.get(key))) { throw new IllegalArgumentException(); }
            result.set(key,Boolean.valueOf(values.get(key)));
        }
        for (String key : java.util.List.of("revision","connectionState","endpoint","gatewayId","bindingGeneration")) {
            if (values.containsKey(key)) { result.set(key,values.get(key)); }
        }
        result.set("activeRequests",Integer.valueOf(values.get("activeRequests")));
        return result;
    }
    private static GwtKuraException mapped(Exception error) {
        GwtKuraErrorCode code = GwtKuraErrorCode.CONNECTION_FAILURE;
        if (error instanceof org.eclipse.kura.management.RemoteManagementService.Failure) {
            var reason = ((org.eclipse.kura.management.RemoteManagementService.Failure)error).getReason();
            switch(reason) {
                case INVALID_ARGUMENT: code=GwtKuraErrorCode.ILLEGAL_ARGUMENT; break;
                case FORBIDDEN: code=GwtKuraErrorCode.ILLEGAL_ACCESS; break;
                case UNSUPPORTED: code=GwtKuraErrorCode.OPERATION_NOT_SUPPORTED; break;
                default: break;
            }
        }
        return new GwtKuraException(code);
    }
    @Override
    public boolean isAgentInstalled(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);
        return agentInstalled();
    }
    @Override public java.util.List<GwtRemoteIdentity> listIdentityRequests(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        // GWT has a serializer for ArrayList, not JDK immutable collection implementations.
        try { return identities(); }
        catch (Exception error) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }
    @Override public GwtRemoteIdentity stageCertificates(GwtXSRFToken token,String requestId,String endpoint,
            String clientChain,String issuerCa,String consoleCa) throws GwtKuraException {
        checkXSRFToken(token);requireInstallation();
        try { return view(identityStore().stageCertificates(requestId,endpoint,clientChain,issuerCa,consoleCa)); }
        catch (IllegalArgumentException | java.security.GeneralSecurityException error) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        } catch (Exception error) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }
    @Override
    public GwtRemoteIdentity prepareIdentity(GwtXSRFToken token, String requestId, String gatewayId) throws GwtKuraException {
        checkXSRFToken(token);
        if (!agentInstalled()) {
            throw new GwtKuraException(GwtKuraErrorCode.SERVICE_NOT_ENABLED);
        }
        try {
            return view(identityStore().prepare(requestId, gatewayId));
        } catch (IllegalArgumentException e) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        } catch (Exception e) {
            // Do not serialize private paths, crypto provider exceptions or request contents.
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR);
        }
    }
}
