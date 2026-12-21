/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.firewall;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.eclipse.kura.management.local.internal.LocalObject;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionService;

@Path("/local/v1/firewall")
@Produces(MediaType.APPLICATION_JSON)
public final class FirewallResource {
    private static final String SESSION = FirewallOperation.class.getName();
    FirewallTransactionService transactions;
    IdentityService identities;

    @GET @RolesAllowed("kura.admin")
    public Response view(@Context HttpServletRequest request, @Context SecurityContext context) {
        try { return json(200, state(request, context).read(transactions)); }
        catch (SecurityException e) { return error(403, "FORBIDDEN"); }
        catch (Exception e) { return error(503, "UNAVAILABLE"); }
    }

    @POST @Path("{action}") @RolesAllowed("kura.admin") @Consumes(MediaType.APPLICATION_JSON)
    public Response change(@Context HttpServletRequest request, @Context SecurityContext context,
            @PathParam("action") String action, String body) {
        try {
            var current = state(request, context);
            var args = LocalObject.strict(body, 8192);
            var result = switch (action) {
                case "prepare" -> current.prepare(transactions, args);
                case "outcome" -> {
                    FirewallDraft.exact(args, "requestId");
                    yield current.outcome(transactions, FirewallDraft.text(args, "requestId"));
                }
                case "confirm", "rollback" -> current.finish(transactions, args, "confirm".equals(action));
                default -> throw new IllegalArgumentException();
            };
            audit(current.user, "firewall." + action + "." + result.requestId(), result.state());
            return json(200, result);
        } catch (SecurityException e) { return error(403, "FORBIDDEN"); }
        catch (IllegalStateException e) { return error(409, "CONFLICT"); }
        catch (Exception e) { return error(400, "INVALID_ARGUMENT"); }
    }

    private FirewallOperation state(HttpServletRequest request, SecurityContext context) {
        String user = principal(request, context);
        try { identities.checkPermission(user, new Permission("kura.admin")); }
        catch (Exception denied) { throw new SecurityException(); }
        var session = request.getSession(false);
        synchronized (session) {
            if (session.getAttribute(SESSION) instanceof FirewallOperation current && current.user.equals(user)) {
                return current;
            }
            var current = new FirewallOperation(user);
            session.setAttribute(SESSION, current);
            return current;
        }
    }
}
