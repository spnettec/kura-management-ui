/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.key.GatewayKeyProtocol.keys;
import static org.eclipse.kura.management.local.internal.key.GatewayKeyProtocol.string;
import com.google.gson.JsonObject;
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
import java.util.Map;
import org.eclipse.kura.management.local.GatewayKeyHandoffRequest;
import org.eclipse.kura.management.local.GatewayKeyHandoffService;
import org.eclipse.kura.management.local.GatewayKeyService;
import org.eclipse.kura.management.local.KeyException;

/** Request IDs are fixed by the caller before any write. Reads never dispatch a second attempt. */
@Path("/local/v1/keys")
@Produces(MediaType.APPLICATION_JSON)
public final class KeyResource {
    GatewayKeyService backup;
    GatewayKeyHandoffService handoff;

    @GET @Path("status") @RolesAllowed("kura.admin")
    public Response status(@Context HttpServletRequest request, @Context SecurityContext security) {
        return invoke(request, security, "status", "{}");
    }

    // A closed list of actions and a field allowlist, never a pass-through to
    // the privileged endpoint. IDs, tokens and encrypted documents stay out of URLs.
    @POST @Path("{action}") @RolesAllowed("kura.admin") @Consumes(MediaType.APPLICATION_JSON)
    public Response action(@Context HttpServletRequest request, @Context SecurityContext security,
            @PathParam("action") String action, String body) {
        return invoke(request, security, action, body);
    }

    private Response invoke(HttpServletRequest request, SecurityContext security, String action, String body) {
        // Match Web2 GatewayKeyRpc. The gateway master-key workflow always requires TLS.
        if (request == null || !request.isSecure()) { return error(403, "FORBIDDEN"); }
        String user;
        try { user = principal(request, security); }
        catch (SecurityException e) { return error(403, "FORBIDDEN"); }
        JsonObject args;
        try { args = GatewayKeyProtocol.strict(body, 96 * 1024); }
        catch (Exception e) { return error(400, "INVALID_ARGUMENT"); }
        try {
            Request call = bind(action, args);
            try {
                Object result = call.run(user);
                audit(user, "key." + action, "response");
                return json(200, result);
            } catch (KeyException e) {
                audit(user, "key." + action, e.reason.name());
                return switch (e.reason) {
                    case ILLEGAL_ACCESS -> error(403, "FORBIDDEN");
                    case ILLEGAL_ARGUMENT -> error(400, "INVALID_ARGUMENT");
                    default -> error(503, "UNAVAILABLE");
                };
            } catch (RuntimeException e) {
                audit(user, "key." + action, "unknown");
                return error(503, "OUTCOME_UNKNOWN");
            }
        } catch (IllegalArgumentException e) {
            return error(400, "INVALID_ARGUMENT");
        } finally {
            args.remove("passphrase");
            args.remove("backup");
        }
    }

    interface Request { Object run(String user) throws KeyException; }

    Request bind(String action, JsonObject args) {
        return switch (action) {
        case "status" -> { keys(args); yield backup::getStatus; }
        case "recovery" -> { keys(args); yield backup::getRecoveryInfo; }
        case "operations" -> { keys(args); yield backup::listOperations; }
        case "operation" -> { String id = id(args); yield user -> backup.getOperation(user, id); }
        case "create" -> {
            keys(args, "id", "passphrase");
            String id = string(args, "id"), passphrase = string(args, "passphrase");
            yield user -> backup.createBackup(user, id, passphrase);
        }
        case "inspect" -> {
            keys(args, "backup", "passphrase");
            String file = string(args, "backup"), passphrase = string(args, "passphrase");
            yield user -> backup.inspectBackup(user, file, passphrase);
        }
        case "restore" -> {
            keys(args, "id", "backup", "passphrase", "expectedKeySha256");
            String id = string(args, "id"), file = string(args, "backup"), secret = string(args, "passphrase");
            String digest = string(args, "expectedKeySha256");
            yield user -> backup.restoreBackup(user, id, file, secret, digest);
        }
        case "admissions" -> { keys(args); yield backup::listAdmissions; }
        case "close" -> {
            keys(args, "kind", "id");
            String kind = string(args, "kind"), id = string(args, "id");
            yield user -> { backup.closeAdmission(user, kind, id); return Map.of("closed", true); };
        }
        case "archives" -> {
            keys(args, "cursor");
            String cursor = string(args, "cursor");
            yield user -> backup.listArchives(user, cursor);
        }
        case "archive" -> {
            keys(args, "kind", "id");
            String kind = string(args, "kind"), id = string(args, "id");
            yield user -> backup.getArchive(user, kind, id);
        }
        case "archive-record" -> {
            keys(args, "kind", "id", "reviewSha256", "continueMetadata");
            String kind = string(args, "kind"), id = string(args, "id"), review = string(args, "reviewSha256");
            if (!args.get("continueMetadata").isJsonPrimitive()
                    || !args.getAsJsonPrimitive("continueMetadata").isBoolean()) { throw new IllegalArgumentException(); }
            boolean more = args.get("continueMetadata").getAsBoolean();
            yield user -> backup.archiveRecord(user, kind, id, review, more);
        }
        case "source" -> { keys(args); yield handoff::getGenerationSource; }
        case "prepare" -> {
            keys(args, "id", "key", "ring", "passphrase");
            String id = string(args, "id"), key = string(args, "key"), ring = string(args, "ring");
            String passphrase = string(args, "passphrase");
            yield user -> handoff.prepareGeneration(user, id, key, ring.isEmpty() ? null : ring, passphrase);
        }
        case "verify" -> {
            keys(args, "id", "preparation", "ring", "backup", "passphrase");
            String id = string(args, "id"), file = string(args, "backup"), secret = string(args, "passphrase");
            String original = string(args, "preparation"), ring = string(args, "ring");
            yield user -> handoff.verifyGenerationBackup(user, id, original, ring, file, secret);
        }
        case "generation" -> { String id = id(args); yield user -> handoff.getGenerationOperation(user, id); }
        case "generations" -> { keys(args); yield handoff::listGenerationOperations; }
        case "plan" -> {
            keys(args, "preparation", "verification", "ring");
            String first = string(args, "preparation"), next = string(args, "verification"), ring = string(args, "ring");
            yield user -> handoff.getPublicationPlan(user, first, next, ring);
        }
        case "issue" -> {
            keys(args, "handoffId", "preparationId", "verificationId", "publicationId", "startOperationId",
                    "ringSha256", "cohortSha256");
            var input = new GatewayKeyHandoffRequest();
            input.handoffId = string(args, "handoffId");
            input.preparationId = string(args, "preparationId");
            input.verificationId = string(args, "verificationId");
            input.publicationId = string(args, "publicationId");
            input.startOperationId = string(args, "startOperationId");
            input.ringSha256 = string(args, "ringSha256");
            input.cohortSha256 = string(args, "cohortSha256");
            yield user -> handoff.createHandoff(user, input);
        }
        case "handoff" -> { String id = id(args); yield user -> handoff.getHandoff(user, id); }
        case "token" -> { String id = id(args); yield user -> handoff.getHandoffToken(user, id); }
        case "handoffs" -> { keys(args); yield handoff::listHandoffs; }
        default -> throw new IllegalArgumentException();
        };
    }

    private static String id(JsonObject args) {
        keys(args, "id");
        return string(args, "id");
    }
}
