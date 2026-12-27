// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;


import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Reason;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Rejected;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.wire.graph.MultiportWireConfiguration;
import org.eclipse.kura.wire.graph.WireComponentConfiguration;
import org.eclipse.kura.wire.graph.WireGraphConfiguration;
import org.eclipse.kura.wire.graph.WireGraphService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.SynchronousConfigurationListener;
import org.osgi.util.tracker.ServiceTracker;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.eclipse.kura.management.local.internal.BundleLabels;
import org.eclipse.kura.management.local.internal.LocalRequest;

import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/** Local-only Jakarta REST resource. Uses Kura session authorization and XSRF checks. */
@Path("/workspace/v1")
@Produces(MediaType.APPLICATION_JSON)
public final class WireWorkspace {
    static final String GRAPH = "org.eclipse.kura.wire.graph.WireGraphService";
    static final String DRIVER = "org.eclipse.kura.driver.Driver";
    static final String ASSET = "org.eclipse.kura.asset.Asset";
    private static final String WIRES = "wires.admin";
    private static final String FILTER = "(|(objectClass=" + DRIVER + ")(objectClass=" + ASSET
            + ")(objectClass=org.eclipse.kura.wire.WireComponent)(objectClass=org.eclipse.kura.wire.WireReceiver)"
            + "(objectClass=org.eclipse.kura.wire.WireEmitter))";
    private static final Gson JSON = new Gson();
    private static final Set<String> INTERNAL = Set.of("kura.service.pid", "service.pid", "service.factoryPid",
            "component.id", "component.name", "service.bundleLocation", "driver.pid");
    static final int PAGE = 20;
    ConfigurationService configuration;
    ConfigurationRevisionService revisions;
    WireGraphService graph;
    private WireActivity activity;
    volatile org.eclipse.kura.management.local.internal.configuration.ExchangeResource exchange;
    volatile org.eclipse.kura.management.local.internal.configuration.PointResource points;
    private final DetailCache indexes = new DetailCache(System::nanoTime);
    private final ServiceDirectory directory = new ServiceDirectory(indexes::clear);
    private ServiceTracker<Object, ServiceReference<Object>> tracker;
    private ServiceRegistration<SynchronousConfigurationListener> changes;

    private ServiceRegistration<?> remote;

    // No REST dispatch or impersonated session. The optional bridge authorizes
    // the exact PID and supplies typed input. Both transports use the same CAS.
    String workspaceRequest(String method, String body) {
        JsonObject p = JsonParser.parseString(body).getAsJsonObject();
        Response response = switch (method) {
        case "kura.workspace.directory" -> directory(p.has("driver") ? p.get("driver").getAsString() : null,
                p.get("q").getAsString(), p.get("page").getAsInt());
        case "kura.workspace.detail" -> detail(p.get("pid").getAsString(), p.get("page").getAsInt(),
                p.get("q").getAsString(), true, p.get("locale").getAsString());
        case "kura.workspace.exchange", "kura.workspace.apply" -> {
            var endpoint = exchange;
            yield endpoint == null ? error(503,"UNSUPPORTED") : endpoint.remote(p, method.endsWith(".apply"));
        }
        case "kura.workspace.activity" -> json(200, activity.remote(p.get("cursor").getAsString()));
        case "kura.workspace.sample", "kura.workspace.write" -> {
            var service = points;
            if (service == null) yield error(503, "UNSUPPORTED");
            yield method.endsWith(".sample") ? service.remoteRead(p) : service.remoteWrite(body);
        }
        case "kura.workspace.topology" -> topology();
        case "kura.workspace.delta" -> saveDelta(body);
        case "kura.workspace.properties" -> update(body);
        default -> error(400, "UNSUPPORTED");
        };
        try (response) {
            return (String) response.getEntity();
        }
    }

    void activate(BundleContext context) throws InvalidSyntaxException {
        activity = new WireActivity(context);
        tracker = new ServiceTracker<>(context, context.createFilter(FILTER), directory);
        changes = context.registerService(SynchronousConfigurationListener.class, event -> indexes.clear(), null);
        tracker.open(true);
        var attributes = new java.util.Hashtable<String,Object>();
        attributes.put("kura.management.workspace", "v1");
        java.util.function.BiFunction<String,String,String> handler = this::workspaceRequest;
        remote = context.registerService(java.util.function.BiFunction.class, handler, attributes);
    }

