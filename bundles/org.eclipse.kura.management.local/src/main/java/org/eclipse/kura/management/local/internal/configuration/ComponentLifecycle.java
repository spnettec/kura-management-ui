/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.util.*;
import java.util.concurrent.Semaphore;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ConfigurationOperationReceiptService;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.driver.descriptor.DriverDescriptorService;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.eclipse.kura.management.local.internal.BundleLabels;
import org.eclipse.kura.wire.graph.WireComponentDefinitionService;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.runtime.ServiceComponentRuntime;

/** One admin session, one preview and one named Core dispatch for the whole change. */
@Path("/local/v1/components")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed("kura.admin")
public final class ComponentLifecycle {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    IdentityService identities;
    ConfigurationService configuration;
    ConfigurationRevisionService revisions;
    ConfigurationOperationReceiptService receipts;
    ServiceComponentRuntime runtime;
    volatile WireComponentDefinitionService wireTypes;
    volatile DriverDescriptorService driverTypes;
    BundleContext context;
    private final Semaphore writing = new Semaphore(1);

    void activate(BundleContext ctx) { this.context = ctx; }

    String admin(HttpServletRequest request, SecurityContext context) {
        String name = principal(request, context);
        try { identities.checkPermission(name, new Permission("kura.admin")); }
        catch (Exception denied) { throw new SecurityException(); }
        return name;
    }

    @GET @Path("catalog")
    public Response catalog(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("locale") String locale, @QueryParam("scope") String scope) {
        try {
            admin(request, context);
            if (scope != null && !"services".equals(scope)) return error(400, "INVALID_ARGUMENT");
            if (locale != null && !BundleLabels.supported(locale)) return error(400, "INVALID_ARGUMENT");
            var catalog = new FactoryCatalog(this);
            var choices = catalog.choices(scope != null);
            var result = new LinkedHashMap<>(catalog.describe(choices, scope != null));
            if (locale != null) result.put("labels", new ServiceDirectory(configuration, locale).factoryLabels(choices));
            return json(200, result);
        } catch (Exception ex) { return failure(ex); }
    }

    @GET @Path("services")
    public Response services(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("locale") String locale) {
        try {
            admin(request, context);
            if (!BundleLabels.supported(locale)) return error(400, "INVALID_ARGUMENT");
            var directory = new ServiceDirectory(configuration, locale);
            return json(200, Map.of("items", directory.items(new FactoryCatalog(this, true)), "locale", locale));
        } catch (Exception ex) { return failure(ex); }
    }

    @GET @Path("receipt")
    public Response result(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("id") String id) {
        try { return receipt(receipts, admin(request, context), id); }
        catch (Exception ex) { return failure(ex); }
    }

    record Command(String action, String pid, String factory, String name, String description, String driver,
            Integer inputs, Integer outputs, Double x, Double y, String graphRevision) {}

    @POST @Path("change") @Consumes(MediaType.APPLICATION_JSON)
    public Response change(@Context HttpServletRequest request, @Context SecurityContext context,
            @HeaderParam("X-Operation-Id") String id, @HeaderParam("X-Preview") String expected, String body) {
        String user;
        try { user = admin(request, context); }
        catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        if (body == null || body.length() > 16384) return error(400, "INVALID_ARGUMENT");
        if (!writing.tryAcquire()) return error(429, "BUSY");
        try {
            var command = parseCommand(body);
            var plan = prepare(command, new FactoryCatalog(this));
            return plan.finish(user, body, id, expected, null, receipts);
        } catch (Exception ex) {
            audit(user, "components.change", "rejected");
            return failure(ex);
        } finally { writing.release(); }
    }

    static Command parseCommand(String body) {
        var json = WireDocument.parse(body);
        for (var entry : json.entrySet()) {
            var value = entry.getValue();
            check(value.isJsonPrimitive(), "INVALID_ARGUMENT");
            var primitive = value.getAsJsonPrimitive();
            check(switch (entry.getKey()) {
                case "action", "pid", "factory", "name", "description", "driver", "graphRevision" ->
                    primitive.isString() && LegacySnapshot.encodable(primitive.getAsString());
                case "inputs", "outputs" -> primitive.isNumber() && primitive.getAsString().matches("[0-9]{1,4}");
                case "x", "y" -> primitive.isNumber() && Double.isFinite(primitive.getAsDouble());
                default -> false;
            }, "INVALID_ARGUMENT");
        }
        return JSON.fromJson(json, Command.class);
    }

