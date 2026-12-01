/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.session;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.eclipse.kura.audit.AuditContext;
import org.eclipse.kura.web.Console;
import org.eclipse.kura.web.ConsoleOptions;
import org.eclipse.kura.web.UserManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

class ForcedPasswordSessionPolicyTest {

    private static final String[] EVENT_PATHS = { "/admin/denali/event", "/admin/sse", "/sse" };

    @Test
    void builtInAuthenticationRoutesDoNotAllocateSessions() throws Exception {
        try (Fixture f = new Fixture(false)) {
            for (String path : new String[] { "/admin/auth", "/admin/login/password", "/admin/login/cert" }) {
                assertTrue(f.allow(path), path);
            }
            verify(f.request, never()).getSession();
            verify(f.request, never()).getSession(anyBoolean());
        }
    }

    @Test
    void lockedAuthenticatedSessionCannotReadManagementOrEventStreams() throws Exception {
        try (Fixture f = new Fixture(true)) {
            for (String path : new String[] { "/admin/denali/status", "/admin/denali/remoteManagement",
                    "/admin/denali/event", "/admin/sse", "/sse" }) {
                assertFalse(f.allow(path), path);
                verify(f.response).sendError(401);
                clearInvocations(f.response);
            }
        }
    }

    @Test
    void lockedSessionCanStillObtainTokenAndChangePassword() throws Exception {
        try (Fixture f = new Fixture(true)) {
            assertTrue(f.allow("/admin/login/xsrf"));
            assertTrue(f.allow("/admin/login/session"));
            verify(f.response, never()).sendError(401);
        }
    }

    @Test
    void unlockedEventsDoNotExtendIdleSessionLifetime() throws Exception {
        try (Fixture f = new Fixture(false)) {
            for (String path : EVENT_PATHS) {
                assertTrue(f.allow(path), path);
            }
            verify(f.session, never()).setAttribute(anyString(), any());
            assertTrue(f.allow("/admin/denali/status"));
        }
    }

    @Test
    void changedCredentialsCannotUseAnUnlockedEventSession() throws Exception {
        try (Fixture f = new Fixture(false)) {
            when(f.userManager.getCredentialsHash("admin")).thenReturn(Optional.of(18));
            for (String path : EVENT_PATHS) {
                assertFalse(f.allow(path), path);
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        final HttpServletRequest request = mock(HttpServletRequest.class);
        final HttpServletResponse response = mock(HttpServletResponse.class);
        final HttpSession session = mock(HttpSession.class);
        final UserManager userManager = mock(UserManager.class);
        final MockedStatic<Console> statics;
        final SecurityHandler handler;

        Fixture(boolean locked) throws Exception {
            Method factory = Console.class.getDeclaredMethod("createSessionHandlerChain");
            factory.setAccessible(true);
            this.handler = (SecurityHandler) factory.invoke(new Console());
            Console console = mock(Console.class);
            ConsoleOptions options = mock(ConsoleOptions.class);
            this.statics = mockStatic(Console.class);
            this.statics.when(Console::instance).thenReturn(console);
            this.statics.when(Console::getConsoleOptions).thenReturn(options);
            when(options.isPortAllowed(443)).thenReturn(true);
            when(console.initAuditContext(this.request)).thenReturn(AuditContext.currentOrInternal());
            when(console.getUserManager()).thenReturn(this.userManager);
            when(this.userManager.getCredentialsHash("admin")).thenReturn(Optional.of(17));
            Map<String, Object> attributes = new HashMap<>();
            attributes.put(Attributes.AUTORIZED_USER.getValue(), "admin");
            attributes.put(Attributes.CREDENTIALS_HASH.getValue(), Optional.of(17));
            if (locked) {
                attributes.put(Attributes.LOCKED.getValue(), Boolean.TRUE);
            }
            when(this.session.getAttribute(anyString())).thenAnswer(i -> attributes.get(i.getArgument(0)));
            when(this.session.isNew()).thenReturn(true);
            when(this.request.getSession(false)).thenReturn(this.session);
            when(this.request.getLocalPort()).thenReturn(443);
        }

        boolean allow(String path) throws Exception {
            when(this.request.getRequestURI()).thenReturn(path);
            return this.handler.handleSecurity(this.request, this.response);
        }

        @Override
        public void close() {
            this.statics.close();
        }
    }
}
