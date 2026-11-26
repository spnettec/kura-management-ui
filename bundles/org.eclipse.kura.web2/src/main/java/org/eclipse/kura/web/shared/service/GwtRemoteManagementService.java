/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import org.eclipse.kura.web.server.Audit;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.RemoteService;
import com.google.gwt.user.client.rpc.RemoteServiceRelativePath;

@RemoteServiceRelativePath("remoteManagement")
@RequiredPermissions(KuraPermission.ADMIN)
public interface GwtRemoteManagementService extends RemoteService {
    org.eclipse.kura.web.shared.model.GwtRemoteStatus getRemoteStatus(GwtXSRFToken token) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Set remote management channel enabled state")
    org.eclipse.kura.web.shared.model.GwtRemoteStatus setRemoteEnabled(GwtXSRFToken token, String expectedRevision, boolean enabled) throws GwtKuraException;
    org.eclipse.kura.web.shared.model.GwtRemoteEnrollment getEnrollmentStatus(GwtXSRFToken token) throws GwtKuraException;
    org.eclipse.kura.web.shared.model.GwtRemoteRenewal getIdentityRenewalStatus(GwtXSRFToken token,String operationId) throws GwtKuraException;
    java.util.List<org.eclipse.kura.web.shared.model.GwtRemoteRenewal> listIdentityRenewals(GwtXSRFToken token) throws GwtKuraException;
    org.eclipse.kura.web.shared.model.GwtRemoteRenewal reviewIdentityRenewal(GwtXSRFToken token,String requestId,
            String stageSha256,String publicCenterReceipt) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Confirm one local agent identity renewal with original operation ID")
    org.eclipse.kura.web.shared.model.GwtRemoteRenewal renewIdentity(GwtXSRFToken token,String operationId,String expectedRevision,
            String previousReceiptSha256,String requestId,String stageSha256,String publicCenterReceipt) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Submit first local agent identity enrollment")
    org.eclipse.kura.web.shared.model.GwtRemoteEnrollment bindIdentity(GwtXSRFToken token,String expectedRevision,
            String requestId,String expectedStageSha256) throws GwtKuraException;
    boolean isAgentInstalled(GwtXSRFToken token) throws GwtKuraException;
    String getIdentityRequestContext(GwtXSRFToken token) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Prepare CSR in the original gateway request context")
    GwtRemoteIdentity prepareIdentityInContext(GwtXSRFToken token,String contextId,String requestId,String gatewayId) throws GwtKuraException;
    java.util.List<GwtRemoteIdentity> listIdentityRequestsInContext(GwtXSRFToken token,String contextId) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Prepare independent remote identity CSR")
    GwtRemoteIdentity prepareIdentity(GwtXSRFToken token, String requestId, String gatewayId) throws GwtKuraException;
    java.util.List<GwtRemoteIdentity> listIdentityRequests(GwtXSRFToken token) throws GwtKuraException;
    @Audit(componentName = "UI Remote Management", description = "Validate and stage public enrollment certificates")
    GwtRemoteIdentity stageCertificates(GwtXSRFToken token, String requestId, String endpoint,
            String clientChain, String issuerCa, String consoleCa) throws GwtKuraException;
}
