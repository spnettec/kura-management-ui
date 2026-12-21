// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Semaphore;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.system.SystemService;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;

/** Restricted keystore service settings. Key material remains under the keystores/v2 boundary. */
@jakarta.ws.rs.Path("/local/v1/stores")
@Produces(MediaType.APPLICATION_JSON)
public final class StoreResource {
    static final String FILE = "org.eclipse.kura.core.keystore.FilesystemKeystoreServiceImpl";
    static final String TOKEN = "org.eclipse.kura.core.keystore.PKCS11KeystoreServiceImpl";
    static final String STORE = "org.eclipse.kura.security.keystore.KeystoreService";
    static final String COMPONENT = "org.eclipse.kura.configuration.ConfigurableComponent";
    static final String PATH = "keystore.path", LIB = "library.path", RANDOM = "randomize.password";
    static final String PASSWORD = "keystore.password", PIN = "pin", URLS = "crl.urls", CRL_PATH = "crl.store.path";
    static final Set<String> BUILT_IN = Set.of("HttpsKeystore","SSLKeystore");
    private static final Set<String> UNITS = Set.of("SECONDS","MINUTES","HOURS","DAYS");
    private static final Set<String> FLAGS = Set.of(RANDOM,"crl.management.enabled","verify.crl","crl.reject.expired");
    private static final Set<String> COMMON = Set.of("crl.management.enabled","verify.crl","crl.reject.expired",
            "crl.check.interval","crl.update.interval","crl.check.interval.time.unit","crl.update.interval.time.unit",URLS,CRL_PATH);
    private static final Set<String> TOKENS = Set.of(LIB,"slot","slot.list.index","enabled.mechanisms",
            "disabled.mechanisms","attributes");
    private final Semaphore writer = new Semaphore(1);
    private final PrivatePreview preview = new PrivatePreview();
    IdentityService identities;
    ComponentLifecycle components;
    SystemService system;

    // A browser request cannot authorize a new native library on the gateway.
    Set<String> libraries() {
        var choices = new TreeSet<String>();
        String setting = components.context.getProperty("kura.local.pkcs11.libraries");
        if (setting != null) for (String entry : setting.split(",")) {
            Path path = Path.of(entry.trim());
            if (path.isAbsolute() && Files.isRegularFile(path) && !Files.isWritable(path)) choices.add(path.toString());
        }
        return choices;
    }

    record Catalog(Set<String> instances, Set<String> factories, Set<String> libraries, String directory) {}

    private Path directory() { return Path.of(system.getKuraUserConfigDirectory(),"security").toAbsolutePath().normalize(); }

    private static boolean provider(String[] interfaces) {
        return interfaces != null && Arrays.asList(interfaces).containsAll(Set.of(STORE,COMPONENT));
    }
    private Map<String,ServiceReference<?>> services() throws Exception {
        var entries = new TreeMap<String,ServiceReference<?>>();
        var refs = components.context.getAllServiceReferences(STORE,null);
        if (refs != null) for (var ref : refs) {
            if (ref.getProperty(Constants.OBJECTCLASS) instanceof String[] names && provider(names)
                    && ref.getProperty("kura.service.pid") instanceof String pid && ComponentResource.valid(pid)) {
                check(entries.put(pid,ref) == null,"CONFLICT");
            }
        }
        return entries;
    }

    private Catalog catalog() throws Exception {
        var factories = new TreeSet<String>();
        var all = components.configuration.getFactoryComponentPids();
        for (var dto : components.runtime.getComponentDescriptionDTOs()) {
            if (!provider(dto.serviceInterfaces)) continue;
            if (all.contains(dto.name)) factories.add(dto.name);
            if (dto.configurationPid != null) for (String id : dto.configurationPid) if (all.contains(id)) factories.add(id);
        }
        factories.retainAll(Set.of(FILE,TOKEN));
        return new Catalog(services().keySet(),factories,libraries(),directory().toString());
    }

    @GET @RolesAllowed("kura.admin") @jakarta.ws.rs.Path("catalog")
    public Response list(@Context HttpServletRequest request, @Context SecurityContext security) {
        try {
            permitted(request,security,identities,"kura.admin");
            return json(200,catalog());
        } catch (Exception e) { return failure(e); }
    }

    static boolean publicField(String type, String field) {
        return COMMON.contains(field) || (FILE.equals(type) ? Set.of(PATH,RANDOM).contains(field) : TOKENS.contains(field));
    }

