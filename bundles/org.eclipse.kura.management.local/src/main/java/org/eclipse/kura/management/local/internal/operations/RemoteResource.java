// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.management.RemoteManagementService;
import org.eclipse.kura.management.local.remote.AgentInstallation;
import org.eclipse.kura.management.local.remote.PublicIdentity;
import org.eclipse.kura.management.local.remote.RemoteIdentityRequestContext;
import org.eclipse.kura.management.local.remote.RemoteIdentityStore;
import org.eclipse.kura.management.local.remote.RemoteRenewalJournal;
import org.eclipse.kura.management.local.remote.RemoteRenewalService;
import org.eclipse.kura.system.SystemService;

import com.google.gson.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;

/** Local management only. Uses the same storage, operation records and bridge as the legacy transport. */
@Path("/local/v1/remote")
@Produces(MediaType.APPLICATION_JSON)
public final class RemoteResource {
    IdentityService identities;
    SystemService system;
    volatile RemoteManagementService bridge;
    private final Semaphore gate = new Semaphore(1);

    static java.nio.file.Path directory(String raw, String legacy) {
        if (raw == null || raw.isBlank()) throw new Rejected(503,"DATA_DIRECTORY");
        var root = java.nio.file.Path.of(raw).normalize();
        if (!root.isAbsolute() || legacy != null && !legacy.isBlank()
                && !root.equals(java.nio.file.Path.of(legacy).normalize())) throw new Rejected(503,"DATA_DIRECTORY");
        return root;
    }

    static final class Stores {
        final RemoteIdentityStore identities;
        final RemoteIdentityRequestContext context;
        final RemoteRenewalService renewals;
        Stores(java.nio.file.Path folder, RemoteManagementService agent, String operator) {
            identities = new RemoteIdentityStore(folder.resolve("management-enrollment"));
            context = new RemoteIdentityRequestContext(folder);
            renewals = new RemoteRenewalService(identities, new RemoteRenewalJournal(folder.resolve("management-renewals")),
                    () -> present(agent), operator);
        }
    }
    private Stores stores(String user, RemoteManagementService agent) {
        return new Stores(directory(system.getKuraDataDirectory(),System.getProperty("kura.data")),agent,user);
    }
    private static void installed() {
        if (!AgentInstallation.isInstalled()) throw new Rejected(503,"AGENT_NOT_INSTALLED");
    }

