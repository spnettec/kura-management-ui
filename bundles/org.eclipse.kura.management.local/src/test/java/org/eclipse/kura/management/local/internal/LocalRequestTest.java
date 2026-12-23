/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.core.SecurityContext;
import org.junit.jupiter.api.Test;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;

class LocalRequestTest {
    @Test void httpRequiresAnExplicitServerPortAndStillChecksTheSessionAndToken() {
        var request = mock(HttpServletRequest.class);
        var session = mock(HttpSession.class);
        var context = mock(SecurityContext.class);
        when(request.getLocalPort()).thenReturn(8181);
        when(request.getHeader("X-Kura-HTTP-Session")).thenReturn("allowed");
        when(context.getUserPrincipal()).thenReturn(() -> "alice");
        when(request.getSession(false)).thenReturn(session);
        when(session.getAttribute("org.eclipse.kura.user")).thenReturn("alice");
        when(session.getAttribute("org.eclipse.kura.xsrf.token")).thenReturn("nonce");
        when(request.getHeader("X-XSRF-Token")).thenReturn("nonce");
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request, context));
        when(request.getAttribute("org.eclipse.kura.rest.http.session.port")).thenReturn(8080);
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request, context));
        when(request.getAttribute("org.eclipse.kura.rest.http.session.port")).thenReturn(8181);
        assertEquals("alice", LocalRequest.principal(request, context));
        when(context.isSecure()).thenReturn(true);
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request, context));
        when(context.isSecure()).thenReturn(false);
        when(request.getHeader("X-XSRF-Token")).thenReturn("other");
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request, context));
        when(request.getHeader("X-XSRF-Token")).thenReturn("nonce");
        when(session.getAttribute("org.eclipse.kura.locked")).thenReturn(true);
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request, context));
        verify(request, never()).getSession(true);
    }

    @Test void requestMustBeSecureUnlockedAndFromTheSameAuthenticatedSession() throws Exception {
        var request = mock(HttpServletRequest.class);
        var session = mock(HttpSession.class);
        var context = mock(SecurityContext.class);
        when(context.isSecure()).thenReturn(true);
        when(context.getUserPrincipal()).thenReturn(() -> "alice");
        when(request.getSession(false)).thenReturn(session);
        when(session.getAttribute("org.eclipse.kura.user")).thenReturn("alice");
        when(session.getAttribute("org.eclipse.kura.xsrf.token")).thenReturn("nonce");
        when(request.getHeader("X-XSRF-Token")).thenReturn("nonce");
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request,context));
        when(request.isSecure()).thenReturn(true);
        assertEquals("alice",LocalRequest.principal(request,context));
        var permissions = mock(IdentityService.class);
        assertEquals("alice",LocalRequest.permitted(request,context,permissions,"kura.device"));
        doThrow(new SecurityException()).when(permissions).checkPermission(eq("alice"),any(Permission.class));
        assertThrows(SecurityException.class,() -> LocalRequest.permitted(request,context,permissions,"kura.device"));
        assertThrows(SecurityException.class,() -> LocalRequest.permitted(request,context,permissions,"kura.admin"));
        when(session.getAttribute("org.eclipse.kura.locked")).thenReturn(true);
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request,context));
        when(session.getAttribute("org.eclipse.kura.locked")).thenReturn(false);
        when(request.getHeader("X-XSRF-Token")).thenReturn("stale");
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request,context));
        when(request.getHeader("X-XSRF-Token")).thenReturn("nonce");
        when(context.getUserPrincipal()).thenReturn(() -> "other");
        assertThrows(SecurityException.class, () -> LocalRequest.principal(request,context));
        verify(request, never()).getSession(true);
    }

    @Test void featuresRequireBothARegisteredResourceAndItsActualRole() {
        String local = "org.eclipse.kura.management.local.internal.";
        var ui = Set.of(local+"key.KeyResource", local+"configuration.ComponentResource",
                local+"configuration.SnapshotFiles", local+"firewall.FirewallResource", local+"wires.WireWorkspace");
        var roles = mock(SecurityContext.class);
        assertTrue(Features.visible(ui,roles,true).isEmpty());
        when(roles.isUserInRole("kura.admin")).thenReturn(true);
        when(roles.isUserInRole("configuration")).thenReturn(true);
        when(roles.isUserInRole("wires.admin")).thenReturn(true);
        assertEquals(Set.of("wires"), Features.visible(ui,roles,false));
        assertEquals(Set.of("firewall","snapshotFiles","wires"), Features.visible(ui,roles,true));
        when(roles.isSecure()).thenReturn(true);
        assertEquals(Set.of("keys","firewall","snapshotFiles","wires"), Features.visible(ui,roles,true));
        var maintenance = Set.of(local+"configuration.SslResource", local+"maintenance.ScriptResource");
        assertEquals(Set.of("ssl","scripts"),Features.visible(maintenance,roles,true));
        assertTrue(Features.visible(maintenance,roles,false).isEmpty());
        var providers = new java.util.HashSet<>(ui);
        providers.add("org.eclipse.kura.internal.rest.configuration.ConfigurationRestService");
        assertTrue(Features.visible(providers,roles,true).contains("configuration"));
        when(roles.isUserInRole("network.configuration")).thenReturn(true);
        providers.add("org.eclipse.kura.internal.rest.network.configuration.NetworkTransactionRestService");
        assertFalse(Features.visible(providers, roles, true).contains("network"));
        providers.add("org.eclipse.kura.net.transaction.NetworkTransactionService");
        assertTrue(Features.visible(providers, roles, true).contains("network"));
    }

    @Test void smallCommandsDoNotAllowDuplicatesCoercionTrailingDataOrUnboundedFrames() {
        for (String raw : new String[] {"null","{}{}","{\"a\":true,\"a\":false}","{\"a\":[]}","{\"a\":3.1}",
            "{\"a\":-1}","{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{}}}}}}","{\"a\":null}"}) {
            assertThrows(Exception.class, () -> LocalObject.strict(raw, 255));
        }
        assertThrows(Exception.class, () -> LocalObject.strict("{\"x\":\"汉字\"}", 10));
    }
}