    static Map<String,Object> settings(String type, Map<String,Object> properties) {
        check(FILE.equals(type) || TOKEN.equals(type),"FACTORY_UNAVAILABLE");
        var fields = new TreeMap<String,Object>();
        properties.forEach((key,value) -> {
            if (value == null || !publicField(type,key)) return;
            if (URLS.equals(key)) {
                var urls = value instanceof String[] items ? Arrays.asList(items) : List.of(value.toString());
                // Do not disclose URL credentials. A missing field is always preserved by patch writes.
                if (urls.stream().allMatch(url -> safeUrl(url) || url.isEmpty())) {
                    fields.put(key,urls.stream().filter(u -> !u.isBlank()).toList());
                }
            } else if (value instanceof String || value instanceof Boolean || value instanceof Number) fields.put(key,value);
        });
        return fields;
    }

    private boolean inUse(String pid) throws Exception {
        if (BUILT_IN.contains(pid)) return true;
        var service = services().get(pid);
        if (service == null) return true;
        Object serviceId = service.getProperty(Constants.SERVICE_ID);
        for (var dto : components.runtime.getComponentDescriptionDTOs()) {
            if (dto.references == null || Arrays.stream(dto.references).noneMatch(r -> STORE.equals(r.interfaceName))) continue;
            for (var client : components.runtime.getComponentConfigurationDTOs(dto)) {
                if (client.satisfiedReferences == null) continue;
                for (var ref : client.satisfiedReferences) {
                    if (ref.boundServices != null && Arrays.stream(ref.boundServices).anyMatch(s -> Objects.equals(serviceId,s.id)))
                        return true;
                }
            }
        }
        return false;
    }

    @GET @RolesAllowed("kura.admin") @jakarta.ws.rs.Path("configuration")
    public Response get(@Context HttpServletRequest request, @Context SecurityContext security, @QueryParam("pid") String pid) {
        try {
            permitted(request,security,identities,"kura.admin");
            if (pid == null || !services().containsKey(pid)) return error(404,"NOT_FOUND");
            var read = components.revisions.readRevisionView(pid);
            var type = factory(read.configuration());
            var props = read.configuration().getConfigurationProperties();
            return json(200,Map.of("pid",pid,"factory",type,"revision",read.revision(),"bound",inUse(pid),
                    "system",BUILT_IN.contains(pid),"values",settings(type,props)));
        } catch (Exception e) { return failure(e); }
    }

    static boolean safeUrl(String value) {
        try {
            URI uri = URI.create(value);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost()!=null && uri.getUserInfo()==null && uri.getFragment()==null
                    && uri.getQuery()==null && value.length() <= 2048;
        } catch (IllegalArgumentException invalid) { return false; }
    }

    static String text(JsonElement e) {
        check(e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString(),"INVALID_ARGUMENT");
        String value = e.getAsString();
        check(value.length() <= 2048 && value.codePoints().noneMatch(Character::isISOControl),"INVALID_ARGUMENT");
        return value;
    }

