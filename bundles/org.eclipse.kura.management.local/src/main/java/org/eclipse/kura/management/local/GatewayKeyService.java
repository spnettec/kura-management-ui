/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local;

import java.util.List;

/** Principal is always derived from the authenticated server session. Never accept a caller-supplied role or identity. */
public interface GatewayKeyService {
    GatewayKeyResult getStatus(String principal) throws KeyException;
    GatewayKeyResult inspectBackup(String principal, String backup, String passphrase) throws KeyException;
    GatewayKeyResult createBackup(String principal, String operationId, String passphrase) throws KeyException;
    GatewayKeyResult restoreBackup(String principal, String operationId, String backup, String passphrase, String expectedKeySha256) throws KeyException;
    GatewayKeyResult getOperation(String principal, String operationId) throws KeyException;
    List<GatewayKeyResult> listOperations(String principal) throws KeyException;
    List<GatewayKeyAdmission> listAdmissions(String principal) throws KeyException;
    void closeAdmission(String principal,String kind,String operationId) throws KeyException;
    GatewayKeyArchivePage listArchives(String principal,String cursor) throws KeyException;
    GatewayKeyArchive getArchive(String principal,String kind,String operationId) throws KeyException;
    GatewayKeyArchive archiveRecord(String principal,String kind,String operationId, String expectedReviewSha256,boolean continueMetadata) throws KeyException;
    String getRecoveryInfo(String principal) throws KeyException;
}