    static String uuid(String value) {
        require(value != null && value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"));
        return value;
    }
    private static String stage(JsonObject json) {
        String digest = id(json,"stage");
        require(digest.matches("[0-9a-f]{64}"));
        return digest;
    }
    static Map<String,Object> project(Map<String,String> source, boolean enrollment) {
        Map<String,Object> result = new LinkedHashMap<>();
        for (String key : enrollment ? Set.of("bound","legacyIdentity","recoveryRequired","canEnroll")
                : Set.of("bound","enabled","recoveryRequired","canControl")) {
            String v = source.get(key);
            if (!"false".equals(v) && !"true".equals(v)) throw new Rejected(502,"PROTOCOL_MISMATCH");
            result.put(key,Boolean.valueOf(v));
        }
        if (!enrollment) {
            for (String key : Set.of("revision","connectionState","endpoint","gatewayId","bindingGeneration")) {
                String v = source.get(key);
                if (v != null && v.length() <= 512) result.put(key,v);
            }
            result.put("activeRequests",Integer.parseInt(source.get("activeRequests")));
        } else {
            int count = 0;
            for (String key : Set.of("acceptedRequestId","acceptedStageSha256","clientCertificateSha256")) {
                String value = source.get(key);
                if (value == null) continue;
                if (key.equals("acceptedRequestId")) uuid(value);
                else require(value.matches("[0-9a-f]{64}"));
                result.put(key,value);
                count++;
            }
            boolean bound = (boolean)result.get("bound"), legacy = (boolean)result.get("legacyIdentity");
            boolean recovery = (boolean)result.get("recoveryRequired");
            if (count != 0 && count != 3 || (boolean)result.get("canEnroll") && (bound || legacy || recovery)
                    || !recovery && (bound && !legacy && count != 3 || !bound && count != 0)) {
                throw new Rejected(502,"PROTOCOL_MISMATCH");
            }
        }
        return result;
    }

    @GET @Path("status")
    public Response status(@Context HttpServletRequest req, @Context SecurityContext sec) {
        return run(req,sec,identities,ADMIN,null,user -> {
            installed();
            var agent = bridge;
            var value = new LinkedHashMap<String,Object>();
            value.put("installed",true);
            value.put("bridge",agent != null);
            if (agent != null) {
                try { value.put("status",project(agent.getStatus(),false)); } catch (Exception e) { value.put("status",null); }
                try { value.put("enrollment",project(agent.getEnrollmentStatus(),true)); }
                catch (Exception e) { value.put("enrollment",null); }
                try { value.put("eligibility",stores(user,agent).renewals.status(null)); }
                catch (Exception e) { value.put("eligibility",null); }
            }
            return value;
        });
    }

    @GET @Path("requests")
    public Response requests(@Context HttpServletRequest req, @Context SecurityContext sec) {
        return run(req,sec,identities,ADMIN,null,user -> {
            installed();
            var store = stores(user,bridge);
            Map<String,Object> data = new LinkedHashMap<>();
            data.put("context",store.context.read());
            data.put("requests",store.identities.list().stream().map(PublicIdentity::getProperties).toList());
            data.put("renewals",store.renewals.list());
            return data;
        });
    }

    @GET @Path("renewal")
    public Response renewal(@Context HttpServletRequest req, @Context SecurityContext sec,
            @QueryParam("operation") String operation) {
        return run(req,sec,identities,ADMIN,null,user -> stores(user,bridge).renewals.status(uuid(operation)));
    }

    @POST @Path("action") @Consumes(MediaType.APPLICATION_JSON)
    public Response action(@Context HttpServletRequest req, @Context SecurityContext sec, String body) {
        return run(req,sec,identities,ADMIN,"REMOTE_MANAGEMENT",user -> {
            installed();
            if (!gate.tryAcquire()) throw new Rejected(429,"BUSY");
            try {
                var agent = bridge;
                return submit(parse(body,512 * 1024),user,agent,stores(user,agent));
            } catch (RemoteManagementService.Failure failure) {
                throw switch (failure.getReason()) {
                    case INVALID_ARGUMENT -> new Rejected(400,"INVALID_ARGUMENT");
                    case FORBIDDEN -> new Rejected(403,"FORBIDDEN");
                    case CONFLICT -> new Rejected(409,"CONFLICT");
                    case UNSUPPORTED -> new Rejected(422,"UNSUPPORTED");
                    default -> new Rejected(503,"RESULT_UNKNOWN");
                };
            } catch (java.security.GeneralSecurityException invalid) {
                throw new Rejected(422,"CERTIFICATE_INVALID");
            } finally { gate.release(); }
        });
    }

    static Object submit(JsonObject input, String user, RemoteManagementService agent, Stores store) throws Exception {
        String action = id(input,"action");
        if ("enable".equals(action)) {
            keys(input,"action","revision","enabled");
            return project(present(agent).setEnabled(uuid(id(input,"revision")),bool(input,"enabled")),false);
        }
        String context = uuid(id(input,"context"));
        String request = uuid(id(input,"request"));
        if ("associate".equals(action)) {
            keys(input,"action","context","request","gateway","publicKeySha256");
            String gateway = id(input,"gateway");
            String fingerprint = id(input,"publicKeySha256");
            require(fingerprint.matches("[0-9a-f]{64}"));
            // Older Web2 requests can predate the correlation file. Check the exact local public
            // record before creating that file. Never change an existing namespace or issue a key.
            if (store.context.read() != null || store.identities.list().stream().noneMatch(identity ->
                    request.equals(identity.getRequestId()) && gateway.equals(identity.getGatewayId())
                    && fingerprint.equals(identity.getPublicKeySha256()) && identity.getCsrPem() != null
                    && !"RECOVERY_REQUIRED".equals(identity.getStageState()))) {
                throw new Rejected(409,"CONFLICT");
            }
            return Map.of("context",store.context.requireOrCreate(context),"request",request);
        }
        if ("prepare".equals(action)) {
            keys(input,"action","context","request","gateway");
            String gateway = id(input,"gateway");
            require(gateway.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}"));
            store.context.requireOrCreate(context);
            return store.identities.prepare(request,gateway).getProperties();
        }
        if (!context.equals(store.context.read())) throw new Rejected(409,"CONFLICT");
        return switch (action) {
            case "stage" -> {
                keys(input,"action","context","request","endpoint","client","issuer","console");
                yield store.identities.stageCertificates(request,string(input,"endpoint"),string(input,"client"),
                        string(input,"issuer"),string(input,"console")).getProperties();
            }
            case "bind" -> {
                keys(input,"action","context","request","stage","revision");
                String sha = stage(input);
                var staged = store.identities.staged(request,sha);
                var result = project(present(agent).bindIdentity(uuid(id(input,"revision")),request,sha,user),true);
                if (!Boolean.TRUE.equals(result.get("bound")) || !Boolean.FALSE.equals(result.get("legacyIdentity"))
                        || !Boolean.FALSE.equals(result.get("recoveryRequired"))
                        || !request.equals(result.get("acceptedRequestId")) || !sha.equals(result.get("acceptedStageSha256"))
                        || !staged.getClientCertificateSha256().equals(result.get("clientCertificateSha256"))) {
                    throw new Rejected(503,"RESULT_UNKNOWN");
                }
                yield result;
            }
            case "review" -> {
                keys(input,"action","context","request","stage","receipt");
                yield store.renewals.review(request,stage(input),string(input,"receipt"));
            }
            case "renew" -> {
                keys(input,"action","context","request","stage","receipt","operation","revision","previous");
                yield store.renewals.submit(uuid(id(input,"operation")),uuid(id(input,"revision")),id(input,"previous"),
                        request,stage(input),string(input,"receipt"));
            }
            default -> throw new IllegalArgumentException();
        };
    }
}
