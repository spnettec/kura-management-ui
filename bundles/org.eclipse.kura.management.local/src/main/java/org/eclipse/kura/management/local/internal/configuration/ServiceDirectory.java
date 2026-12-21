// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ConfigurationService;
import org.osgi.framework.ServiceReference;

/** Metadata only. Filter registrations before consulting any OCD. Never enumerate asset configurations. */
final class ServiceDirectory {
    private static final Set<String> DEDICATED = Set.of("SystemPropertiesService", "NetworkAdminService",
            "NetworkConfigurationService", "SslManagerService", "FirewallConfigurationService", "WireGraphService");
    private static final Set<String> OTHER_PAGES = Set.of("org.eclipse.kura.driver.Driver",
            "org.eclipse.kura.asset.Asset", "org.eclipse.kura.wire.WireComponent",
            "org.eclipse.kura.wire.WireReceiver", "org.eclipse.kura.wire.WireEmitter");
    record Label(String name, String description) {}
    record Service(String pid, String name, String factory, boolean removable) {}

    private final ConfigurationService configuration;
    private final String locale;
    private final Map<String,Label> labels = new HashMap<>();

    ServiceDirectory(ConfigurationService configuration, String locale) {
        this.configuration = configuration;
        this.locale = locale;
    }

    private static String display(String value, String fallback, int limit) {
        if (value == null || value.isBlank() || value.startsWith("%")) return fallback;
        return value.length() > limit ? value.substring(0, limit) + "…" : value;
    }

    private Label lookup(String pid) {
        // The same YOFC path as Web2's findFactoryComponentPidNames. This also works
        // before the first instance exists, including dynamically installed factories.
        try {
            var config = configuration.getDefaultComponentConfiguration(pid);
            var ocd = config == null ? null : config.getLocalizedDefinition(locale);
            if (ocd != null) return new Label(display(ocd.getName(), pid, 256), display(ocd.getDescription(), null, 1024));
        } catch (KuraException | RuntimeException unavailable) {
            // An optional provider may disappear while the user is opening this list.
        }
        return new Label(pid, null);
    }

    Map<String,Label> factoryLabels(Map<String,FactoryCatalog.Type> choices) {
        var result = new HashMap<String,Label>();
        for (String pid : choices.keySet()) result.put(pid, labels.computeIfAbsent(pid, this::lookup));
        return Map.copyOf(result);
    }

    static boolean listed(ServiceReference<?> ref, String pid) {
        if (ref.getProperty("driver.pid") != null || DEDICATED.stream().anyMatch(pid::endsWith)) return false;
        if (ref.getProperty("service.pid") instanceof String service && DEDICATED.stream().anyMatch(service::endsWith)) return false;
        if (!(ref.getProperty("objectClass") instanceof String[] interfaces)) return false;
        var types = Arrays.asList(interfaces);
        return (types.contains("org.eclipse.kura.configuration.ConfigurableComponent")
                || types.contains("org.eclipse.kura.configuration.SelfConfiguringComponent"))
                && types.stream().noneMatch(OTHER_PAGES::contains);
    }

    List<Service> items(FactoryCatalog catalog) {
        var result = new ArrayList<Service>();
        var configured = configuration.getConfigurableComponentPids();
        for (var entry : catalog.serviceNames.entrySet()) {
            String pid = entry.getKey();
            if (!configured.contains(pid) || !catalog.visibleService(pid)) continue;
            String factory = catalog.instances.get(pid);
            var type = factory == null ? null : catalog.types.get(factory);
            var label = labels.computeIfAbsent(factory == null ? pid : factory, this::lookup);
            String name = display(entry.getValue(), label.name(), 256);
            result.add(new Service(pid, name, factory, type != null));
        }
        return List.copyOf(result);
    }
}
