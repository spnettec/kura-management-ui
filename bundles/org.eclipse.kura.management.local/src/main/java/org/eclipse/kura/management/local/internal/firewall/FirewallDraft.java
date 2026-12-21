/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.firewall;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;

/** Apply one typed edit to the provider's detached baseline. The browser cannot supply a whole ruleset. */
final class FirewallDraft {
    static final Set<String> LISTS = Set.of("input", "nat", "portForward");
    private static final Set<String> FAMILIES = Set.of("ipv4", "ipv6");

    private FirewallDraft() {}

    static String text(JsonObject obj, String name) {
        var value = obj.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) { throw invalid(); }
        String s = value.getAsString();
        if (s.isBlank() || s.length() > 128 || s.codePoints().anyMatch(Character::isISOControl)) { throw invalid(); }
        return s;
    }

    static int number(JsonObject obj, String name, int low, int high) {
        var value = obj.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[0-9]{1,5}")) { throw invalid(); }
        int result = value.getAsInt();
        if (result < low || result > high) { throw invalid(); }
        return result;
    }

    static void exact(JsonObject obj, String... fields) {
        if (!obj.keySet().equals(Set.of(fields))) { throw invalid(); }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?,?>)) { throw invalid(); }
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> rows(Map<String, Object> candidate, String key) {
        if (!(candidate.get(key) instanceof List<?> list) || list.size() > 256) { throw invalid(); }
        return (List<Object>) list;
    }

    static Map<String, Object> patch(Map<String, Object> before, JsonObject command) {
        String section = text(command, "section");
        String op = text(command, "operation");
        var candidate = new LinkedHashMap<>(before);
        String version = String.valueOf(before.get("schemaVersion"));
        if (!Set.of("3", "4").contains(version)) { throw invalid(); }
        if ("remove".equals(op)) {
            exact(command, "requestId", "editId", "confirmSeconds", "section", "operation", "index");
            if (!LISTS.contains(section)) { throw invalid(); }
            var entries = new java.util.ArrayList<>(rows(before, section));
            int at = number(command, "index", 0, entries.size() - 1);
            if (Boolean.TRUE.equals(object(entries.get(at)).get("automatic"))) { throw invalid(); }
            entries.remove(at);
            candidate.put(section, entries);
        } else {
            exact(command, "requestId", "editId", "confirmSeconds", "section", "operation", "row");
            if (!command.get("row").isJsonObject()) { throw invalid(); }
            JsonObject row = command.getAsJsonObject("row");
            if ("policy".equals(op) && FAMILIES.contains(section)) {
                var policy = new LinkedHashMap<>(object(before.get(section)));
                if ("4".equals(version)) {
                    exact(row, "inputPolicy", "forwardPolicy", "outputPolicy", "allowIcmp");
                    policy.put("outputPolicy", choice(row, "outputPolicy", "drop", "accept"));
                } else { exact(row, "inputPolicy", "forwardPolicy", "allowIcmp"); }
                policy.put("inputPolicy", choice(row, "inputPolicy", "drop", "accept"));
                policy.put("forwardPolicy", choice(row, "forwardPolicy", "drop", "accept"));
                policy.put("allowIcmp", flag(row, "allowIcmp"));
                candidate.put(section, policy);
            } else if ("append".equals(op) && LISTS.contains(section)) {
                var entries = new java.util.ArrayList<>(rows(before, section));
                entries.add(rule(section, row));
                candidate.put(section, entries);
            } else { throw invalid(); }
        }
        if (LISTS.stream().mapToInt(key -> rows(candidate, key).size()).sum() > 256 || candidate.equals(before)) {
            throw invalid();
        }
        return candidate;
    }

    private static String choice(JsonObject row, String name, String a, String b) {
        String value = text(row, name);
        if (!value.equals(a) && !value.equals(b)) { throw invalid(); }
        return value;
    }

    private static boolean flag(JsonObject row, String name) {
        var entry = row.get(name);
        if (entry == null || !entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isBoolean()) { throw invalid(); }
        return entry.getAsBoolean();
    }

    // Address family, source CIDR, interface existence, conflicting rules and effective
    // management reachability remain subject to the authoritative provider validation.
    private static Map<String, Object> rule(String section, JsonObject row) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("family", choice(row, "family", "ipv4", "ipv6"));
        rule.put("protocol", choice(row, "protocol", "tcp", "udp"));
        rule.put("source", text(row, "source"));
        switch (section) {
        case "input":
            exact(row, "family", "protocol", "source", "first", "last");
            int first = number(row, "first", 1, 65535);
            rule.put("ports", Map.of("first", first, "last", number(row, "last", first, 65535)));
            break;
        case "portForward":
            exact(row, "family", "protocol", "source", "inputInterface", "outputInterface", "address", "inPort",
                    "outPort", "masquerade");
            rule.put("inputInterface", text(row, "inputInterface"));
            rule.put("outputInterface", text(row, "outputInterface"));
            rule.put("address", text(row, "address"));
            rule.put("inPort", number(row, "inPort", 1, 65535));
            rule.put("outPort", number(row, "outPort", 1, 65535));
            rule.put("masquerade", flag(row, "masquerade"));
            break;
        case "nat":
            exact(row, "family", "protocol", "source", "inputInterface", "outputInterface", "destination", "masquerade");
            rule.put("inputInterface", text(row, "inputInterface"));
            rule.put("outputInterface", text(row, "outputInterface"));
            rule.put("destination", text(row, "destination"));
            rule.put("masquerade", flag(row, "masquerade"));
            rule.put("ruleType", null);
            rule.put("automatic", false);
            break;
        default: throw invalid();
        }
        return rule;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_ARGUMENT"); }
}
