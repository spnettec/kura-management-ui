/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal;

import java.nio.charset.StandardCharsets;
import com.google.gson.JsonObject;
import java.io.StringReader;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** Small command objects. No arrays, duplicate fields, negative indices or implicit numeric coercion. */
public final class LocalObject {
    private LocalObject() {}

    public static JsonObject strict(String raw, int limit) throws Exception {
        if (raw == null || raw.length() > limit || raw.getBytes(StandardCharsets.UTF_8).length > limit) { throw invalid(); }
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            JsonObject value = object(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) { throw invalid(); }
            return value;
        }
    }

    private static JsonObject object(JsonReader reader, int depth) throws Exception {
        if (depth > 4 || reader.peek() != JsonToken.BEGIN_OBJECT) { throw invalid(); }
        reader.beginObject(); JsonObject value = new JsonObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (name.length() > 64 || value.has(name) || value.size() >= 16) { throw invalid(); }
            switch (reader.peek()) {
                case STRING: value.addProperty(name, reader.nextString()); break;
                case NUMBER:
                    String number = reader.nextString();
                    if (!number.matches("0|[1-9][0-9]{0,18}")) { throw invalid(); }
                    value.addProperty(name, Long.parseLong(number)); break;
                case BOOLEAN: value.addProperty(name, reader.nextBoolean()); break;
                case BEGIN_OBJECT: value.add(name, object(reader, depth + 1)); break;
                default: throw invalid();
            }
        }
        reader.endObject(); return value;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("PROTOCOL_MISMATCH"); }
}
