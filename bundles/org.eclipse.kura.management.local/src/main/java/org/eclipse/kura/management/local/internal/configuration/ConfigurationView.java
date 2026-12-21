// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Collection;
import java.util.regex.Pattern;
import org.eclipse.kura.management.local.internal.BundleLabels;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.ConfigurationConstraints;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;

/** Explicit projection: never reflect/serialize arbitrary component objects or password values. */
final class ConfigurationView {
    static final int MAX_BYTES = 512 * 1024;
    private static final Pattern SENSITIVE = Pattern.compile(
            "password|passwd|secret|token|credential|private[._-]?key|api[._-]?key", Pattern.CASE_INSENSITIVE);

    static final class Rejected extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;
        Rejected(String code) { super(code); this.code = code; }
    }

    private static final class Budget {
        private int remaining = MAX_BYTES;
        String text(String value) throws Rejected {
            if (value == null) { return ""; }
            int bytes = value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 16384 || bytes > this.remaining) { throw new Rejected("RESOURCE_EXHAUSTED"); }
            this.remaining -= bytes;
            return value;
        }
    }

    private ConfigurationView() { }

    static JsonObject read(ComponentConfiguration component, String locale, int page, String selected) throws Rejected {
        return read(component, locale, page, selected, null);
    }

    static JsonObject read(ComponentConfiguration component, String locale, int page, String selected,
            ConfigurationService configuration) throws Rejected {
        if (component == null) { throw new Rejected("NOT_FOUND"); }
        Budget budget = new Budget();
        JsonObject result = new JsonObject();
        result.addProperty("pid", budget.text(component.getPid()));
        result.addProperty("locale", locale);
        OCD definition = component.getLocalizedDefinition(locale);
        if (definition == null) { definition = component.getDefinition(); }
        Map<String, AD> attributes = new TreeMap<>();
        Map<String, AD> authority = new TreeMap<>();
        OCD base = component.getDefinition();
        if (base != null && base.getAD() != null) {
            if (base.getAD().size() > 8192) { throw new Rejected("RESOURCE_EXHAUSTED"); }
            for (AD attribute : base.getAD()) {
                if (attribute != null && attribute.getId() != null && authority.put(attribute.getId(), attribute) != null) {
                    throw new Rejected("UNSUPPORTED");
                }
            }
        }
        if (definition != null) {
            String name = definition.getName();
            String help = definition.getDescription();
            result.addProperty("name", budget.text(name == null || name.isBlank() || name.startsWith("%") ? component.getPid() : name));
            result.addProperty("description", budget.text(help != null && help.startsWith("%") ? null : help));
            List<AD> values = definition.getAD();
            if (values != null) {
                if (values.size() > 8192) { throw new Rejected("RESOURCE_EXHAUSTED"); }
                for (AD attribute : values) {
                    if (attribute != null && attribute.getId() != null) {
                        if (attributes.put(attribute.getId(), attribute) != null) {
                            throw new Rejected("UNSUPPORTED");
                        }
                    }
                }
            }
        }
        Map<String, Object> properties = component.getConfigurationProperties();
        if (properties == null) { properties = Map.of(); }
        if (properties.size() > 8192) { throw new Rejected("RESOURCE_EXHAUSTED"); }
        TreeSet<String> keys = new TreeSet<>(attributes.keySet());
        keys.addAll(authority.keySet());
        keys.addAll(properties.keySet());
        if (keys.size() > 8192) { throw new Rejected("RESOURCE_EXHAUSTED"); }
        JsonArray fields = new JsonArray();
        // A large asset can have thousands of fields. Keep the response bounded
        // and let the client request a specific oversized value by revision.
        int size = keys.size() > 512 ? 128 : 512;
        if (page < 0 || (page > 0 && page >= (keys.size() + size - 1) / size)) {
            throw new Rejected("INVALID_ARGUMENT");
        }
        result.addProperty("fieldCount", keys.size());
        result.addProperty("fieldPage", page);
        result.addProperty("fieldPageSize", size);
        if (selected != null && !keys.contains(selected)) { throw new Rejected("NOT_FOUND"); }
        var labels = BundleLabels.component(component, attributes, locale, configuration);
        var slice = selected != null ? List.of(selected) : keys.stream().skip((long) page * size).limit(size).toList();
        for (String key : slice) {
            AD contract = authority.get(key);
            AD localized = attributes.get(key);
            AD attribute = contract == null ? localized : contract;
            // Localization is presentation, never a substitute for the base contract.
            Scalar type = contract == null ? null : contract.getType();
            Object value = properties.get(key);
            JsonObject field = new JsonObject();
            field.addProperty("id", budget.text(key));
            // The instance PID is already public in this view. OSGi often supplies it
            // without a metatype. Do not infer any other untyped property or CM ID.
            if (attribute == null && ConfigurationService.KURA_SERVICE_PID.equals(key)
                    && value instanceof String pid && pid.equals(component.getPid())) {
                field.addProperty("type", Scalar.STRING.name());
                field.addProperty("present", true);
                field.addProperty("editable", false);
                field.addProperty("redacted", false);
                field.addProperty("value", budget.text(pid));
                fields.add(field);
                continue;
            }
            field.addProperty("type", type == null ? "UNKNOWN" : type.name());
            field.addProperty("present", properties.containsKey(key) && value != null);
            if (attribute != null) {
                field.addProperty("name", budget.text(labels.name(attribute)));
                field.addProperty("description", budget.text(labels.description(attribute)));
            }
            if (contract != null) {
                field.addProperty("cardinality", contract.getCardinality());
                field.addProperty("valueShape", ConfigurationConstraints.isScalarValue(contract, value)
                        ? "SCALAR" : contract.getCardinality() < 0 ? "COLLECTION" : "ARRAY");
                field.addProperty("required", contract.isRequired());
            }
            boolean sensitive = type == Scalar.PASSWORD || (localized != null && localized.getType() == Scalar.PASSWORD)
                    || SENSITIVE.matcher(key).find() || containsSecret(value);
            boolean hasOptions = contract != null && contract.getOption() != null && !contract.getOption().isEmpty();
            String unavailable = contract == null ? "NO_METATYPE"
                    : localized != null && !ConfigurationConstraints.sameContract(contract, localized)
                            ? "LOCALIZATION_MISMATCH"
                    : sensitive && hasOptions ? "SECRET_OPTIONS"
                    : (!ConfigurationPatch.editable(contract) || ConfigurationPatch.reserved(key)) ? "UNSUPPORTED_CONTRACT" : null;
            boolean editable = unavailable == null;
            field.addProperty("editable", editable);
            if (unavailable != null) { field.addProperty("readOnlyReason", unavailable); }
            if (editable) { constraints(field, contract, labels, budget, sensitive); }
            // Defaults and secret option lists are never exported.
            JsonElement projected;
            if (!sensitive && type == Scalar.STRING && value instanceof String text && text.length() > 4096) {
                int bytes = text.getBytes(StandardCharsets.UTF_8).length;
                if (selected != null && bytes > MAX_BYTES) { throw new Rejected("RESOURCE_EXHAUSTED"); }
                field.addProperty("bytes", bytes);
                if (selected == null) {
                    field.addProperty("deferred", true);
                    field.addProperty("editable", false);
                    projected = null;
                } else {
                    projected = new JsonPrimitive(text);
                    if (bytes > 12000) { field.addProperty("editable", false); }
                }
            } else {
                projected = sensitive || type == null ? null : value(value, type, budget);
            }
            field.addProperty("redacted", projected == null);
            if (projected == null) {
                field.addProperty("redaction", sensitive ? "SECRET" : "UNSUPPORTED");
            } else {
                field.add("value", projected);
            }
            fields.add(field);
        }
        result.add("properties", fields);
        if (result.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new Rejected("RESOURCE_EXHAUSTED");
        }
        return result;
    }

    private static void constraints(JsonObject field, AD attribute, BundleLabels labels, Budget budget, boolean sensitive) throws Rejected {
        if (attribute == null) { return; }
        if (attribute.getMin() != null) { field.addProperty("min", budget.text(attribute.getMin())); }
        if (attribute.getMax() != null) { field.addProperty("max", budget.text(attribute.getMax())); }
        if (sensitive) { return; }
        var options = attribute.getOption();
        if (options == null || options.isEmpty()) { return; }
        JsonArray values = new JsonArray();
        for (int index = 0; index < options.size(); index++) {
            var option = options.get(index);
            if (option == null || option.getValue() == null) { throw new Rejected("UNSUPPORTED"); }
            JsonObject item = new JsonObject();
            item.addProperty("value", budget.text(option.getValue()));
            item.addProperty("label", budget.text(labels.option(attribute, option)));
            values.add(item);
        }
        field.add("options", values);
    }

    static boolean sensitive(AD attribute, Object value) {
        if (attribute.getType() == Scalar.PASSWORD || SENSITIVE.matcher(attribute.getId()).find()) { return true; }
        try { return containsSecret(value); } catch (Rejected e) { return true; }
    }

    static boolean safeForExport(String key, Object value) {
        try {
            return key != null && !SENSITIVE.matcher(key).find() && !containsSecret(value)
                    && !(value instanceof byte[]) && !(value instanceof Password[]);
        } catch (Rejected excessive) { return false; }
    }

    private static boolean containsSecret(Object value) throws Rejected {
        if (value instanceof Password || value instanceof char[]) { return true; }
        if (value instanceof Collection<?> collection) {
            if (collection.size() > 256) { throw new Rejected("RESOURCE_EXHAUSTED"); }
            for (Object item : collection) { if (item instanceof Password || item instanceof char[]) { return true; } }
        } else if (value != null && value.getClass().isArray()) {
            int size = Array.getLength(value);
            if (size > 256) { throw new Rejected("RESOURCE_EXHAUSTED"); }
            for (int index = 0; index < size; index++) {
                Object item = Array.get(value, index);
                if (item instanceof Password || item instanceof char[]) { return true; }
            }
        }
        return false;
    }

    private static JsonElement value(Object value, Scalar type, Budget budget) throws Rejected {
        if (value == null) { return JsonNull.INSTANCE; }
        if (value instanceof Collection<?> collection) {
            JsonArray result = new JsonArray();
            for (Object item : collection) {
                JsonElement scalar = scalar(item, type, budget);
                if (scalar == null) { return null; }
                result.add(scalar);
            }
            return result;
        }
        if (value.getClass().isArray()) {
            JsonArray result = new JsonArray();
            for (int index = 0; index < Array.getLength(value); index++) {
                JsonElement scalar = scalar(Array.get(value, index), type, budget);
                if (scalar == null) { return null; }
                result.add(scalar);
            }
            return result;
        }
        return scalar(value, type, budget);
    }

    private static JsonElement scalar(Object value, Scalar type, Budget budget) throws Rejected {
        if (value == null) { return JsonNull.INSTANCE; }
        // Numeric values use decimal strings so Java long precision survives the browser/JSON path.
        boolean matches = switch (type) {
            case STRING -> value instanceof String;
            case BOOLEAN -> value instanceof Boolean;
            case BYTE -> value instanceof Byte;
            case SHORT -> value instanceof Short;
            case INTEGER -> value instanceof Integer;
            case LONG -> value instanceof Long;
            case FLOAT -> value instanceof Float && Float.isFinite((Float) value);
            case DOUBLE -> value instanceof Double && Double.isFinite((Double) value);
            case CHAR -> value instanceof Character;
            default -> false;
        };
        if (!matches) { return null; }
        return value instanceof Boolean bool ? new JsonPrimitive(bool) : new JsonPrimitive(budget.text(value.toString()));
    }
}
