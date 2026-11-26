/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import java.util.List;
import com.google.gwt.user.client.rpc.AsyncCallback;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;

public interface GwtGatewayKeyHandoffServiceAsync {
    void getGenerationSource(GwtXSRFToken token, AsyncCallback<GwtGatewayKeyGeneration> callback);
    void prepareGeneration(GwtXSRFToken token, String operationId, String sourceKeySha256, String sourceRingSha256,
            String passphrase, AsyncCallback<GwtGatewayKeyGeneration> callback);
    void verifyGenerationBackup(GwtXSRFToken token, String operationId, String preparationId, String ringSha256,
            String encryptedBackup, String passphrase, AsyncCallback<GwtGatewayKeyGeneration> callback);
    void getGenerationOperation(GwtXSRFToken token, String operationId, AsyncCallback<GwtGatewayKeyGeneration> callback);
    void listGenerationOperations(GwtXSRFToken token, AsyncCallback<List<GwtGatewayKeyGeneration>> callback);
    void getPublicationPlan(GwtXSRFToken token, String preparationId, String verificationId, String ringSha256,
            AsyncCallback<GwtGatewayKeyGeneration> callback);
    void createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest request, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void getHandoff(GwtXSRFToken token, String handoffId, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void getHandoffToken(GwtXSRFToken token, String handoffId, AsyncCallback<GwtGatewayKeyHandoff> callback);
    void listHandoffs(GwtXSRFToken token, AsyncCallback<List<GwtGatewayKeyHandoff>> callback);
}