    static boolean newId(String pid) {
        return ComponentResource.valid(pid) && pid.equals(pid.trim()) && !pid.startsWith(".")
                && !pid.startsWith("org.eclipse.kura.") && pid.matches("[\\p{L}\\p{N}._:@ -]{1,128}");
    }

    ChangePlan prepare(Command c, FactoryCatalog catalog) throws KuraException {
        check(ComponentResource.valid(c.pid()) && !GRAPH.equals(c.pid()), "INVALID_PID");
        check(Set.of("create", "delete", "place", "createPlaced", "detach").contains(c.action()), "INVALID_ARGUMENT");
        boolean create = c.action().equals("create") || c.action().equals("createPlaced");
        boolean place = c.action().equals("place") || c.action().equals("createPlaced");
        boolean detach = c.action().equals("detach");
        var plan = new ChangePlan(revisions, latest(configuration));
        String factory;
        if (create) {
            check(newId(c.pid()), "INVALID_PID");
            if (configuration.getConfigurableComponentPids().contains(c.pid())) throw new Invalid(409, "PID_EXISTS");
            factory = c.factory();
        } else {
            factory = factory(plan.read(c.pid()).configuration());
            check(factory != null && !factory.isEmpty(), "NOT_FACTORY_INSTANCE");
            if (c.factory() != null && !c.factory().equals(factory)) throw new Invalid(409, "CONFLICT");
        }
        FactoryCatalog.Type type = catalog.require(factory);
        if (type.kind().equals("component")) check(!catalog.hidden.contains(c.pid()), "FACTORY_UNAVAILABLE");
        plan.summary.put("factory", factory);
        plan.summary.put("pid", c.pid());
        if (create) {
            var values = new LinkedHashMap<String,Object>();
            String name = c.name() == null || c.name().isBlank() ? c.pid() : c.name().strip();
            check(name.length() <= 256 && name.codePoints().noneMatch(Character::isISOControl), "INVALID_ARGUMENT");
            values.put(ConfigurationService.KURA_SERVICE_NAME, name);
            if (c.description() != null && !c.description().isBlank()) {
                check(c.description().length() <= 1024, "INVALID_ARGUMENT");
                values.put(ConfigurationService.KURA_SERVICE_DESC, c.description());
            }
            if (type.asset()) {
                check(c.driver() != null && catalog.drivers.containsKey(c.driver()), "MISSING_DRIVER");
                plan.read(c.driver());
                values.put(DRIVER, c.driver());
            }
            check(!type.kind().equals("wire") || place, "PLACEMENT_REQUIRED");
            plan.create(factory, c.pid(), values);
        }
        boolean delete = c.action().equals("delete");
        if (delete) {
            if (catalog.assets.containsValue(c.pid())) throw new Invalid(409, "IN_USE");
            plan.delete(c.pid(), factory);
        }
        if (place || detach || (delete && (type.wire() || WIRE_ASSET.equals(factory)))) {
            check(type.wire(), "NOT_WIRE_COMPONENT");
            var current = plan.read(GRAPH);
            if (c.graphRevision() != null && !c.graphRevision().equals(current.revision())) throw new Invalid(409,"CONFLICT");
            var graph = new WireDocument((String) current.configuration().getConfigurationProperties().get("WireGraph"));
            if (place) {
                graph.add(c.pid(), type, c.inputs() == null ? type.inputs() : c.inputs(),
                        c.outputs() == null ? type.outputs() : c.outputs(), c.x() == null ? 40d : c.x(),
                        c.y() == null ? 40d : c.y());
            } else if (detach) {
                plan.summary.put("removedEdges", graph.detach(c.pid()));
            } else if (graph.pids().contains(c.pid())) {
                throw new Invalid(409,"DETACH_FIRST");
            }
            if (place || detach) {
                plan.summary.put("nodes",graph.pids().size());
                plan.summary.put("edges",graph.edges());
                plan.update(GRAPH, Map.of("WireGraph", graph.encode()), Set.of());
            }
        }
        return plan;
    }
}
