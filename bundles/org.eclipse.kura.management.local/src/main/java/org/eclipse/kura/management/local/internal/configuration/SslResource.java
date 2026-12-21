/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Collections;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Semaphore;
import javax.net.ssl.SSLContext;

import com.google.gson.JsonObject;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;

/** SSL connection profiles. No keystore material or generic CM dictionaries cross this boundary. */
@Path("/local/v1/ssl")
@Produces(MediaType.APPLICATION_JSON)
public final class SslResource {
    private static final String SSL = "org.eclipse.kura.ssl.SslManagerService";
    private static final String STORE = "org.eclipse.kura.security.keystore.KeystoreService";
    private static final String CONFIGURABLE = "org.eclipse.kura.configuration.ConfigurableComponent";
    static final String KEY = "KeystoreService.target";
    static final String TRUST = "TruststoreKeystoreService.target";
    static final String PROTOCOL = "ssl.default.protocol";
    static final String CIPHERS = "ssl.default.cipherSuites";
    static final String HOST = "ssl.hostname.verification";
    static final String CHECK = "ssl.revocation.check.enabled";
    static final String MODE = "ssl.revocation.mode";
    static final String SOFT = "ssl.revocation.soft.fail";
    static final String UNBOUND = "(kura.service.pid=changeme)";
    static final Map<String,Object> DEFAULTS = Map.of(KEY, UNBOUND, TRUST, UNBOUND, PROTOCOL, "TLSv1.2",
            CIPHERS, "", HOST, true, CHECK, false, MODE, "PREFER_OCSP", SOFT, false);
    private static final Set<String> MODES = Set.of("PREFER_OCSP", "PREFER_CRL", "CRL_ONLY");

    ComponentLifecycle components;
    private final Semaphore writing = new Semaphore(1);

    record Choices(Set<String> factories, Set<String> instances, Map<String,String> stores,
            Set<String> protocols, Set<String> ciphers, Map<String,Set<String>> enabled) {}

    private Set<String> services(String type) throws Exception {
        var names = new TreeSet<String>();
        var refs = components.context.getAllServiceReferences(type, null);
        if (refs != null) for (var ref : refs) {
            if (SSL.equals(type) && (!(ref.getProperty("objectClass") instanceof String[] interfaces)
                    || !Arrays.asList(interfaces).contains(CONFIGURABLE))) continue;
            if (ref.getProperty("kura.service.pid") instanceof String pid && ComponentResource.valid(pid)) names.add(pid);
        }
        return names;
    }

    static String target(String pid) {
        StringBuilder result = new StringBuilder("(kura.service.pid=");
        for (char ch : pid.toCharArray()) {
            if ("\\()*".indexOf(ch) >= 0) result.append('\\');
            result.append(ch);
        }
        return result.append(')').toString();
    }

