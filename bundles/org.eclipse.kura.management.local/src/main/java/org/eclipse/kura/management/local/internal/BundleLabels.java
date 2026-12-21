// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal;

import java.util.HashMap;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.function.Supplier;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Option;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.core.configuration.metatype.Tocd;
import org.eclipse.kura.core.configuration.util.ComponentUtil;
import org.eclipse.kura.internal.wire.asset.WireAssetOCD;

/**
 * Request-local presentation only. The original AD always supplies the ID, type,
 * constraints and values. No class loader or ResourceBundle survives a bundle update.
 */
public final class BundleLabels {
    private final Resources component;
    private final Resources driver;
    private final boolean descriptor;
    private final Map<String, AD> translated;

    private BundleLabels(String locale, OCD base, Supplier<OCD> source, boolean descriptor, Map<String,AD> translated) {
        this.component = new Resources(locale, () -> base);
        this.driver = new Resources(locale, source);
        this.descriptor = descriptor;
        this.translated = translated;
    }

    public static boolean supported(String locale) {
        return "zh".equals(locale) || "en".equals(locale);
    }

    public static BundleLabels component(ComponentConfiguration config, Map<String,AD> translated, String locale,
            ConfigurationService service) {
        return new BundleLabels(locale, config.getDefinition(), () -> {
            var props = config.getConfigurationProperties();
            return props != null && props.get("driver.pid") instanceof String pid ? driver(service, pid) : null;
        }, false, translated);
    }

    public static BundleLabels workspace(ComponentConfiguration config, String locale, ConfigurationService service,
            boolean asset) {
        var base = config.getDefinition();
        // A static asset can have thousands of channel ADs. Avoid creating an entire
        // translated copy just to look up keys in the same YOFC bundle. A dynamic
        // provider or a custom implementation must still supply its own localized OCD.
        if (asset && base != null && config.getClass() == ComponentConfigurationImpl.class
                && (base.getClass() == Tocd.class || base instanceof WireAssetOCD)) {
            return component(config, Map.of(), locale, service);
        }
        var localized = config.getLocalizedDefinition(locale);
        var fields = new HashMap<String,AD>();
        if (localized != null && localized != base && localized.getAD() != null) {
            for (var ad : localized.getAD()) {
                if (ad != null && ad.getId() != null) fields.put(ad.getId(), ad);
            }
        }
        return component(config, fields, locale, service);
    }

    public boolean password(AD ad) {
        var other = translated.get(ad.getId());
        return other != null && other.getType() == Scalar.PASSWORD;
    }

    public static OCD driver(ConfigurationService service, String pid) {
        if (service == null || pid == null || pid.isBlank()) return null;
        try {
            var config = service.getComponentConfiguration(pid);
            return config == null || !pid.equals(config.getPid()) ? null : config.getDefinition();
        } catch (KuraException | RuntimeException unavailable) {
            return null;
        }
    }

    public static BundleLabels descriptor(String locale, Supplier<OCD> driver) {
        return new BundleLabels(locale, new WireAssetOCD(), driver, true, Map.of());
    }

    // Asset ADs are cloned as "Point0001#%enabled". Only the field part is a message key.
    // '+' denotes the shared asset vocabulary. Other channel fields belong to the driver.
    private String text(AD ad, String raw, String localized, String fallback) {
        String id = ad.getId();
        int split = id.indexOf('#');
        boolean channel = descriptor || split > 0;
        String column = split > 0 ? id.substring(split + 1) : id;
        if (split > 0 && raw != null && raw.startsWith(id.substring(0, split + 1))) {
            raw = raw.substring(split + 1);
        }
        if (channel && raw != null && raw.startsWith("%")) {
            return (column.startsWith("+") ? component : driver).lookup(raw, fallback);
        }
        String value = channel || localized == null || localized.isBlank() ? raw : localized;
        if (value == null || value.isBlank()) return fallback;
        return value.startsWith("%") ? component.lookup(value, fallback) : value;
    }

    public String name(AD ad) {
        var label = translated.get(ad.getId());
        var key = ad.getId();
        return text(ad, ad.getName(), label == null ? null : label.getName(), key.substring(key.indexOf('#') + 1));
    }

    public String description(AD ad) {
        var label = translated.get(ad.getId());
        return text(ad, ad.getDescription(), label == null ? null : label.getDescription(), null);
    }

    public String option(AD ad, Option original) {
        var label = translated.get(ad.getId());
        String result = null;
        if (label != null && label.getOption() != null) {
            for (var option : label.getOption()) {
                if (option != null && original.getValue().equals(option.getValue())) {
                    result = option.getLabel();
                    break;
                }
            }
        }
        return text(ad, original.getLabel(), result, original.getValue());
    }

    private static final class Resources {
        private final String locale;
        private Supplier<OCD> source;
        private ResourceBundle bundle;

        Resources(String locale, Supplier<OCD> source) {
            this.locale = locale;
            this.source = source;
        }

        String lookup(String token, String fallback) {
            if (source != null) {
                try {
                    if (source.get() instanceof Tocd ocd) {
                        bundle = ComponentUtil.getResourceBundle(ocd.getLocalization(), locale, ocd.getLocaleUrls());
                    }
                } catch (LinkageError | RuntimeException unavailable) {
                    // The provider may have been uninstalled while the user was paging.
                    bundle = null;
                }
                source = null;
            }
            String key = token.substring(1);
            if (bundle == null || !bundle.containsKey(key)) return fallback;
            String value = bundle.getString(key);
            return value.isBlank() ? fallback : value;
        }
    }
}
