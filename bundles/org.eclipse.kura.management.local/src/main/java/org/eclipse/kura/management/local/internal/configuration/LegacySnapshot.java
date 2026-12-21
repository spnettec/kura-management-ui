/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.io.*;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.stream.*;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.eclipse.kura.configuration.metatype.Scalar;

/** Web2 ESF XML and typed configs JSON. Read one property at a time so the
 * formatted 30k-channel files need neither a DOM nor a whole Gson tree. */
final class LegacySnapshot {
    private static final String NS = "http://eurotech.com/esf/2.0";
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Map<Scalar, Class<?>> TYPES = Map.of(Scalar.BOOLEAN, Boolean.class, Scalar.INTEGER, Integer.class,
            Scalar.LONG, Long.class, Scalar.STRING, String.class, Scalar.DOUBLE, Double.class, Scalar.FLOAT, Float.class,
            Scalar.CHAR, Character.class, Scalar.BYTE, Byte.class, Scalar.SHORT, Short.class);
    private static final String INVALID = "INVALID_FILE";
    final Map<String,Map<String,Object>> entries = new LinkedHashMap<>();
    private int count;
    int protectedFields;

    static LegacySnapshot read(InputStream input, String format) throws Exception {
        var result = new LegacySnapshot();
        if ("xml".equals(format)) result.xml(input);
        else if ("json".equals(format)) result.json(input);
        else throw new Invalid(400, "INVALID_ARGUMENT");
        check(!result.entries.isEmpty(), INVALID);
        return result;
    }

    // JSON and CSV allow characters that XML 1.0 cannot represent. Reject
    // them up front so an accepted edit cannot poison a later recovery file.
    static boolean encodable(String value) {
        return value != null && value.codePoints().allMatch(c -> c == 9 || c == 10 || c == 13
                || c >= 0x20 && c <= 0xD7FF || c >= 0xE000 && c <= 0xFFFD || c >= 0x10000);
    }

