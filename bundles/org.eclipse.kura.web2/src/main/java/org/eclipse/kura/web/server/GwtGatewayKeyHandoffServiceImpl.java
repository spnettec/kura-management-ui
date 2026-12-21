/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.kura.management.local.GatewayKeyHandoffService;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;

public class GwtGatewayKeyHandoffServiceImpl extends GatewayKeyRpc implements GwtGatewayKeyHandoffService {
    private static final long serialVersionUID = 1L;

    @Override public GwtGatewayKeyGeneration getGenerationSource(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.getGenerationSource(principal)));
    }

    @Override public GwtGatewayKeyGeneration prepareGeneration(GwtXSRFToken token, String id, String key, String ring, String passphrase) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.prepareGeneration(principal, id, key, ring, passphrase)));
    }

    @Override public GwtGatewayKeyGeneration verifyGenerationBackup(GwtXSRFToken token, String id, String preparation, String ring, String encryptedBackup, String passphrase) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.verifyGenerationBackup(principal, id, preparation, ring, encryptedBackup, passphrase)));
    }

    @Override public GwtGatewayKeyGeneration getGenerationOperation(GwtXSRFToken token, String id) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.getGenerationOperation(principal, id)));
    }

    @Override public List<GwtGatewayKeyGeneration> listGenerationOperations(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> service.listGenerationOperations(principal).stream().map(KeyRpcModels::map).collect(Collectors.toList()));
    }

    @Override public GwtGatewayKeyGeneration getPublicationPlan(GwtXSRFToken token, String preparation, String verification, String ring) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.getPublicationPlan(principal, preparation, verification, ring)));
    }

    @Override public GwtGatewayKeyHandoff createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest input) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.createHandoff(principal, KeyRpcModels.map(input))));
    }

    @Override public GwtGatewayKeyHandoff getHandoff(GwtXSRFToken token, String id) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.getHandoff(principal, id)));
    }

    @Override public GwtGatewayKeyHandoff getHandoffToken(GwtXSRFToken token, String id) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> KeyRpcModels.map(service.getHandoffToken(principal, id)));
    }

    @Override public List<GwtGatewayKeyHandoff> listHandoffs(GwtXSRFToken token) throws GwtKuraException {
        return invoke(token, GatewayKeyHandoffService.class,
                (service, principal) -> service.listHandoffs(principal).stream().map(KeyRpcModels::map).collect(Collectors.toList()));
    }
}
