/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;
import org.junit.jupiter.api.Test;

class DriverAssetOperationIdsTest {
    private final String clientId="op-74e632af-1447-430a-9d78-fd513da24117";

    @Test void namespaceHasAStableGoldenMappingAndIsDisjointFromBrowserV4() throws Exception {
        String coreId=DriverAssetOperationIds.coreId(clientId);
        assertEquals("op-c5e1c044-d725-8d61-83bb-8081c5786cb5",coreId);
        assertEquals(8,UUID.fromString(coreId.substring(3)).version());
        assertEquals(2,UUID.fromString(coreId.substring(3)).variant());
        assertNotEquals(clientId,coreId);
        assertNotEquals(coreId,DriverAssetOperationIds.coreId("op-74e632af-1447-430a-9d78-fd513da24118"));
    }

    @Test void receiptIsReboundOnlyAfterItsInternalIdentityMatches() throws Exception {
        var receipt=new GwtConfigurationOperationReceipt();
        receipt.setOperationId(DriverAssetOperationIds.coreId(clientId));
        receipt.setState(GwtConfigurationOperationReceipt.State.UNKNOWN);
        assertSame(receipt,DriverAssetOperationIds.clientReceipt(clientId,receipt));
        assertEquals(clientId,receipt.getOperationId());
        assertEquals(GwtConfigurationOperationReceipt.State.UNKNOWN,receipt.getState());
        assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,
                assertThrows(GwtKuraException.class,()->DriverAssetOperationIds.clientReceipt(clientId,receipt)).getCode());
        assertThrows(GwtKuraException.class,()->DriverAssetOperationIds.clientReceipt(clientId,null));
    }

    @Test void malformedIdsAreRejectedBeforeMapping() {
        for(String id:new String[]{null,"","bad",clientId+"\n",clientId.toUpperCase()})
            assertThrows(GwtKuraException.class,()->DriverAssetOperationIds.coreId(id));
    }
}