    static Object scalar(Scalar type, String value) {
        check(value != null && value.length() <= 262144, INVALID);
        return switch (type) {
            case STRING -> { check(encodable(value), INVALID); yield value; }
            case CHAR -> { check(value.length() == 1 && encodable(value), INVALID); yield value.charAt(0); }
            case BOOLEAN -> {
                check("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value), INVALID);
                yield Boolean.valueOf(value);
            }
            case INTEGER -> Integer.valueOf(value);
            case SHORT -> Short.valueOf(value);
            case BYTE -> Byte.valueOf(value);
            case LONG -> Long.valueOf(value);
            case DOUBLE -> { var n = Double.valueOf(value); check(Double.isFinite(n), INVALID); yield n; }
            case FLOAT -> { var n = Float.valueOf(value); check(Float.isFinite(n), INVALID); yield n; }
            default -> throw new Invalid(422, "PROTECTED_PROPERTY");
        };
    }

    private void component(String pid, Map<String,Object> values) {
        check(encodable(pid) && (ComponentResource.valid(pid) || ComponentResource.USER_STORE.equals(pid)), "INVALID_PID");
        check(entries.size() < 4096, "RESOURCE_EXHAUSTED");
        check(entries.put(pid,values) == null, "DUPLICATE_PID");
    }

    private void put(Map<String,Object> target, String name, Scalar type, List<String> values,
            boolean array, String container, boolean encrypted) throws Exception {
        check(encodable(name) && !name.isBlank() && name.length() <= 512
                && name.codePoints().noneMatch(Character::isISOControl), INVALID);
        check(++count <= 500000 && target.size() < 8192, "RESOURCE_EXHAUSTED");
        check(!target.containsKey(name), "DUPLICATE_PROPERTY");
        if (type == Scalar.PASSWORD || encrypted || !ConfigurationView.safeForExport(name, "")) {
            // Keep a marker for duplicate detection, never the supplied credential.
            target.put(name, null);
            protectedFields++;
            return;
        }
        check(values.size() <= 256 && (array || values.size() == 1 && container == null), INVALID);
        if (!array) {
            target.put(name, scalar(type, values.get(0)));
        } else if ("LIST".equals(container) || "VECTOR".equals(container)) {
            List<Object> list = "LIST".equals(container) ? new ArrayList<>() : new Vector<>();
            for (String value : values) list.add(scalar(type, value));
            target.put(name, list);
        } else {
            Class<?> clazz = TYPES.get(type);
            if (container != null) {
                check("PRIMITIVE_ARRAY".equals(container) && type != Scalar.STRING, INVALID);
                clazz = (Class<?>) clazz.getField("TYPE").get(null);
            }
            Object result = Array.newInstance(clazz, values.size());
            for (int i=0; i<values.size(); i++) Array.set(result, i, scalar(type, values.get(i)));
            target.put(name,result);
        }
    }

    private void json(InputStream input) throws Exception {
        var reader = JSON.newJsonReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
        reader.beginObject();
        check("configs".equals(reader.nextName()), INVALID);
        reader.beginArray();
        while (reader.hasNext()) {
            String pid = null;
            Map<String,Object> values = null;
            Set<String> seen = new HashSet<>();
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                check(seen.add(key), INVALID);
                switch (key) {
                    case "pid" -> {
                        check(pid == null && reader.peek() == JsonToken.STRING, INVALID);
                        pid = reader.nextString();
                    }
                    case "properties" -> {
                        check(values == null, INVALID);
                        values = new LinkedHashMap<>();
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String name = reader.nextName();
                            var field = WireDocument.strict(reader, 0).getAsJsonObject();
                            check(field.size() == 2 && field.has("type") && field.has("value"), INVALID);
                            check(field.get("type").isJsonPrimitive() && field.get("type").getAsJsonPrimitive().isString(), INVALID);
                            var type = Scalar.valueOf(field.get("type").getAsString());
                            var value = field.get("value");
                            var array = value.isJsonArray();
                            List<String> data = new ArrayList<>();
                            if (array) {
                                check(value.getAsJsonArray().size() <= 256, "RESOURCE_EXHAUSTED");
                                for (var element : value.getAsJsonArray()) data.add(literal(type, element));
                            } else data.add(literal(type,value));
                            put(values, name, type, data, array, null, false);
                        }
                        reader.endObject();
                    }
                    // The snapshot DTO may also carry an OCD. Never trust uploaded definitions.
                    case "definition", "ocd" -> reader.skipValue();
                    default -> throw new Invalid(422, INVALID);
                }
            }
            reader.endObject();
            check(values != null, INVALID);
            component(pid, values);
        }
        reader.endArray();
        reader.endObject();
        check(reader.peek() == JsonToken.END_DOCUMENT, INVALID);
    }

    private static String literal(Scalar type, JsonElement value) {
        var p = value.getAsJsonPrimitive();
        check(switch(type) {
            case STRING, PASSWORD, CHAR -> p.isString();
            case BOOLEAN -> p.isBoolean();
            default -> p.isNumber();
        }, INVALID);
        return p.getAsString();
    }

    private void xml(InputStream input) throws Exception {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
        var r = factory.createXMLStreamReader(input);
        try {
            check(next(r,"configurations"), INVALID);
            while (next(r,"configuration")) {
                String pid = r.getAttributeValue(null,"pid");
                Map<String,Object> fields = new LinkedHashMap<>();
                check(next(r,"properties"), INVALID);
                while (next(r,"property")) {
                    String name = r.getAttributeValue(null,"name");
                    Scalar type = Scalar.fromValue(r.getAttributeValue(null,"type"));
                    boolean array = flag(r,"array"), encrypted = flag(r,"encrypted");
                    String container = r.getAttributeValue(null,"container");
                    List<String> data = new ArrayList<>();
                    while (next(r,"value")) {
                        check(data.size()<256, "RESOURCE_EXHAUSTED");
                        data.add(r.getElementText());
                    }
                    put(fields,name,type,data,array,container,encrypted);
                }
                check(!next(r,"properties"), INVALID);
                component(pid, fields);
            }
            while (r.hasNext()) {
                int event = r.next();
                check(event == XMLStreamConstants.END_DOCUMENT || event == XMLStreamConstants.COMMENT
                        || r.isWhiteSpace(), INVALID);
            }
        } finally { r.close(); }
    }

    private static boolean flag(XMLStreamReader r, String key) {
        String value = r.getAttributeValue(null,key);
        check(value == null || "true".equals(value) || "false".equals(value), INVALID);
        return "true".equals(value);
    }

    private static boolean next(XMLStreamReader r, String expected) throws XMLStreamException {
        int event = r.nextTag();
        if (event == XMLStreamConstants.END_ELEMENT) return false;
        check(event == XMLStreamConstants.START_ELEMENT && NS.equals(r.getNamespaceURI())
                && expected.equals(r.getLocalName()), INVALID);
        return true;
    }
}
