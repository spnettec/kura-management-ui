/*******************************************************************************
 * Copyright (c) 2019, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.web.session;

import java.io.IOException;
import java.util.Objects;

import org.eclipse.kura.audit.AuditContext;
import org.eclipse.kura.web.Console;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.servlet.context.ServletContextHelper;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public class HttpServletContextHelper extends ServletContextHelper {

    private final SecurityHandler securityHandler;

    public HttpServletContextHelper(SecurityHandler securityHandler) {
        super(FrameworkUtil.getBundle(HttpServletContextHelper.class));

        Objects.requireNonNull(securityHandler);
        this.securityHandler = securityHandler;
    }

    @Override
    public boolean handleSecurity(HttpServletRequest request, HttpServletResponse response) throws IOException {

        try (final AuditContext.Scope scope = AuditContext.openScope(Console.instance().initAuditContext(request))) {
            if (handleSecurityInternal(request, response)) {
                return true;
            }
            Console.invalidateExistingSession(request);
            return false;
        }
    }

    private boolean handleSecurityInternal(final HttpServletRequest request, final HttpServletResponse response) {
        try {
            return this.securityHandler.handleSecurity(request, response);
        } catch (final Exception e) {
            return false;
        }
    }

}
