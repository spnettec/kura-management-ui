/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** The persisted graph contains endpoints and presentation only. Component properties
 * travel separately through the same guarded plan, never through the layout editor. */
final class WireDocument {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setStrictness(Strictness.STRICT).create();
    private static final int LIMIT = 256 * 1024;
    private final JsonObject root;
    private final JsonArray components;
    private final JsonArray wires;
    private final Map<String,JsonObject> index = new LinkedHashMap<>();

    static JsonElement strict(JsonReader reader, int depth) throws IOException {
        check(depth < 16, "INVALID_ARGUMENT");
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            JsonObject object = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                check(!object.has(key) && object.size() < 8192, "DUPLICATE_OR_OVERSIZE");
                object.add(key, strict(reader, depth + 1));
            }
            reader.endObject();
            return object;
        }
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            JsonArray list = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) {
                check(list.size() < 16384, "RESOURCE_EXHAUSTED");
                list.add(strict(reader, depth + 1));
            }
            reader.endArray();
            return list;
        }
        return JSON.fromJson(reader, JsonElement.class);
    }

    static JsonObject parse(String source) {
        try (var reader = JSON.newJsonReader(new StringReader(source))) {
            var value = strict(reader, 0).getAsJsonObject();
            check(reader.peek() == JsonToken.END_DOCUMENT, "INVALID_ARGUMENT");
            return value;
        } catch (IOException ex) { throw new Invalid(400, "INVALID_ARGUMENT"); }
    }

    WireDocument(String data) {
        check(data != null && data.getBytes(StandardCharsets.UTF_8).length <= LIMIT, "GRAPH_TOO_LARGE");
        root = parse(data);
        components = root.getAsJsonArray("components");
        wires = root.getAsJsonArray("wires");
        check(components != null && wires != null && components.size() <= 4096, "INVALID_GRAPH");
        for (JsonElement node : components) {
            var value = node.getAsJsonObject();
            String pid = text(value, "pid");
            check(ComponentResource.valid(pid) && index.put(pid, value) == null && !GRAPH.equals(pid), "INVALID_GRAPH");
            count(value, "inputPortCount"); count(value, "outputPortCount");
            var rendering = value.getAsJsonObject("renderingProperties");
            if (rendering != null && rendering.has("position")) {
                var pos = rendering.getAsJsonObject("position");
                coordinate(pos,"x"); coordinate(pos,"y");
            }
        }
        Set<Edge> unique = new HashSet<>();
        for (JsonElement link : wires) {
            var wire = link.getAsJsonObject();
            String a = text(wire,"emitter"), b = text(wire,"receiver");
            int output = count(wire, "emitterPort"), input = count(wire, "receiverPort");
            check(index.containsKey(a) && index.containsKey(b)
                    && output < count(index.get(a), "outputPortCount") && input < count(index.get(b), "inputPortCount")
                    && unique.add(new Edge(a,output,b,input)), "INVALID_EDGE");
        }
    }

    private record Edge(String from, int output, String to, int input) {}

    private static String text(JsonObject object, String key) {
        var value = object.getAsJsonPrimitive(key);
        check(value != null && value.isString(), "INVALID_GRAPH");
        return value.getAsString();
    }

    private static int count(JsonObject obj, String name) {
        if (!obj.has(name)) return 0;
        var v = obj.getAsJsonPrimitive(name);
        check(v.isNumber(), "INVALID_PORT");
        int n = v.getAsBigDecimal().intValueExact();
        check(n >= 0 && n <= 1024, "INVALID_PORT");
        return n;
    }

    private static void coordinate(JsonObject pos, String key) {
        var v = pos.getAsJsonPrimitive(key);
        check(v != null && v.isNumber() && Math.abs(v.getAsDouble()) <= 1_000_000, "INVALID_POSITION");
    }

    Set<String> pids() { return Collections.unmodifiableSet(index.keySet()); }
    int edges() { return wires.size(); }

    void verifyPorts(String pid, FactoryCatalog.Type type) {
        int inputs = count(index.get(pid), "inputPortCount"), outputs = count(index.get(pid), "outputPortCount");
        check(type != null && type.accepts(inputs, outputs), "INVALID_PORT");
    }

    void add(String pid, FactoryCatalog.Type type, int inputs, int outputs, double x, double y) {
        check(!index.containsKey(pid), "ALREADY_PLACED");
        check(type.accepts(inputs,outputs), "INVALID_PORT");
        check(Math.abs(x) <= 1_000_000 && Math.abs(y) <= 1_000_000, "INVALID_POSITION");
        var node = new JsonObject();
        node.addProperty("pid", pid);
        node.addProperty("inputPortCount", inputs);
        node.addProperty("outputPortCount", outputs);
        var rendering = new JsonObject();
        var position = new JsonObject();
        position.addProperty("x",x); position.addProperty("y",y);
        rendering.add("position",position);
        rendering.add("inputPortNames",new JsonObject());
        rendering.add("outputPortNames",new JsonObject());
        node.add("renderingProperties", rendering);
        components.add(node);
        index.put(pid,node);
    }

    int detach(String pid) {
        var node = index.remove(pid);
        check(node != null, "NOT_PLACED");
        components.remove(node);
        int before = wires.size();
        wires.asList().removeIf(e -> pid.equals(text(e.getAsJsonObject(),"emitter"))
                || pid.equals(text(e.getAsJsonObject(),"receiver")));
        return before - wires.size();
    }

    String encode() {
        String data = JSON.toJson(root);
        check(data.getBytes(StandardCharsets.UTF_8).length <= LIMIT, "GRAPH_TOO_LARGE");
        return data;
    }

    boolean same(WireDocument other) { return root.equals(other.root); }
}
