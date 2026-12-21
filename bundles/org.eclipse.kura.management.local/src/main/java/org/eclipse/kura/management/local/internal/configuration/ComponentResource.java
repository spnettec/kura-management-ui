/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Rejected;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.identity.IdentityService;

/**
 * The stock v2 directory remains authoritative. Single-PID reads here pair
 * the same provider view with its opaque revision. No CM read/modify/write.
 */
@Path("/local/v1/configuration")
@Produces(MediaType.APPLICATION_JSON)
public final class ComponentResource {
    static final String USER_STORE = "org.eclipse.kura.internal.useradmin.store.RoleRepositoryStoreImpl";
    private static final Pattern SPECIAL = Pattern.compile(
            "(^|[._-])(net|nm|vpn|dns|dhcp|wifi|nat|ppp|ipsec|iptables|nftables|modem|wire|wires)([._-]|$)"
            + "|network|firewall|ethernet|portforward|masquerade|useradmin|identity|keystore|security|management\\.bridge");
    ConfigurationService configuration;
    volatile ConfigurationRevisionService revisions;
    IdentityService identities;
    volatile ComponentLifecycle components;
    private Set<String> legacyPids = Set.of();
    volatile org.osgi.service.component.runtime.ServiceComponentRuntime runtime;
    private org.osgi.framework.BundleContext context;

    void activate(org.osgi.framework.BundleContext context) {
        this.context = context;
        legacyPids = reviewed(context.getProperty("kura.local.configuration.update.pids"));
    }

    static Set<String> reviewed(String source) {
        if (source == null || source.isBlank() || source.length() > 65536) { return Set.of(); }
        Set<String> result = new HashSet<>();
        for (var entry : source.split(",", -1)) {
            var pid = entry.trim();
            if (!valid(pid) || pid.contains("*") || pid.contains("?") || !result.add(pid) || result.size() > 128) {
                return Set.of();
            }
        }
        return Set.copyOf(result);
    }

    // Shared by the editor and the write path. Re-evaluate against the live
    // registration and revision view on submit, even for a previously opened PID.
    boolean editable(ComponentConfiguration current) throws KuraException {
        if (!ordinary(current)) return false;
        String pid = current.getPid();
        var lifecycle = components;
        if (lifecycle == null) return false;
        var catalog = new FactoryCatalog(lifecycle, true);
        if (catalog.serviceNames.containsKey(pid)) {
            return catalog.editableService(pid, ChangePlan.factory(current));
        }
        // Keep existing explicit grants outside the services page (e.g. a driver).
        return legacyPids.contains(pid) && !catalog.hidden.contains(pid);
    }

    static boolean ordinary(ComponentConfiguration component) {
        if (special(component.getPid())) { return false; }
        var definition = component.getDefinition();
        if (definition == null || special(definition.getId())) { return false; }
        var values = component.getConfigurationProperties();
        if (values == null) { return false; }
        for (String key : Set.of("service.factoryPid", "service.pid", "kura.service.pid", "component.name")) {
            Object id = values.get(key);
            if (id != null && (!(id instanceof String) || special((String) id))) { return false; }
        }
        return true;
    }

    static boolean special(String name) {
        return name != null && SPECIAL.matcher(name.toLowerCase(Locale.ROOT)).find();
    }

    static boolean valid(String pid) {
        return pid != null && !pid.isBlank() && pid.getBytes(StandardCharsets.UTF_8).length <= 512
                && !pid.codePoints().anyMatch(Character::isISOControl) && !USER_STORE.equals(pid);
    }

    record Target(String pid, String name, String filter) {}