    private static String destination(String value, Catalog choices, boolean store) {
        if (!store && value.isBlank()) return "";
        Path dir = Path.of(choices.directory);
        Path path = Path.of(value);
        check(dir.equals(path.getParent()) && path.getFileName().toString().matches(store
                ? "[a-zA-Z0-9][a-zA-Z0-9_.-]{0,126}\\.(?:ks|p12|jks|pfx)" : "[a-zA-Z0-9][a-zA-Z0-9_.-]{0,126}\\.crl")
                && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) && Files.notExists(path,LinkOption.NOFOLLOW_LINKS),
                "INVALID_STORE_PATH");
        return value;
    }

    static Map<String,Object> convert(String factory, JsonObject fields, Catalog choices, boolean create, boolean system) {
        boolean file = FILE.equals(factory);
        check(file || TOKEN.equals(factory),"FACTORY_UNAVAILABLE");
        var properties = new LinkedHashMap<String,Object>();
        for (var item : fields.entrySet()) {
            String key = item.getKey();
            JsonElement e = item.getValue();
            check(publicField(factory,key) || key.equals(file ? PASSWORD : PIN),"INVALID_ARGUMENT");
            if (system) check(COMMON.contains(key),"PROTECTED_STORE");
            if (FLAGS.contains(key)) {
                check(e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean(),"INVALID_ARGUMENT");
                properties.put(key,e.getAsBoolean());
            } else if (URLS.equals(key)) {
                check(e.isJsonArray() && e.getAsJsonArray().size() <= 5,"INVALID_ARGUMENT");
                List<String> urls = new ArrayList<>();
                for (var url : e.getAsJsonArray()) {
                    var value = text(url);
                    check(safeUrl(value) && !urls.contains(value),"INVALID_ARGUMENT");
                    urls.add(value);
                }
                properties.put(key,urls.toArray(String[]::new));
            } else {
                var s = text(e);
                Object value = switch (key) {
                    case PATH, CRL_PATH -> destination(s,choices,PATH.equals(key));
                    case LIB -> { check(choices.libraries.contains(s),"UNAPPROVED_LIBRARY"); yield s; }
                    case PASSWORD, PIN -> {
                        check(!s.isEmpty() && s.length()<=512,"INVALID_ARGUMENT");
                        yield new Password(s.toCharArray());
                    }
                    case "slot","slot.list.index" -> {
                        check(s.matches("[0-9]{1,9}"),"INVALID_ARGUMENT"); yield Integer.valueOf(s);
                    }
                    case "crl.update.interval","crl.check.interval" -> {
                        check(s.matches("[1-9][0-9]{0,8}"),"INVALID_ARGUMENT"); yield Long.valueOf(s);
                    }
                    case "crl.update.interval.time.unit","crl.check.interval.time.unit" -> {
                        check(UNITS.contains(s),"INVALID_ARGUMENT"); yield s;
                    }
                    case "attributes" -> {
                        check(s.isEmpty() || s.equals("compatibility") || s.matches("[a-zA-Z0-9_.*,() ={}-]{1,2048}"),
                                "INVALID_ARGUMENT"); yield s;
                    }
                    case "enabled.mechanisms","disabled.mechanisms" -> {
                        check(s.matches("[a-zA-Z0-9_ ,]*"),"INVALID_ARGUMENT"); yield s;
                    }
                    default -> throw new Invalid(400,"INVALID_ARGUMENT");
                };
                properties.put(key,value);
            }
        }
        check(!create || properties.containsKey(file ? PATH : LIB),"INVALID_ARGUMENT");
        check(!file || !create || properties.containsKey(PASSWORD) || Boolean.TRUE.equals(properties.get(RANDOM)),
                "PASSWORD_REQUIRED");
        check(!Boolean.TRUE.equals(properties.get(RANDOM)) || !properties.containsKey(PASSWORD),"INVALID_ARGUMENT");
        return properties;
    }

    private ChangePlan prepare(JsonObject body) throws Exception {
        var choices = catalog();
        var action = text(body.get("action"));
        boolean create = "create".equals(action);
        boolean delete = "delete".equals(action);
        check(create || delete || "update".equals(action),"INVALID_ARGUMENT");
        var keys = new TreeSet<>(Set.of("action","factory","pid"));
        if (!create) keys.add("revision");
        if (!delete) keys.add("values");
        check(body.keySet().equals(keys),"INVALID_ARGUMENT");
        String pid = text(body.get("pid")), type = text(body.get("factory"));
        check(ComponentResource.valid(pid) && choices.factories.contains(type),"FACTORY_UNAVAILABLE");
        var plan = new ChangePlan(components.revisions,latest(components.configuration));
        plan.summary.put("pid",pid);
        plan.summary.put("factory",type);
        Map<String,Object> current = Map.of();
        if (create) {
            check(ComponentLifecycle.newId(pid) && !BUILT_IN.contains(pid),"INVALID_PID");
            if (components.configuration.getConfigurableComponentPids().contains(pid)) throw new Invalid(409,"PID_EXISTS");
        } else {
            check(choices.instances.contains(pid),"NOT_FOUND");
            var read = plan.read(pid);
            if (!text(body.get("revision")).equals(read.revision()) || !type.equals(factory(read.configuration())))
                throw new Invalid(409,"CONFLICT");
            current = settings(type,read.configuration().getConfigurationProperties());
        }
        if (delete) {
            check(!inUse(pid),"IN_USE");
            plan.delete(pid,type);
        } else {
            check(body.get("values").isJsonObject(),"INVALID_ARGUMENT");
            var patch = convert(type,body.getAsJsonObject("values"),choices,create,BUILT_IN.contains(pid));
            var effective = new HashMap<>(current);
            effective.putAll(patch);
            check(!(effective.containsKey("slot") && effective.containsKey("slot.list.index")),"INVALID_ARGUMENT");
            check(effective.getOrDefault("enabled.mechanisms","").toString().isBlank()
                    || effective.getOrDefault("disabled.mechanisms","").toString().isBlank(),"INVALID_ARGUMENT");
            if (create) plan.create(type,pid,patch);
            else plan.update(pid,patch,Set.of());
        }
        return plan;
    }

    @POST @RolesAllowed("kura.admin") @jakarta.ws.rs.Path("change") @Consumes(MediaType.APPLICATION_JSON)
    public Response change(@Context HttpServletRequest request, @Context SecurityContext security, String raw,
            @HeaderParam("X-Operation-Id") String id, @HeaderParam("X-Preview") String expected) {
        String user;
        try { user = permitted(request,security,identities,"kura.admin"); }
        catch (SecurityException e) { return error(403,"FORBIDDEN"); }
        if (raw == null || raw.length()>32768) return error(400,"INVALID_ARGUMENT");
        if (!writer.tryAcquire()) return error(429,"BUSY");
        try {
            var plan = prepare(WireDocument.parse(raw));
            return plan.finish(user,preview.bind(raw),id,expected,null,components.receipts);
        } catch (Exception e) { return failure(e); }
        finally { writer.release(); }
    }
}
