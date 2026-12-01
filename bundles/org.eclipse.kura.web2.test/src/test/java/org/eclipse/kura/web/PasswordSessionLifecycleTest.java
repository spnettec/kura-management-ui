/*******************************************************************************
 * Copyright (c) 2026 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Optional;

import org.eclipse.kura.web.server.GwtPasswordAuthenticationServiceImpl;
import org.eclipse.kura.web.session.Attributes;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtPasswordAuthenticationResult;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

class PasswordSessionLifecycleTest {

    private static final String USER = "session-test";
    private static final String PASSWORD = "fixture-only";

    @Test
    void rejectedCredentialsDoNotAllocateOrRotateASession() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            doThrow(new GwtKuraException("invalid credentials")).when(fixture.users)
                    .authenticateWithPassword(USER, PASSWORD);

            assertEquals("unauthorized", assertThrows(GwtKuraException.class,
                    () -> fixture.authenticate()).getMessage());

            verify(fixture.request, never()).getSession();
            verify(fixture.request, never()).getSession(true);
            verify(fixture.request, never()).changeSessionId();
        }
    }

    @Test
    void disabledPasswordAuthenticationDoesNotAllocateASession() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            assertThrows(GwtKuraException.class, () -> fixture.authenticate());

            verify(fixture.users, never()).authenticateWithPassword(USER, PASSWORD);
            verify(fixture.request, never()).getSession();
            verify(fixture.request, never()).getSession(true);
        }
    }

    @Test
    void validCredentialsCreateOneRotatedSessionWithPasswordChangeLock() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            when(fixture.users.isPasswordChangeRequired(USER)).thenReturn(true);

            assertTrue(fixture.authenticate().isPasswordUpdateRequired());

            var order = inOrder(fixture.users, fixture.request, fixture.session);
            order.verify(fixture.users).authenticateWithPassword(USER, PASSWORD);
            order.verify(fixture.users).isPasswordChangeRequired(USER);
            order.verify(fixture.request).getSession();
            order.verify(fixture.request).changeSessionId();
            order.verify(fixture.session).setAttribute(Attributes.LOCKED.getValue(), true);
            order.verify(fixture.session).setAttribute(Attributes.AUTORIZED_USER.getValue(), USER);
            verify(fixture.session, never()).invalidate();
        }
    }

    @Test
    void endedSessionDoesNotReplaceTheAuthenticationFailure() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            when(fixture.request.getSession(false)).thenReturn(fixture.session);
            doThrow(new IllegalStateException()).when(fixture.session).invalidate();
            when(fixture.users.isPasswordChangeRequired(USER)).thenThrow(new GwtKuraException("identity unavailable"));

            assertEquals("unauthorized", assertThrows(GwtKuraException.class,
                    () -> fixture.authenticate()).getMessage());

            verify(fixture.request, never()).getSession();
            verify(fixture.session).invalidate();
        }
    }

    private static final class Fixture implements AutoCloseable {

        final HttpServletRequest request = mock(HttpServletRequest.class);
        final HttpSession session = mock(HttpSession.class);
        final UserManager users = mock(UserManager.class);
        final MockedStatic<Console> statics;

        Fixture(boolean passwordEnabled) throws Exception {
            Console console = new Console();
            Field userManager = Console.class.getDeclaredField("userManager");
            userManager.setAccessible(true);
            userManager.set(console, this.users);

            ConsoleOptions options = mock(ConsoleOptions.class);
            when(options.isAuthenticationMethodEnabled("Password")).thenReturn(passwordEnabled);
            when(this.users.getCredentialsHash(USER)).thenReturn(Optional.of(17));
            when(this.request.getSession()).thenReturn(this.session);
            when(this.session.getId()).thenReturn("fixture-session");

            this.statics = mockStatic(Console.class, CALLS_REAL_METHODS);
            this.statics.when(Console::instance).thenReturn(console);
            this.statics.when(Console::getConsoleOptions).thenReturn(options);
        }

        GwtPasswordAuthenticationResult authenticate() throws GwtKuraException {
            return new GwtPasswordAuthenticationServiceImpl(this.users, "/admin/console") {
                private static final long serialVersionUID = 1L;

                GwtPasswordAuthenticationResult authenticateRequest()
                        throws GwtKuraException {
                    this.perThreadRequest = new ThreadLocal<>();
                    this.perThreadRequest.set(Fixture.this.request);
                    try {
                        return authenticate(USER, PASSWORD);
                    } finally {
                        this.perThreadRequest.remove();
                    }
                }
            }.authenticateRequest();
        }

        @Override
        public void close() {
            this.statics.close();
        }
    }
}
