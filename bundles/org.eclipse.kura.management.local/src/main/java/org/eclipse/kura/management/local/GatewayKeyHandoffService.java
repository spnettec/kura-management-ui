/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local;

import java.util.List;

/** Principal is always derived from the authenticated server session. Never accept a caller-supplied role or identity. */
public interface GatewayKeyHandoffService {
    GatewayKeyGeneration getGenerationSource(String principal) throws KeyException;
    GatewayKeyGeneration prepareGeneration(String principal, String id, String key, String ring, String passphrase) throws KeyException;
    GatewayKeyGeneration verifyGenerationBackup(String principal, String id, String preparation, String ring, String encryptedBackup, String passphrase) throws KeyException;
    GatewayKeyGeneration getGenerationOperation(String principal, String id) throws KeyException;
    List<GatewayKeyGeneration> listGenerationOperations(String principal) throws KeyException;
    GatewayKeyGeneration getPublicationPlan(String principal, String preparation, String verification, String ring) throws KeyException;
    GatewayKeyHandoff createHandoff(String principal, GatewayKeyHandoffRequest input) throws KeyException;
    GatewayKeyHandoff getHandoff(String principal, String id) throws KeyException;
    GatewayKeyHandoff getHandoffToken(String principal, String id) throws KeyException;
    List<GatewayKeyHandoff> listHandoffs(String principal) throws KeyException;
}
