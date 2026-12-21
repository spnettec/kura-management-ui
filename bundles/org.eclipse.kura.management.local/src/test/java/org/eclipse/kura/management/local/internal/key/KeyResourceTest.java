/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.eclipse.kura.management.local.GatewayKeyHandoffService;
import org.eclipse.kura.management.local.GatewayKeyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KeyResourceTest {
    private final KeyResource resource = new KeyResource();

    @BeforeEach
    void setup() {
        resource.backup = mock(GatewayKeyService.class);
        resource.handoff = mock(GatewayKeyHandoffService.class);
    }

    private static JsonObject body(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void callerCannotOverrideIdentityOrSelectPrivilegedTargets() {
        for (String name : List.of("principal", "user", "operator", "role", "path", "socket", "command")) {
            var item = body("{\"id\":\"op\",\"passphrase\":\"test\"}");
            item.addProperty(name, "override");
            assertThrows(IllegalArgumentException.class, () -> resource.bind("create", item));
            assertThrows(IllegalArgumentException.class, () -> resource.bind("status", item));
        }
        assertThrows(IllegalArgumentException.class, () -> resource.bind("dispatch", new JsonObject()));
        assertThrows(IllegalArgumentException.class, () -> resource.bind("token", body("{\"id\":1}")));
        assertThrows(IllegalArgumentException.class, () -> resource.bind("restore",
                body("{\"id\":\"op\",\"backup\":\"file\",\"passphrase\":\"test\"}")));
        assertThrows(IllegalArgumentException.class, () -> resource.bind("archive-record",
                body("{\"kind\":\"x\",\"id\":\"a\",\"reviewSha256\":\"z\",\"continueMetadata\":\"true\"}")));
        verifyNoInteractions(resource.backup, resource.handoff);
    }

    @Test
    void bindingDoesNotDispatchOrRetainAnUntrustedMutablePayload() throws Exception {
        var item = body("{\"id\":\"original\",\"passphrase\":\"test\"}");
        var create = resource.bind("create", item);
        item.addProperty("id", "changed");
        item.remove("passphrase");
        verifyNoInteractions(resource.backup, resource.handoff);
        create.run("authenticated-user");
        verify(resource.backup).createBackup("authenticated-user", "original", "test");
        verifyNoMoreInteractions(resource.backup, resource.handoff);
    }

    @Test
    void receiptReadsDoNotDownloadSecretsOrRestartOperations() throws Exception {
        var item = body("{\"id\":\"receipt\"}");
        resource.bind("status", new JsonObject()).run("operator");
        resource.bind("operation", item).run("operator");
        resource.bind("handoff", item).run("operator");
        verify(resource.backup).getStatus("operator");
        verify(resource.backup).getOperation("operator", "receipt");
        verify(resource.handoff).getHandoff("operator", "receipt");
        verifyNoMoreInteractions(resource.backup, resource.handoff);
    }
}
