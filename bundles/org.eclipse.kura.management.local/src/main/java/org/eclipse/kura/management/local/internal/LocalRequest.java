/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal;

import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Additional session-only boundary for operations that must never use an alternative REST credential. */
public final class LocalRequest {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Logger AUDIT = LoggerFactory.getLogger("AuditLogger");
    // Set on this servlet request by Core's IncomingPortCheckFilter, never taken from HTTP headers.
    private static final String HTTP_SESSION_PORT = "org.eclipse.kura.rest.http.session.port";

    private LocalRequest() {}

    // Core's session provider has already validated credentials, inactivity and
    // the XSRF token. Require the exact same session and principal here as well.
    public static String principal(HttpServletRequest request, SecurityContext context) {
        if (request == null || context == null || request.isSecure() != context.isSecure()
                || (!request.isSecure() && !Integer.valueOf(request.getLocalPort()).equals(request.getAttribute(HTTP_SESSION_PORT)))
                || context.getUserPrincipal() == null) { throw new SecurityException(); }
        var session = request.getSession(false);
        String name = context.getUserPrincipal().getName();
        String token = request.getHeader("X-XSRF-Token");
        if (session == null || name == null || name.isBlank() || name.length() > 128
                || name.codePoints().anyMatch(Character::isISOControl)
                || !name.equals(session.getAttribute("org.eclipse.kura.user"))
                || Boolean.TRUE.equals(session.getAttribute("org.eclipse.kura.locked"))
                || token == null || token.isBlank() || !token.equals(session.getAttribute("org.eclipse.kura.xsrf.token"))) {
            throw new SecurityException();
        }
        return name;
    }

    // REST roles acquire a "rest." prefix in Core. Web2 permissions like kura.device
    // are native Kura permissions and must be checked through IdentityService.
    public static boolean allowed(IdentityService identities, String user, String permission) {
        try { identities.checkPermission(user, new Permission(permission)); return true; }
        catch (Exception denied) { return false; }
    }

    public static String permitted(HttpServletRequest request, SecurityContext context,
            IdentityService identities, String permission) {
        String user = principal(request,context);
        if (!allowed(identities,user,permission) &&
                ("kura.admin".equals(permission) || !allowed(identities,user,"kura.admin"))) throw new SecurityException();
        return user;
    }

    public static Response json(int status, Object value) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff").entity(JSON.toJson(value)).build();
    }

    public static Response error(int status, String code) {
        return json(status, Map.of("error", code));
    }

    /** Parameters are from code or verified session metadata, never a request payload. */
    public static void audit(String principal, String action, String outcome) {
        AUDIT.info("Local management user={} operation={} result={}", principal, action, outcome);
    }
}
