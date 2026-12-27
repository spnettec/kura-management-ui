// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RemoteExchangeTest {
    private static final Set<String> ACCESS = Set.of("driver", "asset");

    @Test
    void chunksMustBeOrderedBoundedAndBoundToThePolicy() {
        int chunk = RemoteExchange.CHUNK;
        var t = new RemoteExchange.Transfer(ACCESS, new byte[chunk + 2], true);
        assertThrows(ChangePlan.Invalid.class, () -> t.advance("wrong", 0, true, ACCESS));
        assertThrows(ChangePlan.Invalid.class, () -> t.advance(t.token, 0, false, ACCESS));
        assertThrows(ChangePlan.Invalid.class, () -> t.append(new byte[1]));
        t.advance(t.token, 0, true, ACCESS);
        t.append(new byte[chunk]);
        assertThrows(ChangePlan.Invalid.class, () -> t.advance(t.token, 0, true, ACCESS));
        assertThrows(ChangePlan.Invalid.class, () -> t.advance(t.token, chunk, true, Set.of("driver")));
        assertThrows(ChangePlan.Invalid.class, () -> t.append(new byte[3]));
        t.advance(t.token, chunk, true, ACCESS);
        t.append(new byte[] { 4, 5 });
        assertEquals(5, t.bytes[chunk + 1]);
        assertThrows(ChangePlan.Invalid.class, () -> t.advance(t.token, t.position, true, ACCESS));
    }

    @Test
    void requireExactPreviewProofAndUnchangedAuthorization() {
        for (boolean upload : new boolean[] { false, true }) {
            var t = new RemoteExchange.Transfer(ACCESS, new byte[1], upload);
            t.append(new byte[1]);
            t.operation = "op-1";
            t.fingerprint = "proof";
            assertFalse(t.accepts("op-1", "proof", ACCESS));
            t.preview = new JsonObject();
            assertFalse(t.accepts("op-2", "proof", ACCESS));
            assertFalse(t.accepts("op-1", "other", ACCESS));
            assertFalse(t.accepts("op-1", "proof", Set.of("asset")));
            assertEquals(upload, t.accepts("op-1", "proof", ACCESS));
        }
    }
}