    // Only follow a reference declared by the requested configurable component.
    // No caller-provided LDAP queries or class names, and no activation of the candidate services.
    @GET @Path("targets") @RolesAllowed("configuration")
    public Response targets(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("pid") String pid, @QueryParam("field") String field) {
        try {
            permitted(request, security, identities, "kura.admin");
            if (!valid(pid) || !valid(field) || !field.endsWith(".target") || field.length() == 7) {
                return error(400, "INVALID_ARGUMENT");
            }
            var scr = runtime;
            if (scr == null) return error(503, "UNAVAILABLE");
            if (!configuration.getConfigurableComponentPids().contains(pid)) return error(404, "NOT_FOUND");
            var component = configuration.getComponentConfiguration(pid);
            if (component == null || !pid.equals(component.getPid()) || component.getDefinition() == null
                    || component.getDefinition().getAD() == null || component.getDefinition().getAD().stream()
                    .noneMatch(attr -> field.equals(attr.getId()))) return error(404, "NOT_FOUND");
            var names = new HashSet<String>();
            names.add(pid);
            names.add(component.getDefinition().getId());
            var filters = component.getConfigurationProperties();
            if (filters != null) {
                for (String key : Set.of("service.factoryPid", "component.name")) {
                    if (filters.get(key) instanceof String name && valid(name)) names.add(name);
                }
            }
            var interfaces = new HashSet<String>();
            for (var description : scr.getComponentDescriptionDTOs()) {
                if (description.references == null || !names.contains(description.name)
                        && (description.configurationPid == null || java.util.Collections.disjoint(
                                names, java.util.Arrays.asList(description.configurationPid)))) continue;
                for (var ref : description.references) {
                    if (field.equals(ref.name + ".target") && ref.interfaceName != null) interfaces.add(ref.interfaceName);
                }
            }
            var candidates = new TreeMap<String,Target>();
            for (String iface : interfaces) {
                var refs = context.getAllServiceReferences(iface, null);
                if (refs == null) continue;
                for (var ref : refs) {
                    if (ref.getProperty(ConfigurationService.KURA_SERVICE_PID) instanceof String candidate && valid(candidate)) {
                        var label = ref.getProperty(ConfigurationService.KURA_SERVICE_NAME);
                        candidates.put(candidate, new Target(candidate, label instanceof String name && valid(name)
                                ? name : candidate, SslResource.target(candidate)));
                        if (candidates.size() > 4096) return error(413,"RESOURCE_EXHAUSTED");
                    }
                }
            }
            return json(200, Map.of("targets", candidates.values()));
        } catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        catch (Exception | LinkageError unavailable) { return error(503, "UNAVAILABLE"); }
    }

    private static boolean language(String value) { return "zh".equals(value) || "en".equals(value); }

    @GET @RolesAllowed("configuration")
    public Response component(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("pid") String pid, @QueryParam("locale") String locale, @QueryParam("page") int page,
            @QueryParam("field") String field, @QueryParam("revision") String expected) {
        if (!valid(pid) || !language(locale) || field != null && (field.length() > 512 || expected == null)) {
            return error(400, "INVALID_ARGUMENT");
        }
        try {
            String user = principal(request, security);
            if (!configuration.getConfigurableComponentPids().contains(pid)) { return error(404, "NOT_FOUND"); }
            var provider = revisions;
            ConfigurationRevisionService.ReadView read = null;
            if (provider != null) {
                try { read = provider.readRevisionView(pid); }
                catch (Rejected ex) {
                    if (ex.getReason() != ConfigurationRevisionService.Reason.UNSUPPORTED) { throw ex; }
                }
            }
            if (expected != null && (read == null || !expected.equals(read.revision()))) {
                return error(409, "CONFLICT");
            }
            var component = read == null ? configuration.getComponentConfiguration(pid) : read.configuration();
            if (component == null || !pid.equals(component.getPid())) { return error(404, "NOT_FOUND"); }
            JsonObject view = ConfigurationView.read(component, locale, page, field, configuration);
            view.addProperty("writable", read != null);
            boolean editable = false;
            if (read != null) {
                view.addProperty("revision", read.revision());
                view.addProperty("directConfigAdminCas", false);
                try {
                    var kind = provider.applicability(pid);
                    if (kind != null) {
                        view.addProperty("componentKind", kind.kind().name());
                        view.addProperty("conditionalWrite", kind.componentOwnsView() ? "COMPONENT_VIEW" : "PROVIDER_MONITOR");
                        editable = allowed(identities, user, "kura.admin") && editable(component);
                    }
                } catch (KuraException unavailable) { /* Keep the component readable. */ }
            }
            view.addProperty("updateEnabled", editable);
            return json(200, view);
        } catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        catch (ConfigurationView.Rejected e) {
            return error(switch (e.code) {
                case "RESOURCE_EXHAUSTED" -> 413;
                case "NOT_FOUND" -> 404;
                case "INVALID_ARGUMENT" -> 400;
                default -> 422;
            }, e.code);
        } catch (Rejected e) { return rejected(e); }
        catch (Exception failure) { return error(503, "READ_FAILED"); }
    }

