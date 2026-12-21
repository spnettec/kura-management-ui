// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;
import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Semaphore;

import com.google.gson.JsonObject;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.cloud.factory.CloudServiceFactory;
import org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory;
import org.eclipse.kura.configuration.ConfigurationRevisionService.*;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.management.local.internal.LocalObject;
import org.osgi.framework.ServiceReference;

/** Guard a cloud edit with every member of the native stack, including its transports. */
@Path("/local/v1/cloud")
@Produces(MediaType.APPLICATION_JSON)
public final class CloudResource {
    static final String LINK = "cloud.endpoint.service.pid";
    static final String TYPE = "cloud.connection.factory.pid";
    private static final String FACTORIES = "(|(objectClass=org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory)"
            + "(objectClass=org.eclipse.kura.cloud.factory.CloudServiceFactory))";
    private static final Set<String> CHANNELS = Set.of("org.eclipse.kura.cloudconnection.publisher.CloudPublisher",
            "org.eclipse.kura.cloudconnection.subscriber.CloudSubscriber");
    private final Semaphore writer = new Semaphore(1);
    ComponentLifecycle components;
    IdentityService identities;

    record Provider(Object service, ServiceReference<?> reference) {
        String name() {
            return service instanceof CloudConnectionFactory f ? f.getFactoryPid() : ((CloudServiceFactory)service).getFactoryPid();
        }
        String option(String key) {
            return reference.getProperty(key) instanceof String s && s.length() <= 512 ? s : "";
        }
        Map<String,ReadView> read(String root) throws Exception {
            return service instanceof CloudConnectionFactory f ? f.readConfigurationForEditing(root)
                    : ((CloudServiceFactory)service).readConfigurationForEditing(root);
        }
        void create(String root, String name, String description) throws Exception {
            if (service instanceof CloudConnectionFactory f) f.createConfigurationIfAbsent(root,name,description);
            else ((CloudServiceFactory)service).createConfigurationIfAbsent(root,name,description);
        }
        void delete(String root, Map<String,String> guards) throws Exception {
            if (service instanceof CloudConnectionFactory f) f.deleteConfigurationIfUnchanged(root,guards);
            else ((CloudServiceFactory)service).deleteConfigurationIfUnchanged(root,guards);
        }
    }

    @FunctionalInterface private interface Work { Response run(Provider provider) throws Exception; }

    private Response use(String key, Work work) throws Exception {
        check(ComponentResource.valid(key),"INVALID_ARGUMENT");
        Provider provider = null;
        var context = components.context;
        var refs = context.getAllServiceReferences(null,FACTORIES);
        var held = new ArrayList<ServiceReference<?>>();
        try {
            if (refs != null) for (var ref : refs) {
                var service = context.getService(ref);
                if (service == null) continue;
                held.add(ref);
                if (!(service instanceof CloudConnectionFactory || service instanceof CloudServiceFactory)) continue;
                var choice = new Provider(service,ref);
                if (!key.equals(choice.name())) continue;
                check(provider == null,"AMBIGUOUS_PROVIDER");
                provider = choice;
            }
            if (provider == null) return error(404,"FACTORY_UNAVAILABLE");
            return work.run(provider);
        } finally { for (var ref : held) context.ungetService(ref); }
    }

    private boolean channelFactory(String name, String endpointFactory) {
        if (name == null || name.isBlank()) return false;
        for (var dto : components.runtime.getComponentDescriptionDTOs()) {
            if (dto.properties == null || dto.serviceInterfaces == null
                    || !endpointFactory.equals(dto.properties.get(TYPE))
                    || Collections.disjoint(Arrays.asList(dto.serviceInterfaces),CHANNELS)) continue;
            if (name.equals(dto.name) || dto.configurationPid != null && Arrays.asList(dto.configurationPid).contains(name))
                return true;
        }
        return false;
    }

