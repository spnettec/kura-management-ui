/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.POST;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.metatype.OCD;

/** Directory and single-member projections only. Core owns decryption, delta replay and rollback. */
@Path("/local/v1/snapshot")
@Produces(MediaType.APPLICATION_JSON)
public final class SnapshotResource {
    ConfigurationService configuration;
    volatile SnapshotReader projection;
    IdentityService identities;
    // Never retain historical configuration objects, decrypted values or a second snapshot database.
    private final Semaphore reading = new Semaphore(1);

    @GET @RolesAllowed("configuration")
    public Response snapshot(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("id") long id, @QueryParam("pid") String pid, @QueryParam("locale") String locale,
            @QueryParam("page") int page, @QueryParam("field") String field) {
        try { principal(request, security); }
        catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        if (id < 0 || pid != null && (!ComponentResource.valid(pid) || !"zh".equals(locale) && !"en".equals(locale))
                || field != null && (field.length() > 512 || pid == null)) { return error(400, "INVALID_ARGUMENT"); }
        if (!reading.tryAcquire()) { return error(429, "BUSY"); }
        try {
            if (!configuration.getSnapshots().contains(id)) { return error(404, "NOT_FOUND"); }
            if (pid == null) {
                var members = directory(id);
                if (members.isEmpty()) { return error(503, "READ_FAILED"); }
                var pids = members.stream().filter(ComponentResource::valid).distinct().sorted().toList();
                return json(200, Map.of("id", id, "pids", pids));
            }
            var component = member(id, pid).orElse(null);
            if (component == null || !pid.equals(component.getPid())) { return error(404, "NOT_FOUND"); }
            var source = withMetadata(component);
            var view = ConfigurationView.read(source, locale, page, field, configuration);
            view.addProperty("currentMetadata", source != component);
            for (var property : view.getAsJsonArray("properties")) {
                property.getAsJsonObject().addProperty("editable", false);
            }
            view.addProperty("snapshot", id);
            view.addProperty("writable", false);
            view.addProperty("updateEnabled", false);
            return json(200, view);
        } catch (ConfigurationView.Rejected rejected) { return error(422, rejected.code); }
        catch (Exception failure) { return error(503, "READ_FAILED"); }
        finally { reading.release(); }
    }

    List<String> directory(long id) throws KuraException {
        var reader = projection;
        if (reader != null && reader.handles(configuration)) { return reader.pids(id); }
        return configuration.getSnapshot(id).stream().map(ComponentConfiguration::getPid).toList();
    }

    Optional<ComponentConfiguration> member(long id, String pid) throws KuraException {
        var reader = projection;
        if (reader != null && reader.handles(configuration)) { return reader.component(id, pid); }
        return configuration.getSnapshot(id).stream().filter(c -> pid.equals(c.getPid())).findFirst();
    }

    // Historical XML generally has no OCD. Never mix in a live value or infer a type
    // from unclassified bytes. Reuse only a compatible, currently installed schema.
    ComponentConfiguration withMetadata(ComponentConfiguration stored) {
        if (stored.getDefinition() != null) { return stored; }
        try {
            var schema = configuration.getComponentConfiguration(stored.getPid());
            if (schema == null || schema.getDefinition() == null || !stored.getPid().equals(schema.getPid())
                    || !Objects.equals(stored.getConfigurationProperties().get("service.factoryPid"),
                            schema.getConfigurationProperties().get("service.factoryPid"))) {
                return stored;
            }
            return new ComponentConfiguration() {
                @Override public String getPid() { return stored.getPid(); }
                @Override public OCD getDefinition() { return schema.getDefinition(); }
                @Override public OCD getLocalizedDefinition(String locale) { return schema.getLocalizedDefinition(locale); }
                @Override public Map<String, Object> getConfigurationProperties() { return stored.getConfigurationProperties(); }
            };
        } catch (Exception missing) { return stored; }
    }

    // The v2 unconditional rollback endpoint has no expected-latest parameter.
    // The Core service serializes snapshot, saveSnapshot and rollback on this
    // same service instance. Keep the comparison and the single call together.
    @POST @Path("save") @RolesAllowed("configuration")
    public Response save(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("expectedLatest") Long expected) {
        return change(request, security, expected, null);
    }

    @POST @Path("rollback") @RolesAllowed("configuration")
    public Response rollback(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("expectedLatest") Long expected, @QueryParam("id") Long id) {
        if (id == null || id < 0) { return error(400, "INVALID_ARGUMENT"); }
        return change(request, security, expected, id);
    }

    private Response change(HttpServletRequest request, SecurityContext security, Long expected, Long rollback) {
        String user;
        try {
            user = principal(request, security);
            identities.checkPermission(user, new Permission("kura.admin"));
        } catch (Exception denied) { return error(403, "FORBIDDEN"); }
        if (expected == null || expected < 0 || rollback != null && rollback >= expected) {
            return error(400, "INVALID_ARGUMENT");
        }
        String action = rollback == null ? "snapshot.save" : "snapshot.rollback";
        boolean started = false;
        try {
            long id;
            synchronized (configuration) {
                var ids = configuration.getSnapshots();
                if (ids.stream().mapToLong(Long::longValue).max().orElse(0) != expected) {
                    audit(user, action, "conflict");
                    return error(409, "CONFLICT");
                }
                if (rollback != null && !ids.contains(rollback)) { return error(404, "NOT_FOUND"); }
                started = true;
                if (rollback == null) {
                    id = configuration.snapshot();
                    if (id <= expected) { throw new IllegalStateException(); }
                } else {
                    configuration.rollback(rollback);
                    id = rollback;
                }
            }
            audit(user, action, "completed-" + id);
            return json(200, Map.of("id", String.valueOf(id), "previous", String.valueOf(expected),
                    "action", rollback == null ? "save" : "rollback"));
        } catch (Exception e) {
            String code = started ? "OUTCOME_UNKNOWN" : "READ_FAILED";
            audit(user, action, code);
            return error(503, code);
        }
    }
}