    void deactivate() {
        if (remote != null) remote.unregister();
        activity.close();
        tracker.close();
        changes.unregister();
        indexes.clear();
    }

    private static Response json(int status, Object data) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store")
                .entity(JSON.toJson(data)).build();
    }

    private static Response error(int status, String code) {
        return json(status, Map.of("error", code));
    }

    private static Response rejected(Rejected e) {
        return error(switch (e.getReason()) {
        case CONFLICT -> 409;
        case UNSUPPORTED -> 422;
        case NOT_FOUND -> 404;
        default -> 400;
        }, e.getReason().name());
    }

    record Item(String pid, String name, String kind, String factory, String driver) {
        boolean matches(String query) {
            return pid.toLowerCase(Locale.ROOT).contains(query) || name.toLowerCase(Locale.ROOT).contains(query);
        }
    }

    Map<String, Item> registry() { return directory.snapshot().items; }

    @GET @Path("/directory") @RolesAllowed(WIRES)
    public Response directory(@QueryParam("driver") String driver, @QueryParam("q") String search,
            @QueryParam("page") int page) {
        if (page < 0 || search != null && search.length() > 512) { return error(400, "INVALID_ARGUMENT"); }
        return json(200, directory.snapshot().page(driver, search, page));
    }

    static Map<String, Object> directoryPage(Map<String, Item> all, String driver, String search, int page) {
        return new ServiceDirectory.Snapshot(all).page(driver, search, page);
    }

    record View(ComponentConfiguration config, String revision) {}

    private View read(String pid) throws KuraException {
        try {
            var read = revisions.readRevisionView(pid);
            return new View(read.configuration(), read.revision());
        } catch (Rejected e) {
            // Legacy cores reject large strings or many attribute definitions. Never synthesize a write token.
            if (e.getReason() != Reason.UNSUPPORTED || !GRAPH.equals(pid) && !registry().containsKey(pid)) { throw e; }
            ComponentConfiguration current = configuration.getComponentConfiguration(pid);
            if (current == null) { throw new Rejected(Reason.NOT_FOUND); }
            return new View(current, null);
        }
    }

    @GET @Path("/activity") @RolesAllowed(WIRES)
    @Produces(MediaType.SERVER_SENT_EVENTS)
    public Response activity(@HeaderParam("Last-Event-ID") String resumeId) {
        return Response.ok((StreamingOutput) out -> activity.stream(out, resumeId), MediaType.SERVER_SENT_EVENTS)
                .header("Cache-Control", "no-store, no-transform")
                .header("Content-Encoding", "identity").header("X-Accel-Buffering", "no").build();
    }

    @GET @Path("/activity/status") @RolesAllowed(WIRES)
    public Response activityStatus() {
        return json(200, activity.status());
    }

    @GET @Path("/topology/export") @RolesAllowed(WIRES)
    public Response export(@Context HttpServletRequest request, @Context SecurityContext context) {
        return audited(request, context, "graph.export", this::topology);
    }

    @GET @Path("/topology") @RolesAllowed(WIRES)
    public Response topology() {
        try {
            View view = read(GRAPH);
            var graphJson = (String) view.config.getConfigurationProperties().get("WireGraph");
            var data = topology(graphJson, view.revision, registry());
            boolean delta = graph.supportsLayoutUpdate() && data.nodes.size() <= 4096 && data.edges.size() <= 4096;
            return json(200, new Topology(data.nodes, data.edges, data.revision, delta));
        } catch (Rejected e) { return rejected(e); }
        catch (KuraException | RuntimeException e) { return error(503, "READ_FAILED"); }
    }

    record Node(String pid, String name, String kind, int inputs, int outputs, double x, double y) {}
    record Edge(String emitter, int emitterPort, String receiver, int receiverPort) {
        MultiportWireConfiguration asWire() {
            return new MultiportWireConfiguration(emitter, receiver, emitterPort, receiverPort);
        }
    }
    record Topology(List<Node> nodes, List<Edge> edges, String revision, boolean layoutDelta) {}

    private static int number(JsonObject obj, String key) {
        return obj.has(key) ? obj.get(key).getAsInt() : 0;
    }

    static Topology topology(String data, String revision, Map<String, Item> registry) {
        JsonObject root = JsonParser.parseString(data).getAsJsonObject();
        List<Node> nodes = new ArrayList<>();
        List<Edge> edges = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (var elem : root.getAsJsonArray("components")) {
            JsonObject c = elem.getAsJsonObject();
            String pid = c.get("pid").getAsString();
            if (!ids.add(pid)) { throw new IllegalArgumentException(); }
            Item item = registry.get(pid);
            JsonObject rendering = c.getAsJsonObject("renderingProperties");
            JsonObject p = rendering == null ? null : rendering.getAsJsonObject("position");
            nodes.add(new Node(pid, item == null ? pid : item.name, item == null ? "missing" : item.kind,
                    number(c, "inputPortCount"), number(c, "outputPortCount"),
                    p != null && p.has("x") ? p.get("x").getAsDouble() : nodes.size() % 6 * 200,
                    p != null && p.has("y") ? p.get("y").getAsDouble() : nodes.size() / 6 * 110));
        }
        for (var elem : root.getAsJsonArray("wires")) {
            JsonObject e = elem.getAsJsonObject();
            edges.add(new Edge(e.get("emitter").getAsString(), number(e, "emitterPort"),
                    e.get("receiver").getAsString(), number(e, "receiverPort")));
        }
        return new Topology(nodes, edges, revision, false);
    }

    record Field(String id, String name, String type, String value, boolean writable, List<String> options,
            String description, Map<String,String> optionLabels) {}
    record Detail(Item item, String revision, List<Field> fields, Map<String,List<Field>> channels,
            int total, int page, int size) {}

    @GET @Path("/detail") @RolesAllowed(WIRES)
    public Response detail(@QueryParam("pid") String pid, @QueryParam("page") int page, @QueryParam("q") String q,
            @QueryParam("fresh") boolean fresh, @QueryParam("locale") String locale) {
        if (locale != null && !BundleLabels.supported(locale)) { return error(400, "INVALID_ARGUMENT"); }
        if (pid == null || page < 0 || q != null && q.length() > 512) { return error(400, "INVALID_ARGUMENT"); }
        try {
            Item item = registry().get(pid);
            if (item == null) { return error(404, "NOT_FOUND"); }
            return json(200, indexes.get(item, this::read, fresh, locale, configuration)
                    .page(page, q == null ? "" : q.toLowerCase(Locale.ROOT)));
        } catch (Rejected e) { return rejected(e); }
        catch (KuraException | RuntimeException e) { return error(503, "READ_FAILED"); }
    }

    /** One explicitly selected asset, never the complete driver or gateway. */
    @GET @Path("/channels") @RolesAllowed(WIRES)
    public Response channels(@Context HttpServletRequest request, @Context SecurityContext context,
            @QueryParam("pid") String pid) {
        return audited(request, context, "asset.channels", () -> {
            if (pid == null || pid.isBlank()) { return error(400, "INVALID_ARGUMENT"); }
            try {
                Item item = registry().get(pid);
                if (item == null || !"asset".equals(item.kind)) { return error(404, "NOT_FOUND"); }
                var index = indexes.get(item, this::read, true);
                if (index.channels().size() > 4096 || index.weight() > 65536) { return error(413, "RESOURCE_EXHAUSTED"); }
                var result = json(200, new ChannelFile(pid, index.revision(), index.channels()));
                if (result.getEntity().toString().getBytes(StandardCharsets.UTF_8).length > 8 * 1024 * 1024) {
                    return error(413, "RESOURCE_EXHAUSTED");
                }
                return result;
            } catch (Rejected e) { return rejected(e); }
            catch (KuraException | RuntimeException e) { return error(503, "READ_FAILED"); }
        });
    }

    record ChannelFile(String pid, String revision, List<DetailCache.Channel> channels) {}

    private static Response audited(HttpServletRequest request, SecurityContext context, String action,
            java.util.function.Supplier<Response> operation) {
        String user;
        try { user = LocalRequest.principal(request, context); }
        catch (SecurityException e) { return error(403, "FORBIDDEN"); }
        Response response = operation.get();
        LocalRequest.audit(user, action, Integer.toString(response.getStatus()));
        return response;
    }

    static Detail describe(Item item, View view, int page, String query) {
        return buildIndex(item, view).page(page, query);
    }

    static DetailCache.Index buildIndex(Item item, View view) {
        return buildIndex(item, view, null, null);
    }

    static DetailCache.Index buildIndex(Item item, View view, String locale, ConfigurationService configuration) {
        // No locale is the original wire/CSV contract. Localized labels never enter that export.
        var labels = locale == null ? null : BundleLabels.workspace(view.config,
                locale, configuration, item.kind.equals("asset"));
        List<AD> base = new ArrayList<>();
        Map<String, List<AD>> channels = new TreeMap<>();
        var props = view.config.getConfigurationProperties();
        var definition = view.config.getDefinition();
        if (definition != null) {
            for (AD ad : definition.getAD()) {
                String key = ad.getId();
                int split = item.kind.equals("asset") ? key.indexOf('#') : -1;
                if (split < 1) { base.add(ad); }
                else {
                    String channel = key.substring(0, split);
                    channels.computeIfAbsent(channel, ignored -> new ArrayList<>()).add(ad);
                }
            }
        }
        boolean write = view.revision != null;
        var rows = channels.entrySet().stream().map(e ->
                new DetailCache.Channel(e.getKey(), fields(e.getValue(), props, write, labels))).toList();
        return new DetailCache.Index(item, view.revision, fields(base, props, write, labels), rows,
                definition == null ? 0 : definition.getAD().size());
    }

    private static List<Field> fields(List<AD> definitions, Map<String,Object> values, boolean writable,
            BundleLabels labels) {
        List<Field> result = new ArrayList<>();
        for (AD ad : definitions) {
            if (ad.getType() == null || ad.getType() == Scalar.PASSWORD || INTERNAL.contains(ad.getId())
                    || (labels != null && labels.password(ad))) { continue; }
            Object value = values.get(ad.getId());
            if (value != null && !(value instanceof String || value instanceof Boolean || value instanceof Number
                    || value instanceof Character)) { continue; }
            var options = ad.getOption() == null ? List.<String>of() : ad.getOption().stream().map(o -> o.getValue()).toList();
            String name = ad.getName() == null ? ad.getId() : ad.getName();
            Map<String,String> optionLabels = null;
            if (labels != null) {
                name = labels.name(ad);
                if (!options.isEmpty()) {
                    for (var option : ad.getOption()) {
                        String label = labels.option(ad, option);
                        if (option.getValue().equals(label)) continue;
                        if (optionLabels == null) optionLabels = new LinkedHashMap<>();
                        optionLabels.put(option.getValue(), label);
                    }
                }
            }
            result.add(new Field(ad.getId(), name, ad.getType().name(),
                    value == null ? ad.getDefault() : value.toString(), writable && editable(ad), options,
                    labels == null ? null : labels.description(ad), optionLabels));
        }
        return List.copyOf(result);
    }

    private static boolean editable(AD ad) {
        return ad.getType() != null && ad.getCardinality() == 0 && !INTERNAL.contains(ad.getId()) && ad.getType() != Scalar.PASSWORD
                && ad.getType() != Scalar.CHAR && !ad.getId().endsWith("#+name");
    }

    static Object convert(AD ad, String text) {
        if (text == null || !editable(ad) || text.getBytes(StandardCharsets.UTF_8).length > 16384) {
            throw new IllegalArgumentException();
        }
        if (ad.getOption() != null && !ad.getOption().isEmpty()
                && ad.getOption().stream().noneMatch(option -> text.equals(option.getValue()))) {
            throw new IllegalArgumentException();
        }
        return switch (ad.getType()) {
        case BOOLEAN -> {
            if (!"true".equals(text) && !"false".equals(text)) { throw new IllegalArgumentException(); }
            yield Boolean.valueOf(text);
        }
        case STRING -> text;
        case LONG -> Long.valueOf(text);
        case INTEGER -> Integer.valueOf(text);
        case SHORT -> Short.valueOf(text);
        case BYTE -> Byte.valueOf(text);
        case FLOAT -> Float.valueOf(text);
        case DOUBLE -> Double.valueOf(text);
        default -> throw new IllegalArgumentException();
        };
    }

    record Patch(String pid, String revision, Map<String, String> changes) {}

    @POST @Path("/properties") @RolesAllowed(WIRES) @Consumes(MediaType.APPLICATION_JSON)
    public Response update(@Context HttpServletRequest request, @Context SecurityContext context, String body) {
        return audited(request, context, "component.edit", () -> update(body));
    }

    private Response update(String body) {
        boolean dispatched = false;
        try {
            if (body == null || body.length() > 128 * 1024 || body.getBytes(StandardCharsets.UTF_8).length > 128 * 1024) { return error(400, "INVALID_ARGUMENT"); }
            var patch = JSON.fromJson(body, Patch.class);
            if (patch == null || patch.pid == null || patch.changes == null || patch.changes.isEmpty()
                    || patch.changes.size() > 64 || patch.revision == null) { return error(400, "INVALID_ARGUMENT"); }
            if (!registry().containsKey(patch.pid)) { return error(404, "NOT_FOUND"); }
            var current = revisions.readRevisionView(patch.pid);
            if (!patch.revision.equals(current.revision())) { return error(409, "CONFLICT"); }
            var changes = new HashMap<String, Object>();
            for (var attr : current.configuration().getDefinition().getAD()) {
                if (patch.changes.containsKey(attr.getId())) {
                    changes.put(attr.getId(), convert(attr, patch.changes.get(attr.getId())));
                }
            }
            if (changes.size() != patch.changes.size()) { return error(400, "INVALID_ARGUMENT"); }
            dispatched = true;
            revisions.updateRevision(patch.pid, patch.revision, changes);
            return json(200, Map.of("submitted", true));
        } catch (Rejected e) { return rejected(e); }
        catch (KuraException | RuntimeException e) {
            return dispatched ? error(503, "OUTCOME_UNKNOWN") : error(400, "INVALID_ARGUMENT");
        } finally {
            if (dispatched) { indexes.clear(); }
        }
    }

    record Move(String pid, double x, double y) {}
    record Layout(String revision, List<Move> moves, List<Edge> edges) {}

    // Boxed values distinguish an omitted coordinate or port from a deliberate zero.
    record Placement(String pid, Double x, Double y) {}
    record Link(String emitter, Integer emitterPort, String receiver, Integer receiverPort) {
        MultiportWireConfiguration wire() {
            if (emitter == null || receiver == null || emitterPort == null || receiverPort == null) {
                throw new IllegalArgumentException();
            }
            return new MultiportWireConfiguration(emitter, receiver, emitterPort, receiverPort);
        }
    }
    record Delta(String revision, List<Placement> moves, List<Link> added, List<Link> removed) {
        void submit(WireGraphService service) throws KuraException {
            if (revision == null || moves == null || added == null || removed == null
                    || moves.size() > 4096 || added.size() > 4096 || removed.size() > 4096) {
                throw new IllegalArgumentException();
            }
            Map<String, WireGraphService.Position> points = new HashMap<>();
            for (Placement move : moves) {
                if (move == null || move.pid == null || move.x == null || move.y == null
                        || !Double.isFinite(move.x) || !Double.isFinite(move.y)
                        || Math.abs(move.x) > 1e6 || Math.abs(move.y) > 1e6
                        || points.put(move.pid, new WireGraphService.Position(move.x.floatValue(),
                                move.y.floatValue())) != null) {
                    throw new IllegalArgumentException();
                }
            }
            if (added.stream().anyMatch(java.util.Objects::isNull) || removed.stream().anyMatch(java.util.Objects::isNull)) { throw new IllegalArgumentException(); }
            service.updateLayoutIfUnchanged(revision, points, added.stream().map(Link::wire).toList(),
                    removed.stream().map(Link::wire).toList());
        }
    }

    @POST @Path("/layout/delta") @RolesAllowed(WIRES) @Consumes(MediaType.APPLICATION_JSON)
    public Response saveDelta(@Context HttpServletRequest request, @Context SecurityContext context, String body) {
        return audited(request, context, "graph.delta", () -> saveDelta(body));
    }

    private Response saveDelta(String body) {
        try {
            if (body == null || body.length() > 512 * 1024 || body.getBytes(StandardCharsets.UTF_8).length > 512 * 1024) {
                return error(400, "INVALID_ARGUMENT");
            }
            Delta delta = JSON.fromJson(body, Delta.class);
            if (delta == null) { return error(400, "INVALID_ARGUMENT"); }
            delta.submit(graph);
            return json(200, Map.of("submitted", true));
        } catch (Rejected e) { return rejected(e); }
        catch (com.google.gson.JsonParseException | IllegalArgumentException e) { return error(400, "INVALID_ARGUMENT"); }
        catch (KuraException | RuntimeException e) { return error(503, "OUTCOME_UNKNOWN"); }
    }

    @POST @Path("/layout") @RolesAllowed(WIRES) @Consumes(MediaType.APPLICATION_JSON)
    public Response saveLayout(@Context HttpServletRequest request, @Context SecurityContext context, String body) {
        return audited(request, context, "graph.layout", () -> saveLayout(body));
    }

    private Response saveLayout(String body) {
        boolean dispatched = false;
        try {
            if (body == null || body.length() > 512 * 1024 || body.getBytes(StandardCharsets.UTF_8).length > 512 * 1024) { return error(400, "INVALID_ARGUMENT"); }
            var change = JSON.fromJson(body, Layout.class);
            if (change == null || change.revision == null || change.moves == null || change.edges == null
                    || change.moves.size() > 511 || change.edges.size() > 4096) { return error(400, "INVALID_ARGUMENT"); }
            var current = graph.getForEditing(Set.of());
            if (!change.revision.equals(current.views().get(GRAPH).revision())) { return error(409, "CONFLICT"); }
            Map<String, String> guards = new HashMap<>();
            current.views().forEach((pid, view) -> guards.put(pid, view.revision()));
            var layout = layout(current.graph(), change);
            dispatched = true;
            graph.updateIfUnchanged(layout, List.of(), guards);
            return json(200, Map.of("submitted", true));
        } catch (Rejected e) { return rejected(e); }
        catch (KuraException | RuntimeException e) {
            return dispatched ? error(503, "OUTCOME_UNKNOWN") : error(400, "INVALID_ARGUMENT");
        } finally {
            if (dispatched) { indexes.clear(); }
        }
    }

    // Use only IDs and rendering properties. Submitting full factory properties would recreate WireAssets.
    static WireGraphConfiguration layout(WireGraphConfiguration current, Layout change) {
        Map<String, Move> moves = new HashMap<>();
        for (Move move : change.moves) {
            if (!Double.isFinite(move.x) || !Double.isFinite(move.y) || Math.abs(move.x) > 1e6
                    || Math.abs(move.y) > 1e6 || moves.put(move.pid, move) != null) {
                throw new IllegalArgumentException();
            }
        }
        List<WireComponentConfiguration> nodes = new ArrayList<>();
        for (WireComponentConfiguration existing : current.getWireComponentConfigurations()) {
            String pid = existing.getConfiguration().getPid();
            var rendering = new HashMap<>(existing.getProperties());
            Move move = moves.remove(pid);
            if (move != null) {
                rendering.put("position.x", (float) move.x);
                rendering.put("position.y", (float) move.y);
            }
            nodes.add(new WireComponentConfiguration(new ComponentConfiguration() {
                public String getPid() { return pid; }
                public OCD getDefinition() { return null; }
                public OCD getLocalizedDefinition(String locale) { return null; }
                public Map<String, Object> getConfigurationProperties() { return null; }
            }, rendering));
        }
        if (!moves.isEmpty()) { throw new IllegalArgumentException(); }
        // WireGraphService validates endpoint membership, port ranges and duplicate wires before dispatch.
        return new WireGraphConfiguration(nodes, change.edges.stream().map(Edge::asWire).toList());
    }
}