    record Stack(Map<String,ReadView> views, Map<String,String> guards, String revision, List<String> pids) {}
    static String token(Map<String,String> guards) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        for (var e : new TreeMap<>(guards).entrySet()) { feed(hash,e.getKey()); feed(hash,e.getValue()); }
        return HexFormat.of().formatHex(hash.digest());
    }

    private Stack stack(Provider provider, String root, String channel) throws Exception {
        check(ComponentResource.valid(root),"INVALID_ARGUMENT");
        var source = provider.read(root);
        check(source != null && source.size() <= 512 && source.containsKey(root),"INVALID_STACK");
        var views = new LinkedHashMap<>(source);
        var endpoint = views.get(root);
        String endpointType = factory(endpoint.configuration());
        var pids = new ArrayList<String>();
        if (channel != null) {
            check(ComponentResource.valid(channel) && !views.containsKey(channel),"INVALID_ARGUMENT");
            var read = components.revisions.readRevisionView(channel);
            var config = read.configuration();
            check(root.equals(config.getConfigurationProperties().get(LINK))
                    && channelFactory(factory(config),endpointType),"INVALID_STACK");
            views.put(channel,read);
            pids.add(channel);
        } else {
            pids.add(root);
            for (var pid : views.keySet()) if (!root.equals(pid)) pids.add(pid);
        }
        var guards = new TreeMap<String,String>();
        for (var entry : views.entrySet()) {
            var read = entry.getValue();
            check(ComponentResource.valid(entry.getKey()) && read != null && read.configuration()!=null
                    && entry.getKey().equals(read.configuration().getPid()) && read.revision() != null,
                    "INVALID_STACK");
            guards.put(entry.getKey(),read.revision());
        }
        return new Stack(views,guards,token(guards),pids);
    }

    @GET @RolesAllowed("kura.admin") @Path("scope")
    public Response scope(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("factory") String type, @QueryParam("root") String root, @QueryParam("channel") String channel) {
        try {
            permitted(request,security,identities,"kura.admin");
            return use(type, provider -> {
                if (root == null && channel == null) return json(200,Map.of("suggested",provider.option("kura.ui.csf.pid.default"),
                        "pattern",provider.option("kura.ui.csf.pid.regex")));
                var stack = stack(provider,root,channel);
                return json(200,Map.of("pids",stack.pids,"revision",stack.revision));
            });
        } catch (Exception e) { return failure(e); }
    }

    static boolean linked(String id) {
        return Set.of(LINK,TYPE,"cloud.service.pid","data.service.pid","transport.service.pid",
                "DataTransportService.target","DataService.target","CloudEndpoint.target").contains(id);
    }

    @GET @RolesAllowed("kura.admin") @Path("configuration")
    public Response get(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("factory") String type, @QueryParam("root") String root, @QueryParam("channel") String channel,
            @QueryParam("pid") String pid, @QueryParam("locale") String locale, @QueryParam("page") int page,
            @QueryParam("field") String field, @QueryParam("revision") String revision) {
        try {
            permitted(request,security,identities,"kura.admin");
            check("zh".equals(locale) || "en".equals(locale),"INVALID_ARGUMENT");
            check(field == null || revision != null && field.length() <= 512,"INVALID_ARGUMENT");
            return use(type,provider -> {
                var stack = stack(provider,root,channel);
                if (!stack.pids.contains(pid)) return error(404,"NOT_FOUND");
                if (revision != null && !stack.revision.equals(revision)) return error(409,"CONFLICT");
                var config = stack.views.get(pid).configuration();
                var view = ConfigurationView.read(config,locale,page,field);
                view.addProperty("revision",stack.revision);
                view.addProperty("writable",true);
                view.addProperty("directConfigAdminCas",false);
                view.addProperty("conditionalWrite","PROVIDER_MONITOR");
                view.addProperty("updateEnabled",ComponentResource.ordinary(config));
                for (var item : view.getAsJsonArray("properties")) {
                    var property = item.getAsJsonObject();
                    if (linked(property.get("id").getAsString())) {
                        property.addProperty("editable",false);
                        property.addProperty("readOnlyReason","UNSUPPORTED_CONTRACT");
                    }
                }
                return json(200,view);
            });
        } catch (Exception e) { return failure(e); }
    }

    @POST @RolesAllowed("kura.admin") @Path("update") @Consumes(MediaType.APPLICATION_JSON)
    public Response update(@Context HttpServletRequest request, @Context SecurityContext security, String raw,
            @QueryParam("factory") String type, @QueryParam("root") String root, @QueryParam("channel") String channel) {
        if (!writer.tryAcquire()) return error(429,"BUSY");
        try {
            String user = permitted(request,security,identities,"kura.admin");
            var change = ComponentResource.Update.parse(raw);
            return use(type,provider -> {
                var stack = stack(provider,root,channel);
                if (!stack.pids.contains(change.pid())) return error(403,"FORBIDDEN");
                if (!stack.revision.equals(change.revision())) return error(409,"CONFLICT");
                var read = stack.views.get(change.pid());
                check(ComponentResource.ordinary(read.configuration()) &&
                        change.properties().keySet().stream().noneMatch(CloudResource::linked),"INVALID_ARGUMENT");
                var values = ConfigurationPatch.convert(read,change.properties(),change.locale());
                try {
                    // A one-PID patch may guard several unmodified dependencies. Do not resubmit them.
                    components.revisions.applyConfigurationPlanIfUnchanged(
                            List.of(new SnapshotFiles.Part(change.pid(),values,null)),List.of(),Set.of(),stack.guards);
                } catch (Rejected e) { throw e; }
                catch (Exception e) { audit(user,"cloud.update","unknown"); return error(503,"OUTCOME_UNKNOWN"); }
                audit(user,"cloud.update","submitted");
                return json(200,Map.of("submitted",true,"pid",change.pid(),"previousRevision",change.revision()));
            });
        } catch (Exception e) { return failure(e); }
        finally { writer.release(); }
    }

    static String optional(JsonObject input, String key) {
        if (!input.has(key)) return null;
        String value = StoreResource.text(input.get(key));
        return value.isBlank()?null:value;
    }

    @POST @RolesAllowed("kura.admin") @Path("lifecycle") @Consumes(MediaType.APPLICATION_JSON)
    public Response lifecycle(@Context HttpServletRequest request, @Context SecurityContext security, String raw,
            @QueryParam("factory") String type, @QueryParam("root") String root, @QueryParam("channel") String channel) {
        if (!writer.tryAcquire()) return error(429,"BUSY");
        try {
            String user = permitted(request,security,identities,"kura.admin");
            var data = LocalObject.strict(raw,16384);
            String action = optional(data,"action");
            boolean create = "create".equals(action);
            check(create || "delete".equals(action),"INVALID_ARGUMENT");
            var keys = new HashSet<>(Set.of("action"));
            if (create) Collections.addAll(keys,"name","description");
            if (!create || channel != null) keys.add("revision");
            if (channel != null) keys.add("channelFactory");
            check(keys.containsAll(data.keySet()) && ComponentResource.valid(root),"INVALID_ARGUMENT");
            String pid = channel == null?root:channel;
            check(ComponentResource.valid(pid) && (!create || pid.matches("[a-zA-Z0-9_.-]{1,200}")),"INVALID_PID");
            return use(type,provider -> {
                String name = optional(data,"name"), description = optional(data,"description");
                var stack = create && channel == null ? null : stack(provider,root,create?null:channel);
                if (stack != null && !stack.revision.equals(optional(data,"revision"))) return error(409,"CONFLICT");
                if (channel == null && create) {
                    String pattern = provider.option("kura.ui.csf.pid.regex");
                    check(pattern.isEmpty() || root.matches(pattern),"INVALID_PID");
                }
                String factoryId = optional(data,"channelFactory");
                if (channel != null) {
                    var endpoint = stack.views.get(root);
                    check(channelFactory(factoryId,factory(endpoint.configuration())),"INVALID_STACK");
                    if (!create) check(factoryId.equals(factory(stack.views.get(channel).configuration())),"CONFLICT");
                }
                try {
                    if (channel == null) {
                        if (create) provider.create(pid,name,description);
                        else provider.delete(pid,stack.guards);
                    } else if (create) {
                        var patch = new HashMap<String,Object>();
                        patch.put(LINK,root);
                        if (name!=null) patch.put(ConfigurationService.KURA_SERVICE_NAME,name);
                        if (description!=null) patch.put(ConfigurationService.KURA_SERVICE_DESC,description);
                        components.revisions.applyConfigurationPlanIfUnchanged(List.of(),
                                List.of(new Creation(factoryId,channel,patch)),Set.of(),stack.guards);
                    } else {
                        var guard = new DeletionGuard(Map.of(channel,factoryId),Set.of(LINK,"publisher.pid","subscriber.pid"));
                        components.revisions.applyConfigurationPlanIfUnchanged(List.of(),List.of(),
                                Set.of(channel),stack.guards,guard);
                    }
                } catch (Rejected e) { throw e; }
                catch (Exception e) { audit(user,"cloud."+action,"unknown"); return error(503,"OUTCOME_UNKNOWN"); }
                audit(user,"cloud."+action,"submitted");
                return json(200,Map.of("submitted",true,"pid",pid));
            });
        } catch (Exception e) { return failure(e); }
        finally { writer.release(); }
    }
}