    @POST @Path("update") @Consumes(MediaType.APPLICATION_JSON) @RolesAllowed("configuration")
    public Response apply(@Context HttpServletRequest request, @Context SecurityContext security, String body) {
        String user;
        try { user = permitted(request, security, identities, "kura.admin"); }
        catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        Update update;
        try { update = Update.parse(body); }
        catch (Exception invalid) { return error(400, "INVALID_ARGUMENT"); }
        var service = revisions;
        if (service == null) { return error(503, "UNAVAILABLE"); }
        boolean started = false;
        try {
            var changes = prepare(service, update);
            started = true;
            service.updateRevision(update.pid, update.revision, changes);
            audit(user, "configuration.update", "submitted");
            return json(200, Map.of("pid", update.pid, "submitted", true, "previousRevision", update.revision));
        } catch (Rejected e) {
            audit(user, "configuration.update", e.getReason().name());
            return rejected(e);
        } catch (Exception failure) {
            String reason = started ? "OUTCOME_UNKNOWN" : "READ_FAILED";
            audit(user, "configuration.update", reason);
            return error(503, reason);
        }
    }

    Map<String, Object> prepare(ConfigurationRevisionService provider, Update input) throws KuraException {
        if (!configuration.getConfigurableComponentPids().contains(input.pid)) {
            throw new Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED);
        }
        var read = provider.readRevisionView(input.pid);
        if (!input.revision.equals(read.revision())) { throw new Rejected(ConfigurationRevisionService.Reason.CONFLICT); }
        if (!input.pid.equals(read.configuration().getPid()) || !editable(read.configuration())
                || provider.applicability(input.pid) == null) {
            throw new Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED);
        }
        return ConfigurationPatch.convert(read, input.properties, input.locale);
    }

    private static Response rejected(Rejected e) {
        return error(switch (e.getReason()) {
        case CONFLICT -> 409;
        case UNSUPPORTED -> 422;
        case NOT_FOUND -> 404;
        default -> 400;
        }, e.getReason().name());
    }

    record Update(String pid, String revision, String locale, JsonObject properties) {
        @Override public String toString() { return "Configuration update"; }

        static Update parse(String raw) throws IOException {
            if (raw == null || raw.length() > 16384 || raw.getBytes(StandardCharsets.UTF_8).length > 16384) {
                throw new IllegalArgumentException();
            }
            try (var reader = new JsonReader(new StringReader(raw))) {
                reader.setStrictness(Strictness.STRICT);
                var fields = new JsonObject();
                var seen = new HashSet<String>();
                String pid = null, revision = null, locale = null;
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (!seen.add(name)) { throw new IllegalArgumentException(); }
                    switch (name) {
                    case "pid" -> pid = text(reader);
                    case "expectedRevision" -> revision = text(reader);
                    case "locale" -> locale = text(reader);
                    case "properties" -> {
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String key = reader.nextName();
                            if (fields.has(key) || fields.size() >= 64 || key.isBlank()) { throw new IllegalArgumentException(); }
                            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                var values = new JsonArray();
                                reader.beginArray();
                                while (reader.hasNext()) {
                                    if (values.size() >= 256) { throw new IllegalArgumentException(); }
                                    values.add(scalar(reader));
                                }
                                reader.endArray();
                                fields.add(key, values);
                            } else { fields.add(key, scalar(reader)); }
                        }
                        reader.endObject();
                    }
                    default -> throw new IllegalArgumentException();
                    }
                }
                reader.endObject();
                if (reader.peek() != JsonToken.END_DOCUMENT || !valid(pid) || revision == null
                        || !revision.matches("[0-9a-f]{64}") || !language(locale) || fields.size() == 0) {
                    throw new IllegalArgumentException();
                }
                return new Update(pid, revision, locale, fields);
            }
        }

        private static String text(JsonReader reader) throws IOException {
            if (reader.peek() != JsonToken.STRING) { throw new IllegalArgumentException(); }
            return reader.nextString();
        }
        private static JsonElement scalar(JsonReader reader) throws IOException {
            return reader.peek() == JsonToken.BOOLEAN ? new JsonPrimitive(reader.nextBoolean()) : new JsonPrimitive(text(reader));
        }
    }
}
