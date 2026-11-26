/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;

/** Stable role-domain partition; no extra journal, payload, key or mutable lookup. */
public final class DriverAssetOperationIds {
    private static final String NAMESPACE = "YOFC Kura GWT DriverAsset operation v1\0";
    private DriverAssetOperationIds() { }

    public static String coreId(String clientId) throws GwtKuraException {
        GwtConfigurationOperations.validateId(clientId);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((NAMESPACE + clientId).getBytes(StandardCharsets.UTF_8));
            // UUIDv8 identifies this deterministic internal space; browser randomUUID IDs are v4.
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x80);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            ByteBuffer bytes = ByteBuffer.wrap(hash);
            return "op-" + new UUID(bytes.getLong(), bytes.getLong());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    public static GwtConfigurationOperationReceipt clientReceipt(String clientId,
            GwtConfigurationOperationReceipt receipt) throws GwtKuraException {
        if (receipt == null || !coreId(clientId).equals(receipt.getOperationId())) {
            throw new org.eclipse.kura.web.shared.GwtKuraException(
                    org.eclipse.kura.web.shared.GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        }
        receipt.setOperationId(clientId);
        return receipt;
    }
}
