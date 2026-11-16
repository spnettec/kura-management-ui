/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import java.util.List;
import org.eclipse.kura.web.server.Audit;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.RemoteService;
import com.google.gwt.user.client.rpc.RemoteServiceRelativePath;

@RequiredPermissions(KuraPermission.ADMIN)
@RemoteServiceRelativePath("gatewayKey")
public interface GwtGatewayKeyService extends RemoteService {
    GwtGatewayKeyResult getStatus(GwtXSRFToken token) throws GwtKuraException;
    GwtGatewayKeyResult inspectBackup(GwtXSRFToken token, String backup, String passphrase) throws GwtKuraException;
    @Audit(componentName = "UI Gateway Key", description = "Create encrypted master-key backup")
    GwtGatewayKeyResult createBackup(GwtXSRFToken token, String operationId, String passphrase) throws GwtKuraException;
    @Audit(componentName = "UI Gateway Key", description = "Restore matching master key")
    GwtGatewayKeyResult restoreBackup(GwtXSRFToken token, String operationId, String backup, String passphrase,
            String expectedKeySha256) throws GwtKuraException;
    GwtGatewayKeyResult getOperation(GwtXSRFToken token, String operationId) throws GwtKuraException;
    List<GwtGatewayKeyResult> listOperations(GwtXSRFToken token) throws GwtKuraException;
    List<GwtGatewayKeyAdmission> listAdmissions(GwtXSRFToken token) throws GwtKuraException;
    @Audit(componentName = "UI Gateway Key", description = "Close an original key reservation without dispatch")
    void closeAdmission(GwtXSRFToken token, String kind, String operationId) throws GwtKuraException;
    GwtGatewayKeyArchivePage listArchives(GwtXSRFToken token, String cursor) throws GwtKuraException;
    GwtGatewayKeyArchive getArchive(GwtXSRFToken token, String kind, String operationId) throws GwtKuraException;
    @Audit(componentName = "UI Gateway Key", description = "Archive completed original metadata; preserve keys and original records")
    GwtGatewayKeyArchive archiveRecord(GwtXSRFToken token, String kind, String operationId, String expectedReviewSha256,
            boolean continueMetadata) throws GwtKuraException;
}
