/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.management.local.internal.configuration;

import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.Vector;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.eclipse.kura.configuration.ConfigurationConstraints;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Reason;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Rejected;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.Scalar;

/** The dynamic values here are Kura metatype fields, not arbitrary local commands. */
final class ConfigurationPatch {
    private ConfigurationPatch() { }

    private static final Set<String> INTERNAL = Set.of("kura.service.pid", "service.pid", "service.factoryPid",
            "component.id", "component.name", "service.bundleLocation", "driver.pid");
    static boolean reserved(String key) { return INTERNAL.contains(key); }

    static boolean editable(AD ad) {
        return ConfigurationConstraints.field(ad) == ConfigurationConstraints.Status.SATISFIED;
    }

    static Map<String, Object> convert(ConfigurationRevisionService.ReadView read, JsonObject properties, String locale)
            throws Rejected {
        var component = read.configuration();
        var definition = component.getDefinition();
        if (definition == null || definition.getAD() == null || properties == null
                || properties.size() == 0 || properties.size() > 64) { throw invalid(); }
        var attributes = index(definition);
        var localized = index(component.getLocalizedDefinition(locale));
        Map<String, Object> patch = new HashMap<>();
        for (var entry : properties.entrySet()) {
            String key = entry.getKey();
            AD attribute = attributes.get(key);
            if (attribute == null || reserved(key) || !editable(attribute)
                    || localized.containsKey(key) && !ConfigurationConstraints.sameContract(attribute, localized.get(key))) {
                throw invalid();
            }
            Object current = component.getConfigurationProperties().get(key);
            if (ConfigurationView.sensitive(attribute, current)
                    && attribute.getOption() != null && !attribute.getOption().isEmpty()) { throw invalid(); }
            Object value = convert(attribute, entry.getValue(), current);
            if (ConfigurationConstraints.value(attribute, value) != ConfigurationConstraints.Status.SATISFIED) {
                throw invalid();
            }
            patch.put(key, value);
        }
        return patch;
    }

    private static Map<String, AD> index(org.eclipse.kura.configuration.metatype.OCD definition) throws Rejected {
        Map<String, AD> fields = new HashMap<>();
        if (definition != null && definition.getAD() != null) {
            for (AD attribute : definition.getAD()) {
                if (attribute == null || attribute.getId() == null || fields.put(attribute.getId(), attribute) != null) {
                    throw new Rejected(Reason.UNSUPPORTED);
                }
            }
        }
        return fields;
    }

    private static Object convert(AD attribute, JsonElement input, Object current) throws Rejected {
        if (attribute.getType() == null) { throw new Rejected(Reason.UNSUPPORTED); }
        int cardinality = attribute.getCardinality();
        if (ConfigurationConstraints.isScalarValue(attribute, current)) { return scalar(attribute.getType(), input); }
        if (!input.isJsonArray() || input.getAsJsonArray().size() > Math.min(256L, Math.abs((long) cardinality))) {
            throw invalid();
        }
        var values = input.getAsJsonArray();
        if (cardinality < 0) {
            // Preserve the current public collection shape so the Core snapshot
            // does not alternate LIST/VECTOR after an otherwise ordinary edit.
            java.util.Collection<Object> result = current instanceof java.util.List<?>
                    && !(current instanceof Vector<?>) ? new java.util.ArrayList<>() : new Vector<>();
            for (JsonElement value : values) { result.add(scalar(attribute.getType(), value)); }
            return result;
        }
        Class<?> type = switch (attribute.getType()) {
            case STRING -> String.class; case BOOLEAN -> Boolean.class; case BYTE -> Byte.class;
            case SHORT -> Short.class; case INTEGER -> Integer.class; case LONG -> Long.class;
            case FLOAT -> Float.class; case DOUBLE -> Double.class; case CHAR -> Character.class;
            case PASSWORD -> Password.class;
        };
        if (current != null && current.getClass().isArray()
                && current.getClass().getComponentType().isPrimitive()) {
            Class<?> primitive = current.getClass().getComponentType();
            if (type == Boolean.class && primitive == boolean.class || type == Byte.class && primitive == byte.class
                    || type == Short.class && primitive == short.class || type == Integer.class && primitive == int.class
                    || type == Long.class && primitive == long.class || type == Float.class && primitive == float.class
                    || type == Double.class && primitive == double.class || type == Character.class && primitive == char.class) {
                type = primitive;
            }
        }
        Object result = Array.newInstance(type, values.size());
        for (int i = 0; i < values.size(); i++) { Array.set(result, i, scalar(attribute.getType(), values.get(i))); }
        return result;
    }

    private static Object scalar(Scalar type, JsonElement input) throws Rejected {
        if (type == null || input == null || !input.isJsonPrimitive()) { throw invalid(); }
        if (type == Scalar.BOOLEAN) {
            if (!input.getAsJsonPrimitive().isBoolean()) { throw invalid(); }
            return input.getAsBoolean();
        }
        String value = text(input);
        try {
            return switch (type) {
                case STRING -> value;
                case PASSWORD -> new Password(value.toCharArray());
                case CHAR -> {
                    if (value.length() != 1 || Character.isSurrogate(value.charAt(0))) { throw invalid(); }
                    yield value.charAt(0);
                }
                case BYTE -> Byte.valueOf(integer(value));
                case SHORT -> Short.valueOf(integer(value));
                case INTEGER -> Integer.valueOf(integer(value));
                case LONG -> Long.valueOf(integer(value));
                case FLOAT -> {
                    float number = Float.parseFloat(decimal(value));
                    if (!Float.isFinite(number)) { throw invalid(); } yield number;
                }
                case DOUBLE -> {
                    double number = Double.parseDouble(decimal(value));
                    if (!Double.isFinite(number)) { throw invalid(); } yield number;
                }
                default -> throw invalid();
            };
        } catch (NumberFormatException e) { throw invalid(); }
    }

    private static String text(JsonElement value) throws Rejected {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) { throw invalid(); }
        String text = value.getAsString();
        if (text.getBytes(StandardCharsets.UTF_8).length > 16384) { throw invalid(); }
        return text;
    }

    private static String integer(String value) throws Rejected {
        if (!value.matches("[-+]?[0-9]+")) { throw invalid(); } return value;
    }

    private static String decimal(String value) throws Rejected {
        if (!value.matches("[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?")) { throw invalid(); }
        return value;
    }

    private static Rejected invalid() { return new Rejected(Reason.INVALID_ARGUMENT); }
}
