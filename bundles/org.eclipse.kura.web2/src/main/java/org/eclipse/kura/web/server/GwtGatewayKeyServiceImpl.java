/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.kura.management.local.GatewayKeyService;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyService;

public class GwtGatewayKeyServiceImpl extends GatewayKeyRpc implements GwtGatewayKeyService {
    private static final long serialVersionUID = 1L;

    @Override public GwtGatewayKeyResult getStatus(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.getStatus(principal)));
    }

    @Override public GwtGatewayKeyResult inspectBackup(GwtXSRFToken token, String backup, String passphrase) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.inspectBackup(principal, backup, passphrase)));
    }

    @Override public GwtGatewayKeyResult createBackup(GwtXSRFToken token, String operationId, String passphrase) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.createBackup(principal, operationId, passphrase)));
    }

    @Override public GwtGatewayKeyResult restoreBackup(GwtXSRFToken token, String operationId, String backup, String passphrase, String expectedKeySha256) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.restoreBackup(principal, operationId, backup, passphrase, expectedKeySha256)));
    }

    @Override public GwtGatewayKeyResult getOperation(GwtXSRFToken token, String operationId) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.getOperation(principal, operationId)));
    }

    @Override public List<GwtGatewayKeyResult> listOperations(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> service.listOperations(principal).stream().map(KeyRpcModels::map).collect(Collectors.toList()));
    }

    @Override public List<GwtGatewayKeyAdmission> listAdmissions(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> service.listAdmissions(principal).stream().map(KeyRpcModels::map).collect(Collectors.toList()));
    }

    @Override public void closeAdmission(GwtXSRFToken token,String kind,String operationId) throws GwtKuraException {
        invoke(token, GatewayKeyService.class,
                (service, principal) -> { service.closeAdmission(principal, kind, operationId); return null; });
    }

    @Override public GwtGatewayKeyArchivePage listArchives(GwtXSRFToken token,String cursor) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.listArchives(principal, cursor)));
    }

    @Override public GwtGatewayKeyArchive getArchive(GwtXSRFToken token,String kind,String operationId) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.getArchive(principal, kind, operationId)));
    }

    @Override public GwtGatewayKeyArchive archiveRecord(GwtXSRFToken token,String kind,String operationId, String expectedReviewSha256,boolean continueMetadata) throws GwtKuraException {
        return invoke(token, GatewayKeyService.class,
                (service, principal) -> KeyRpcModels.map(service.archiveRecord(principal, kind, operationId, expectedReviewSha256, continueMetadata)));
    }
}
