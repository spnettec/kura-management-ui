/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.util.*;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.wire.graph.WireComponentDefinition;
import org.osgi.framework.ServiceReference;

/** Build the catalog on demand. Do not load all instance OCDs or all channels just to show the creation dialog. */
final class FactoryCatalog {
    private static final String DRIVER_CLASS = "org.eclipse.kura.driver.Driver";
    private static final Set<String> WIRE_CLASSES = Set.of("org.eclipse.kura.wire.WireComponent",
            "org.eclipse.kura.wire.WireEmitter", "org.eclipse.kura.wire.WireReceiver");

    record Type(String factory, String kind, boolean wire, int minInputs, int maxInputs, int inputs,
            int minOutputs, int maxOutputs, int outputs) {
        boolean accepts(int in, int out) {
            return wire && in >= minInputs && in <= maxInputs && out >= minOutputs && out <= maxOutputs;
        }
        boolean asset() { return kind.equals("asset"); }
        boolean driver() { return kind.equals("driver"); }

        static Type of(String name, String kind, WireComponentDefinition def) {
            if (def == null) return new Type(name, kind, false, 0,0,0,0,0,0);
            return new Type(name, kind, true, def.getMinInputPorts(), bound(def.getMaxInputPorts()), def.getDefaultInputPorts(),
                    def.getMinOutputPorts(), bound(def.getMaxOutputPorts()), def.getDefaultOutputPorts());
        }
        private static int bound(int max) { return max < 0 ? 1024 : Math.min(1024, max); }
    }

    final Map<String,Type> types = new TreeMap<>();
    final Map<String,String> instances = new TreeMap<>();
    final Map<String,String> serviceNames = new TreeMap<>();
    final Map<String,String> drivers = new TreeMap<>();
    final Map<String,String> assets = new TreeMap<>();
    final Set<String> hidden = new HashSet<>();

    FactoryCatalog(ComponentLifecycle resource) throws KuraException {
        this(resource, false);
    }

    FactoryCatalog(ComponentLifecycle resource, boolean services) throws KuraException {
        var all = resource.configuration.getFactoryComponentPids();
        Set<String> driverFactories = new HashSet<>();
        Set<String> wireFactories = new HashSet<>();
        var definitions = new HashMap<String,WireComponentDefinition>();
        var wires = resource.wireTypes;
        if (wires != null) {
            for (var component : wires.getComponentDefinitions()) definitions.put(component.getFactoryPid(), component);
        }
        for (var dto : resource.runtime.getComponentDescriptionDTOs()) {
            var interfaces = dto.serviceInterfaces == null ? List.<String>of() : Arrays.asList(dto.serviceInterfaces);
            List<String> names = new ArrayList<>();
            names.add(dto.name);
            if (dto.configurationPid != null) Collections.addAll(names, dto.configurationPid);
            if (interfaces.contains(DRIVER_CLASS)) driverFactories.addAll(names);
            if (interfaces.stream().anyMatch(WIRE_CLASSES::contains)) wireFactories.addAll(names);
            if (dto.properties != null && Boolean.parseBoolean(String.valueOf(dto.properties.get("kura.ui.factory.hide")))) {
                hidden.addAll(names);
            }
        }
        try {
            // Lookup by a constant expression only. Do not put a submitted PID into an LDAP filter.
            var refs = resource.context.getAllServiceReferences(null, "(kura.service.pid=*)");
            if (refs != null) for (var ref : refs) describe(ref, driverFactories, services);
        } catch (org.osgi.framework.InvalidSyntaxException impossible) { throw new IllegalStateException(impossible); }

        for (String name : all) {
            if (!ComponentResource.valid(name)) continue;
            var def = definitions.get(name);
            String kind;
            if (WIRE_ASSET.equals(name) || ASSET.equals(name)) kind = "asset";
            else if (driverFactories.contains(name)) kind = "driver";
            else if (def != null) kind = "wire";
            else {
                if (wireFactories.contains(name) || hidden.contains(name) || restricted(name)) continue;
                kind = "component";
            }
            types.put(name, Type.of(name, kind, def));
        }
    }

    private void describe(ServiceReference<?> ref, Set<String> driverFactories, boolean services) {
        if (!(ref.getProperty("kura.service.pid") instanceof String pid) || !ComponentResource.valid(pid)) return;
        String factory = ref.getProperty(FACTORY) instanceof String s ? s : "";
        if (ref.getProperty("kura.ui.service.hide") != null || ref.getProperty("kura.service.ui.hide") != null) hidden.add(pid);
        if (ref.getProperty("objectClass") instanceof String[] classes && Arrays.asList(classes).contains(DRIVER_CLASS)) {
            drivers.put(pid, factory);
            driverFactories.add(factory);
        }
        if (ref.getProperty(DRIVER) instanceof String driver) assets.put(pid, driver);
        if (!factory.isEmpty()) instances.put(pid, factory);
        if (services && ServiceDirectory.listed(ref, pid)) {
            var name = ref.getProperty(org.eclipse.kura.configuration.ConfigurationService.KURA_SERVICE_NAME);
            if (name instanceof String alias && !alias.isBlank()) serviceNames.put(pid, alias);
            else serviceNames.putIfAbsent(pid, "");
        }
    }

    static boolean restricted(String pid) {
        String lower = pid.toLowerCase(Locale.ROOT);
        return ComponentResource.special(pid) || lower.contains("sslmanager") || lower.contains("token.jwt")
                || lower.contains("http.server") || lower.contains("web.console") || lower.contains("rest.provider");
    }

    boolean visibleService(String pid) {
        if (!serviceNames.containsKey(pid) || hidden.contains(pid)
                || drivers.containsKey(pid) || assets.containsKey(pid)) return false;
        var type = types.get(instances.getOrDefault(pid, ""));
        return type == null || "component".equals(type.kind());
    }

    // A PID is a stable reference chosen by the operator or generated by the UI.
    // Authorize the service currently registered for it, irrespective of its spelling.
    boolean editableService(String pid, String factory) {
        if (!visibleService(pid) || restricted(pid) || !factory.equals(instances.getOrDefault(pid, ""))) return false;
        return factory.isEmpty() || types.containsKey(factory) && !hidden.contains(factory);
    }

    Type require(String factory) {
        var type = types.get(factory);
        if (type == null) throw new Invalid(422, "FACTORY_UNAVAILABLE");
        return type;
    }

    Map<String,Type> choices(boolean servicesOnly) {
        if (!servicesOnly) return types;
        var choices = new TreeMap<String,Type>();
        types.forEach((pid, type) -> {
            if ("component".equals(type.kind())) choices.put(pid, type);
        });
        return choices;
    }

    Map<String,Object> describe(Map<String,Type> choices, boolean servicesOnly) {
        var visible = new TreeMap<String,String>();
        instances.forEach((pid, factory) -> {
            if (choices.containsKey(factory) && (!hidden.contains(pid) || !choices.get(factory).kind().equals("component"))) {
                visible.put(pid, factory);
            }
        });
        return Map.of("factories", choices.values(), "instances", visible, "drivers", servicesOnly ? Set.of() : drivers.keySet());
    }
}