    private Choices choices() throws Exception {
        var factories = new TreeSet<String>();
        var all = components.configuration.getFactoryComponentPids();
        for (var dto : components.runtime.getComponentDescriptionDTOs()) {
            if (dto.serviceInterfaces == null) continue;
            var names = Arrays.asList(dto.serviceInterfaces);
            if (!names.contains(SSL) || !names.contains(CONFIGURABLE)) continue;
            if (all.contains(dto.name)) factories.add(dto.name);
            if (dto.configurationPid != null) for (String id : dto.configurationPid) {
                if (all.contains(id)) factories.add(id);
            }
        }
        var stores = new TreeMap<String,String>();
        for (var pid : services(STORE)) stores.put(target(pid), pid);
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, null, null);
        var parameters = ssl.getSupportedSSLParameters();
        var protocols = new TreeSet<>(Arrays.asList(parameters.getProtocols()));
        protocols.retainAll(Set.of("TLSv1.2", "TLSv1.3"));
        protocols.add("TLS");
        var ciphers = new TreeSet<>(Arrays.asList(parameters.getCipherSuites()));
        ciphers.removeIf(suite -> suite.endsWith("_SCSV")); // Signalling values cannot negotiate a connection.
        var enabled = new TreeMap<String,Set<String>>();
        for (String protocol : protocols) {
            var context = SSLContext.getInstance(protocol);
            context.init(null, null, null);
            var suites = new TreeSet<>(Arrays.asList(context.getDefaultSSLParameters().getCipherSuites()));
            suites.retainAll(ciphers);
            enabled.put(protocol,suites);
        }
        return new Choices(factories, services(SSL), stores, protocols, ciphers, enabled);
    }

    @GET @RolesAllowed("kura.admin") @Path("catalog")
    public Response catalog(@Context HttpServletRequest request, @Context SecurityContext context) {
        try {
            components.admin(request,context);
            return json(200, Map.of("choices", choices(), "defaults", DEFAULTS));
        } catch (Exception e) { return failure(e); }
    }

    static Map<String,Object> settings(Map<String,Object> source) {
        var result = new TreeMap<>(DEFAULTS);
        DEFAULTS.forEach((name, standard) -> {
            var value = source.get(name);
            if (value != null) {
                check(standard.getClass().isInstance(value), "SCHEMA_MISMATCH");
                result.put(name, value);
            }
        });
        return result;
    }

    @GET @RolesAllowed("kura.admin") @Path("configuration")
    public Response configuration(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("pid") String pid) {
        try {
            components.admin(request,context);
            check(ComponentResource.valid(pid) && services(SSL).contains(pid), "NOT_SSL_INSTANCE");
            var read = components.revisions.readRevision(pid);
            var configuration = read.configuration();
            return json(200, Map.of("pid",pid, "factory", factory(configuration),
                    "revision",read.revision(),"values",settings(configuration.getConfigurationProperties())));
        } catch (Exception e) { return failure(e); }
    }

    static String required(JsonObject root, String name) {
        var el = root.get(name);
        check(el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString(), "INVALID_ARGUMENT");
        return el.getAsString();
    }

    // Existing custom selectors remain unchanged. New selectors must come from a registered keystore.
    static Map<String,Object> changes(JsonObject fields, Map<String,Object> previous, Choices choices) {
        check(fields.keySet().equals(DEFAULTS.keySet()), "INVALID_ARGUMENT");
        Map<String,Object> result = new LinkedHashMap<>();
        for (String key : fields.keySet()) {
            var v = fields.get(key);
            check(v.isJsonPrimitive(), "INVALID_ARGUMENT");
            Object next;
            if (DEFAULTS.get(key) instanceof Boolean) {
                check(v.getAsJsonPrimitive().isBoolean(), "INVALID_ARGUMENT");
                next = v.getAsBoolean();
            } else {
                String value = required(fields,key);
                check(value.length() <= 4096 && value.codePoints().noneMatch(Character::isISOControl), "INVALID_ARGUMENT");
                if (value.equals(previous.get(key))) continue;
                switch (key) {
                    case PROTOCOL -> check(choices.protocols.contains(value), "UNSUPPORTED_PROTOCOL");
                    case MODE -> check(MODES.contains(value), "INVALID_ARGUMENT");
                    case KEY, TRUST -> check(choices.stores.containsKey(value) || (TRUST.equals(key) && UNBOUND.equals(value)),
                            "KEYSTORE_UNAVAILABLE");
                    case CIPHERS -> {
                        var selected = new java.util.LinkedHashSet<String>();
                        if (!value.isBlank()) for (String suite : value.split(",", -1)) {
                            check(choices.ciphers.contains(suite.trim()) && selected.add(suite.trim()), "INVALID_CIPHER");
                        }
                        value = String.join(",", selected);
                    }
                    default -> throw new Invalid(400, "INVALID_ARGUMENT");
                }
                next = value;
            }
            if (!Objects.equals(next, previous.get(key))) result.put(key,next);
        }
        if (result.containsKey(PROTOCOL) || result.containsKey(CIPHERS)) {
            var enabled = choices.enabled.get(fields.get(PROTOCOL).getAsString());
            String value = (String)result.getOrDefault(CIPHERS,fields.get(CIPHERS).getAsString());
            if (enabled != null && !value.isBlank()) {
                check(!Collections.disjoint(enabled,Arrays.stream(value.split(",")).map(String::trim).toList()),
                        "CIPHER_PROTOCOL_MISMATCH");
            }
        }
        return result;
    }

    ChangePlan prepare(JsonObject body, Choices choices) throws Exception {
        var action = required(body,"action");
        boolean create = "create".equals(action);
        boolean delete = "delete".equals(action);
        check(create || delete || "update".equals(action), "INVALID_ARGUMENT");
        var keys = new TreeSet<>(Set.of("action","factory","pid"));
        if (!create) keys.add("revision");
        if (!delete) keys.add("values");
        check(body.keySet().equals(keys), "INVALID_ARGUMENT");
        String pid = required(body,"pid");
        String type = required(body,"factory");
        check(ComponentResource.valid(pid), "INVALID_PID");
        var plan = new ChangePlan(components.revisions,latest(components.configuration));
        plan.summary.put("pid",pid);
        plan.summary.put("factory",type);
        Map<String,Object> previous = Map.of();
        if (create) {
            check(ComponentLifecycle.newId(pid), "INVALID_PID");
            check(choices.factories.contains(type), "FACTORY_UNAVAILABLE");
            if (components.configuration.getConfigurableComponentPids().contains(pid)) throw new Invalid(409,"PID_EXISTS");
        } else {
            check(choices.instances.contains(pid), "NOT_SSL_INSTANCE");
            var read = plan.read(pid);
            if (!required(body,"revision").equals(read.revision()) || !type.equals(factory(read.configuration()))) {
                throw new Invalid(409,"CONFLICT");
            }
            previous = settings(read.configuration().getConfigurationProperties());
        }
        if (delete) {
            check(choices.factories.contains(type), "NOT_FACTORY_INSTANCE");
            plan.delete(pid,type);
        } else {
            check(body.get("values").isJsonObject(), "INVALID_ARGUMENT");
            var patch = changes(body.getAsJsonObject("values"), previous, choices);
            if (create) plan.create(type,pid,patch);
            else plan.update(pid,patch,Set.of());
        }
        return plan;
    }

    @POST @RolesAllowed("kura.admin") @Path("change") @Consumes(MediaType.APPLICATION_JSON)
    public Response change(@Context HttpServletRequest request, @Context SecurityContext context, String body,
            @HeaderParam("X-Operation-Id") String operation, @HeaderParam("X-Preview") String expected) {
        final String user;
        try { user = components.admin(request,context); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (body == null || body.length() > 16 * 1024) return error(400,"INVALID_ARGUMENT");
        if (!writing.tryAcquire()) return error(429, "BUSY");
        try {
            var plan = prepare(WireDocument.parse(body), choices());
            return plan.finish(user,body,operation,expected,null,components.receipts);
        } catch (Exception e) { return failure(e); }
        finally { writing.release(); }
    }
}
