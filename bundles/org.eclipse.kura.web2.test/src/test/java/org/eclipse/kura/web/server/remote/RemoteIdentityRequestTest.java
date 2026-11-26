package org.eclipse.kura.web.server.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import org.eclipse.kura.web.shared.model.RemoteIdentityRequest;
import org.junit.jupiter.api.Test;

class RemoteIdentityRequestTest {
    @Test void retainedReferenceContainsOnlyPublicCorrelationAndSurvivesReload() {
        var original=new RemoteIdentityRequest(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"gateway");
        assertFalse(original.observed());var restored=RemoteIdentityRequest.decode(original.encode());
        assertEquals(original.encode(),restored.encode());assertTrue(restored.sameContext(original.context()));
        assertFalse(restored.sameContext(UUID.randomUUID().toString()));
        assertThrows(IllegalArgumentException.class,()->restored.observe(UUID.randomUUID().toString(),restored.id(),restored.gateway(),"a".repeat(64),true));
        assertThrows(IllegalArgumentException.class,()->restored.observe(restored.context(),UUID.randomUUID().toString(),restored.gateway(),"a".repeat(64),true));
        assertThrows(IllegalArgumentException.class,()->restored.observe(restored.context(),restored.id(),restored.gateway(),"a".repeat(64),false));
        var observed=restored.observe(restored.context(),restored.id(),restored.gateway(),"a".repeat(64),true);
        assertTrue(observed.observed());assertEquals(original.id(),observed.id());assertTrue(RemoteIdentityRequest.decode(observed.encode()).observed());
    }
    @Test void malformedOrSecretBearingRecordsCannotReplaceTheOriginalMetadata() {
        var original=new RemoteIdentityRequest(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"gateway");
        for (String value:new String[]{original.encode()+"PRIVATE KEY",original.encode().replace("UNKNOWN","READY"),
                original.encode().replace("gateway","gateway\nextra"),original.encode().replace("yofc-csr-reference-v1","v2"),""}) {
            assertThrows(IllegalArgumentException.class,()->RemoteIdentityRequest.decode(value));
        }
    }
}
