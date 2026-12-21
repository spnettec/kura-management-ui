/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.firewall;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import org.eclipse.kura.management.local.internal.LocalObject;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionException;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FirewallOperationTest {
    final FirewallTransactionService service = mock(FirewallTransactionService.class);
    final FirewallOperation state = new FirewallOperation("admin");
    final Map<String, Object> automatic = Map.of("automatic", true, "family", "ipv4");
    final Map<String,Object> candidate = Map.of("schemaVersion", 4, "input", List.of(), "portForward", List.of(),
            "nat", List.of(automatic), "ipv4", Map.of(), "ipv6", Map.of());
    final Map<String,Object> view = Map.of("projectable", true, "writeEnabled", true, "candidate", candidate,
            "revision", 9007199254740993L, "sourceDigest", "a".repeat(64));
    final Map<String,Object> waiting = Map.of("requestId", "one", "id", "tx1", "state", "WAIT_CONFIRM",
            "confirmationToken", "hidden", "deadlineUnixMs", System.currentTimeMillis() + 120000);
    JsonObject prepare;
    JsonObject finish;

    @BeforeEach void setup() throws Exception {
        when(service.getFirewallView()).thenReturn(view);
        prepare = LocalObject.strict("""
            {"requestId":"one","editId":"ignored","confirmSeconds":45,"operation":"append","section":"input",
             "row":{"family":"ipv4","source":"192.0.2.1/32","protocol":"tcp","first":10443,"last":10443}}
            """, 4096);
        finish = LocalObject.strict("{\"requestId\":\"one\",\"id\":\"tx1\"}", 4096);
        prepare.addProperty("editId", state.read(service).editId());
    }

    @Test void onlyAnOwnedActionAndNoSecretInTheResponse() throws Exception {
        when(service.prepareFirewallChange(eq("one"), anyMap())).thenAnswer(call -> {
            Map<String,Object> change = call.getArgument(1);
            assertTrue(change.get("ownerKey").toString().matches("[a-f0-9]{64}"));
            assertEquals(9007199254740993L, change.get("expectedRevision"));
            assertEquals(List.of(automatic), FirewallDraft.object(change.get("candidate")).get("nat"));
            return waiting;
        });
        var result = state.prepare(service, prepare);
        assertTrue(result.confirm());
        var current = state.read(service);
        assertNull(current.editId());
        assertFalse(new Gson().toJson(current).contains("hidden"));
        assertThrows(SecurityException.class, () -> new FirewallOperation("same").finish(service, finish, true));
        assertThrows(IllegalStateException.class, () -> state.prepare(service, prepare));
        when(service.rollbackFirewallChange(eq("tx1"), anyString(), eq("hidden")))
                .thenReturn(Map.of("requestId", "one", "id", "tx1", "state", "ROLLED_BACK"));
        assertEquals("ROLLED_BACK", state.finish(service, finish, false).state());
        assertThrows(SecurityException.class, () -> state.finish(service, finish, true));
        assertNotNull(state.read(service).editId());
        verify(service, never()).confirmFirewallChange(anyString(), anyString(), anyString());
    }

    @Test void queryLostPrepareAndNeverReplayLostConfirmation() throws Exception {
        when(service.prepareFirewallChange(anyString(), anyMap())).thenThrow(new FirewallTransactionException("TIMEOUT", "one"));
        assertEquals("UNKNOWN", state.prepare(service, prepare).state());
        assertNull(state.read(service).editId());
        assertThrows(IllegalStateException.class, () -> state.outcome(service, "foreign"));
        when(service.getFirewallOutcome(eq("one"), anyMap())).thenReturn(waiting);
        assertTrue(state.outcome(service, "one").confirm());
        when(service.confirmFirewallChange(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException());
        assertEquals("UNKNOWN", state.finish(service, finish, true).state());
        assertEquals("UNKNOWN", state.outcome(service, "one").state());
        assertThrows(SecurityException.class, () -> state.finish(service, finish, true));
        when(service.getFirewallOutcome(eq("one"), anyMap())).thenReturn(Map.of("requestId", "one", "id", "tx1", "state", "COMMITTED"));
        assertEquals("COMMITTED", state.outcome(service, "one").state());
        verify(service, times(1)).prepareFirewallChange(anyString(), anyMap());
        verify(service, times(1)).confirmFirewallChange(anyString(), anyString(), anyString());
    }

    @Test void rejectForeignReceiptsAndExpiredWindows() throws Exception {
        when(service.prepareFirewallChange(anyString(), anyMap())).thenReturn(Map.of("requestId", "other", "id", "tx1", "state", "COMMITTED"));
        assertEquals("UNKNOWN", state.prepare(service, prepare).state());
        when(service.getFirewallOutcome(eq("one"), anyMap())).thenReturn(Map.of("requestId", "one", "id", "tx1",
                "state", "WAIT_CONFIRM", "deadlineUnixMs", 1, "confirmationToken", "expired"));
        assertFalse(state.outcome(service, "one").confirm());
        assertThrows(SecurityException.class, () -> state.finish(service, finish, true));
    }

    @Test void protectOtherTabsAutomaticRulesAndStrictSchemaBeforeDispatch() throws Exception {
        var newer = state.read(service);
        assertThrows(IllegalStateException.class, () -> state.prepare(service, prepare));
        prepare.addProperty("editId", newer.editId());
        prepare.addProperty("ownerKey", "external");
        assertThrows(IllegalArgumentException.class, () -> state.prepare(service, prepare));
        prepare.remove("ownerKey");
        prepare.addProperty("section", "nat");
        prepare.addProperty("operation", "remove");
        prepare.remove("row"); prepare.addProperty("index", 0);
        assertThrows(IllegalArgumentException.class, () -> state.prepare(service, prepare));
        assertThrows(IllegalArgumentException.class, () -> LocalObject.strict("{\"key\":1,\"key\":1}", 256));
        verify(service, never()).prepareFirewallChange(anyString(), anyMap());
    }
}
