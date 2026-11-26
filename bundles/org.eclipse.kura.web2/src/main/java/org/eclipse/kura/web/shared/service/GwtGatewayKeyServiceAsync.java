/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.service;

import java.util.List;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import com.google.gwt.user.client.rpc.AsyncCallback;

public interface GwtGatewayKeyServiceAsync {
    void getStatus(GwtXSRFToken token, AsyncCallback<GwtGatewayKeyResult> callback);
    void inspectBackup(GwtXSRFToken token, String backup, String passphrase, AsyncCallback<GwtGatewayKeyResult> callback);
    void createBackup(GwtXSRFToken token, String operationId, String passphrase, AsyncCallback<GwtGatewayKeyResult> callback);
    void restoreBackup(GwtXSRFToken token, String operationId, String backup, String passphrase,
            String expectedKeySha256, AsyncCallback<GwtGatewayKeyResult> callback);
    void getOperation(GwtXSRFToken token, String operationId, AsyncCallback<GwtGatewayKeyResult> callback);
    void listOperations(GwtXSRFToken token, AsyncCallback<List<GwtGatewayKeyResult>> callback);
    void listAdmissions(GwtXSRFToken token, AsyncCallback<List<GwtGatewayKeyAdmission>> callback);
    void closeAdmission(GwtXSRFToken token, String kind, String operationId, AsyncCallback<Void> callback);
    void listArchives(GwtXSRFToken token, String cursor, AsyncCallback<GwtGatewayKeyArchivePage> callback);
    void getArchive(GwtXSRFToken token, String kind, String operationId, AsyncCallback<GwtGatewayKeyArchive> callback);
    void archiveRecord(GwtXSRFToken token, String kind, String operationId, String expectedReviewSha256,
            boolean continueMetadata, AsyncCallback<GwtGatewayKeyArchive> callback);
}
