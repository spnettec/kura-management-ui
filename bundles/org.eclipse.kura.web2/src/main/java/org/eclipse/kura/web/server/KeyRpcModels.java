/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import org.eclipse.kura.management.local.*;
import org.eclipse.kura.web.shared.model.*;

/** Explicit mapping keeps RPC types and serialization policies unchanged. */
final class KeyRpcModels {
    private KeyRpcModels() {}

    static GwtGatewayKeyAdmission map(GatewayKeyAdmission value) {
        if (value == null) { return null; }
        GwtGatewayKeyAdmission result = new GwtGatewayKeyAdmission();
        result.kind = value.kind;
        result.operationId = value.operationId;
        result.state = value.state;
        result.closeAllowed = value.closeAllowed;
        return result;
    }

    static GwtGatewayKeyArchive map(GatewayKeyArchive value) {
        if (value == null) { return null; }
        GwtGatewayKeyArchive result = new GwtGatewayKeyArchive();
        result.kind = value.kind;
        result.operationId = value.operationId;
        result.action = value.action;
        result.state = value.state;
        result.archiveId = value.archiveId;
        result.reviewSha256 = value.reviewSha256;
        result.error = value.error;
        result.privateAttempt = value.privateAttempt;
        result.archiveAllowed = value.archiveAllowed;
        result.continueAllowed = value.continueAllowed;
        result.archived = value.archived;
        return result;
    }

    static GwtGatewayKeyArchivePage map(GatewayKeyArchivePage value) {
        if (value == null) { return null; }
        GwtGatewayKeyArchivePage result = new GwtGatewayKeyArchivePage();
        result.nextCursor = value.nextCursor;
        value.records.forEach(item -> result.records.add(map(item)));
        return result;
    }

    static GwtGatewayKeyGeneration map(GatewayKeyGeneration value) {
        if (value == null) { return null; }
        GwtGatewayKeyGeneration result = new GwtGatewayKeyGeneration();
        result.originalNotRecorded = value.originalNotRecorded;
        result.operationId = value.operationId;
        result.action = value.action;
        result.state = value.state;
        result.resultSource = value.resultSource;
        result.error = value.error;
        result.preparationId = value.preparationId;
        result.verificationId = value.verificationId;
        result.sourceKeySha256 = value.sourceKeySha256;
        result.sourceRingSha256 = value.sourceRingSha256;
        result.ringSha256 = value.ringSha256;
        result.activeKeySha256 = value.activeKeySha256;
        result.legacyKeySha256 = value.legacyKeySha256;
        result.cohortSha256 = value.cohortSha256;
        result.historySha256 = value.historySha256;
        result.backupSha256 = value.backupSha256;
        result.backupJson = value.backupJson;
        result.keyCount = value.keyCount;
        return result;
    }

    static GwtGatewayKeyHandoff map(GatewayKeyHandoff value) {
        if (value == null) { return null; }
        GwtGatewayKeyHandoff result = new GwtGatewayKeyHandoff();
        result.originalNotRecorded = value.originalNotRecorded;
        result.state = value.state;
        result.scope = value.scope;
        result.resultSource = value.resultSource;
        result.error = value.error;
        result.handoffId = value.handoffId;
        result.operator = value.operator;
        result.preparationId = value.preparationId;
        result.verificationId = value.verificationId;
        result.publicationId = value.publicationId;
        result.startOperationId = value.startOperationId;
        result.ringSha256 = value.ringSha256;
        result.cohortSha256 = value.cohortSha256;
        result.historySha256 = value.historySha256;
        result.issuedAt = value.issuedAt;
        result.expiresAt = value.expiresAt;
        result.mutationWindowOpen = value.mutationWindowOpen;
        result.startupAuthorized = value.startupAuthorized;
        result.token = value.token;
        return result;
    }

    static GatewayKeyHandoffRequest map(GwtGatewayKeyHandoffRequest value) {
        if (value == null) { return null; }
        GatewayKeyHandoffRequest result = new GatewayKeyHandoffRequest();
        result.handoffId = value.handoffId;
        result.preparationId = value.preparationId;
        result.verificationId = value.verificationId;
        result.publicationId = value.publicationId;
        result.startOperationId = value.startOperationId;
        result.ringSha256 = value.ringSha256;
        result.cohortSha256 = value.cohortSha256;
        return result;
    }

    static GwtGatewayKeyResult map(GatewayKeyResult value) {
        if (value == null) { return null; }
        GwtGatewayKeyResult result = new GwtGatewayKeyResult();
        result.state = value.state;
        result.action = value.action;
        result.operationId = value.operationId;
        result.resultSource = value.resultSource;
        result.error = value.error;
        result.keySha256 = value.keySha256;
        result.backupOperationId = value.backupOperationId;
        result.blockingOperationId = value.blockingOperationId;
        result.createdAt = value.createdAt;
        result.backupJson = value.backupJson;
        result.keyReady = value.keyReady;
        result.legacyKey = value.legacyKey;
        result.sameDeviceKey = value.sameDeviceKey;
        result.restoreAllowed = value.restoreAllowed;
        result.keyChanged = value.keyChanged;
        result.originalNotRecorded = value.originalNotRecorded;
        return result;
    }
}
