/*******************************************************************************
 * Copyright (c) 2016, 2026 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.web.server.util;

import static org.eclipse.kura.configuration.ConfigurationService.KURA_SERVICE_PID;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.Icon;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.OCDService;
import org.eclipse.kura.configuration.metatype.Option;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.core.configuration.XmlComponentConfigurations;
import org.eclipse.kura.core.configuration.metatype.Tad;
import org.eclipse.kura.core.configuration.metatype.Tocd;
import org.eclipse.kura.core.configuration.util.StringUtil;
import org.eclipse.kura.driver.descriptor.DriverDescriptor;
import org.eclipse.kura.driver.descriptor.DriverDescriptorService;
import org.eclipse.kura.identity.LoginBannerService;
import org.eclipse.kura.identity.PasswordStrengthRequirements;
import org.eclipse.kura.identity.PasswordStrengthVerificationService;
import org.eclipse.kura.internal.wire.asset.WireAssetOCD;
import org.eclipse.kura.locale.LocaleContextHolder;
import org.eclipse.kura.marshalling.Marshaller;
import org.eclipse.kura.rest.configuration.api.ComponentConfigurationList;
import org.eclipse.kura.rest.configuration.api.DTOUtil;
import org.eclipse.kura.util.service.ServiceUtil;
import org.eclipse.kura.web.server.servlet.DeviceSnapshotsServlet;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.Gwt8021xConfig;
import org.eclipse.kura.web.shared.model.GwtComponentInstanceInfo;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.eclipse.kura.web.shared.model.GwtModemInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtPasswordStrenghtRequirements;
import org.eclipse.kura.web.shared.model.GwtWifiConfig;
import org.eclipse.kura.web.shared.model.GwtWifiNetInterfaceConfig;
import org.eclipse.kura.web.shared.validator.PasswordStrengthValidators;
import org.eclipse.kura.web.shared.validator.Validator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * The Class GwtServerUtil is an utility class required for Kura Server
 * Components in GWT.
 */
public final class GwtServerUtil {

    private static final String JSON_FORMAT = "json";
    private static final String XML_FORMAT = "xml";

    public static final String PASSWORD_PLACEHOLDER = "Placeholder";

    /** The Constant to check if configuration policy is set to require. */
    public static final String PATTERN_CONFIGURATION_REQUIRE = "configuration-policy=\"require\"";

    /**
     * The Constant to check if the provided interface is a configurable component.
     */
    public static final String PATTERN_SERVICE_PROVIDE_CONFIGURABLE_COMP = "provide interface=\"org.eclipse.kura.configuration.ConfigurableComponent\"";

    /** The Constant to check if provided interface is Wire Emitter. */
    public static final String PATTERN_SERVICE_PROVIDE_EMITTER = "provide interface=\"org.eclipse.kura.wire.WireEmitter\"";

    /** The Constant to check if provided interface is Wire Receiver. */
    public static final String PATTERN_SERVICE_PROVIDE_RECEIVER = "provide interface=\"org.eclipse.kura.wire.WireReceiver\"";

    /**
     * The Constant to check if the provided interface is a self configuring
     * component.
     */
    public static final String PATTERN_SERVICE_PROVIDE_SELF_CONFIGURING_COMP = "provide interface=\"org.eclipse.kura.configuration.SelfConfiguringComponent\"";

    private static final String DRIVER_PID = "driver.pid";

    private static final Logger logger = LoggerFactory.getLogger(GwtServerUtil.class);

    private static final ComponentConfiguration WIRE_ASSET_OCD_CONFIG = new ComponentConfigurationImpl(
            "org.eclipse.kura.wire.WireAsset", new WireAssetOCD(), new HashMap<>());

    public static Object getObjectValue(GwtConfigParameter param) {
        Object objValue = null;
        GwtConfigParameterType gwtType = param.getType();
        final String strValue = param.getValue();

        if (gwtType == GwtConfigParameterType.STRING) {
            objValue = strValue;
        } else if (gwtType == GwtConfigParameterType.PASSWORD) {
            objValue = strValue == null || strValue.isEmpty() ? null : new Password(strValue);
        } else if (gwtType == GwtConfigParameterType.CHAR) {
            if (strValue != null && !strValue.isEmpty()) {
                if (strValue.length() != 1) { throw new IllegalArgumentException("Invalid character field"); }
                objValue = Character.valueOf(strValue.charAt(0));
            }
        } else if (strValue != null && !strValue.trim().isEmpty()) {
            final String trimmedValue = strValue.trim();
            switch (gwtType) {
            case LONG:
                objValue = Long.parseLong(trimmedValue);
                break;
            case DOUBLE:
                objValue = Double.parseDouble(trimmedValue);
                break;
            case FLOAT:
                objValue = Float.parseFloat(trimmedValue);
                break;
            case INTEGER:
                objValue = Integer.parseInt(trimmedValue);
                break;
            case SHORT:
                objValue = Short.parseShort(trimmedValue);
                break;
            case BYTE:
                objValue = Byte.parseByte(trimmedValue);
                break;
            case BOOLEAN:
                objValue = Boolean.parseBoolean(trimmedValue);
                break;
            case PASSWORD:
                objValue = new Password(trimmedValue);
                break;
            case CHAR:
                objValue = Character.valueOf(trimmedValue.charAt(0));
                break;
            default:
                break;
            }
        }
        return objValue;
    }

    public static Object[] getObjectValues(GwtConfigParameter param, String[] defaultValues) {
        final List<Object> values = new ArrayList<>();
        final GwtConfigParameterType type = param.getType();

        List<String> trimmedValues = Stream.of(defaultValues).filter(Objects::nonNull)
                .map(value -> type == GwtConfigParameterType.STRING || type == GwtConfigParameterType.PASSWORD
                        || type == GwtConfigParameterType.CHAR ? value : value.trim()).collect(Collectors.toList());

        switch (type) {
        case BOOLEAN:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Boolean.valueOf(value));
                }
            }
            return values.toArray(new Boolean[] {});

        case BYTE:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Byte.valueOf(value));
                }
            }
            return values.toArray(new Byte[] {});

        case CHAR:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    if (value.length() != 1) { throw new IllegalArgumentException("Invalid character field"); }
                    values.add(Character.valueOf(value.charAt(0)));
                }
            }
            return values.toArray(new Character[] {});

        case DOUBLE:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Double.valueOf(value));
                }
            }
            return values.toArray(new Double[] {});

        case FLOAT:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Float.valueOf(value));
                }
            }
            return values.toArray(new Float[] {});

        case INTEGER:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Integer.valueOf(value));
                }
            }
            return values.toArray(new Integer[] {});

        case LONG:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Long.valueOf(value));
                }
            }
            return values.toArray(new Long[] {});

        case SHORT:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(Short.valueOf(value));
                }
            }
            return values.toArray(new Short[] {});

        case PASSWORD:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(new Password(value));
                }
            }
            return values.toArray(new Password[] {});

        case STRING:
            for (String value : trimmedValues) {
                if (!value.isEmpty()) {
                    values.add(value);
                }
            }
            return values.toArray(new String[] {});
        default:
            return null;
        }
    }

    public static Object getUserDefinedObject(GwtConfigParameter param, Object currentObjValue) {

        final int cardinality = param.getCardinality();
        boolean currentContainer = currentObjValue instanceof Collection<?>
                || currentObjValue != null && currentObjValue.getClass().isArray();
        boolean multiple = cardinality != 0 && (currentObjValue == null ? param.isMultiValued()
                : Math.abs((long) cardinality) == 1 ? currentContainer : true);
        if (!multiple) {
            return getUserDefinedObjectScalar(param, currentObjValue);
        } else {
            return getUserDefinedObjectArray(param, currentObjValue);
        }
    }

    static boolean isUnsetPasswordPlaceholder(GwtConfigParameter param, Object value) {
        return value == null && param.getType() == GwtConfigParameterType.PASSWORD
                && (PASSWORD_PLACEHOLDER.equals(param.getValue()) || param.getValues() != null
                        && Arrays.stream(param.getValues()).anyMatch(PASSWORD_PLACEHOLDER::equals));
    }

    private static Object getUserDefinedObjectScalar(GwtConfigParameter param, Object currentObjValue) {
        String strValue = param.getValue();

        if (param.getType() == GwtConfigParameterType.PASSWORD && PASSWORD_PLACEHOLDER.equals(strValue)) {

            // An unchanged field without a stored password must stay unset. The
            // configuration service owns default handling; the placeholder is not a value.
            return currentObjValue instanceof Password ? currentObjValue : null;
        }

        return getObjectValue(param);
    }

    private static Object getUserDefinedObjectArray(GwtConfigParameter param, Object currentObjValue) {
        if (param.getValues() != null && param.getValues().length > 256) {
            throw new IllegalArgumentException("Configuration field size exceeded");
        }
        String[] strValues = param.getValues() == null ? new String[0] : param.getValues().clone();
        Object[] converted;
        if (param.getType() == GwtConfigParameterType.PASSWORD) {
            List<Object> current = configurationElements(currentObjValue);
            List<Password> passwords = new ArrayList<>();
            boolean unresolved = false;
            for (int i = 0; i < strValues.length; i++) {
                if (PASSWORD_PLACEHOLDER.equals(strValues[i])) {
                    if (i < current.size() && current.get(i) instanceof Password) {
                        char[] stored = ((Password) current.get(i)).getPassword();
                        if (stored == null) { throw new IllegalArgumentException("Unresolved password field"); }
                        passwords.add(new Password(stored.clone()));
                    } else { unresolved = true; }
                } else if (strValues[i] != null && !strValues[i].isEmpty()) {
                    passwords.add(new Password(strValues[i]));
                }
            }
            if (unresolved) {
                if (passwords.isEmpty()) { return null; }
                throw new IllegalArgumentException("Unresolved password field");
            }
            converted = passwords.toArray(new Password[0]);
        } else if (param.getType() == GwtConfigParameterType.STRING) {
            List<Object> current = configurationElements(currentObjValue);
            List<String> values = new ArrayList<>();
            for (int i = 0; i < strValues.length; i++) {
                if (strValues[i] != null && (!strValues[i].isEmpty()
                        || i < current.size() && "".equals(current.get(i)))) { values.add(strValues[i]); }
            }
            converted = values.toArray(new String[0]);
        } else {
            converted = getObjectValues(param, strValues);
        }
        if (converted.length > Math.min(256L, Math.abs((long) param.getCardinality()))) {
            throw new IllegalArgumentException("Configuration field cardinality exceeded");
        }
        if (param.getCardinality() < 0) {
            return currentObjValue == null || currentObjValue instanceof java.util.Vector<?>
                    ? new java.util.Vector<>(Arrays.asList(converted)) : new ArrayList<>(Arrays.asList(converted));
        }
        if (currentObjValue != null && currentObjValue.getClass().isArray()
                && currentObjValue.getClass().getComponentType().isPrimitive()) {
            Object primitive = Array.newInstance(currentObjValue.getClass().getComponentType(), converted.length);
            for (int i = 0; i < converted.length; i++) { Array.set(primitive, i, converted[i]); }
            return primitive;
        }
        return converted;
    }

    private static List<Object> configurationElements(Object value) {
        List<Object> result = new ArrayList<>();
        if (value instanceof Collection<?>) {
            if (((Collection<?>) value).size() > 256) { throw new IllegalArgumentException("Configuration field size exceeded"); }
            result.addAll((Collection<?>) value);
        } else if (value != null && value.getClass().isArray()) {
            int length = Array.getLength(value);
            if (length > 256) { throw new IllegalArgumentException("Configuration field size exceeded"); }
            for (int i = 0; i < length; i++) { result.add(Array.get(value, i)); }
        }
        return result;
    }

    /**
     * Strip PID prefix.
     *
     * @param pid
     *                the PID
     * @return the string
     */
    public static String stripPidPrefix(final String pid) {
        if (pid == null) {
            return null;
        }

        final int start = pid.lastIndexOf('.');
        if (start < 0) {
            return pid;
        } else {
            final int begin = start + 1;
            if (begin < pid.length()) {
                return pid.substring(begin);
            } else {
                return pid;
            }
        }
    }

    /**
     * Instantiates a new gwt server util.
     */
    private GwtServerUtil() {
        // No need to instantiate
    }

    /** Returns a CM configuration PID, never an unrelated service.pid alias. */
    public static String getFactoryPid(final ComponentDescriptionDTO component) {
        if (component == null) {
            return null;
        }
        final Set<String> pids = factoryConfigurationPids(component);
        final Object servicePid = component.properties == null ? null : component.properties.get("service.pid");
        if (servicePid instanceof String && pids.contains(servicePid)) {
            return (String) servicePid;
        }
        if (pids.size() == 1) {
            return pids.iterator().next();
        }
        return pids.contains(component.name) ? component.name : null;
    }

    private static Set<String> factoryConfigurationPids(final ComponentDescriptionDTO component) {
        final Set<String> result = new LinkedHashSet<>();
        if (component == null) {
            return result;
        }
        final String[] declared = component.configurationPid;
        if (declared == null || declared.length == 0) {
            if (component.name != null && !component.name.trim().isEmpty()) {
                result.add(component.name);
            }
        } else {
            for (final String pid : declared) {
                if (pid != null && !pid.trim().isEmpty()) {
                    result.add(pid);
                }
            }
        }
        return result;
    }

    public static Map<String, Object> fillPropertiesFromConfiguration(final GwtConfigComponent config,
            final ComponentConfiguration currentCC) {
        // Build the new properties
        final Map<String, Object> properties = new HashMap<>();
        if (config.getComponentName() != null) {
            properties.put(ConfigurationService.KURA_SERVICE_NAME, config.getComponentName());
        }
        if (config.getComponentDescription() != null) {
            properties.put(ConfigurationService.KURA_SERVICE_DESC, config.getComponentDescription());
        }
        final ComponentConfiguration backupCC = currentCC;
        if (backupCC == null) {
            for (final GwtConfigParameter gwtConfigParam : config.getParameters()) {
                final Object value = getUserDefinedObject(gwtConfigParam, null);
                if (!isUnsetPasswordPlaceholder(gwtConfigParam, value)) {
                    properties.put(gwtConfigParam.getId(), value);
                }
            }
        } else {
            final Map<String, Object> backupConfigProp = backupCC.getConfigurationProperties();
            for (final GwtConfigParameter gwtConfigParam : config.getParameters()) {
                final Map<String, Object> currentConfigProp = currentCC.getConfigurationProperties();
                final Object value = getUserDefinedObject(gwtConfigParam,
                        currentConfigProp.get(gwtConfigParam.getId()));
                if (!isUnsetPasswordPlaceholder(gwtConfigParam, value)) {
                    properties.put(gwtConfigParam.getId(), value);
                }
            }

            // Force kura.service.pid into properties, if originally present
            if (backupConfigProp.get(KURA_SERVICE_PID) != null) {
                properties.put(KURA_SERVICE_PID, backupConfigProp.get(KURA_SERVICE_PID));
            }
        }
        final String factoryPid = config.getFactoryId();
        if (factoryPid != null) {
            properties.put(ConfigurationAdmin.SERVICE_FACTORYPID, factoryPid);
        }
        return properties;
    }

    private static List<GwtConfigParameter> getADProperties(ComponentConfiguration config, String locale) {
        List<GwtConfigParameter> gwtParams = new ArrayList<>();
        OCD ocd = null;
        if (locale == null) {
            ocd = config.getDefinition();
        } else {
            ocd = config.getLocalizedDefinition(locale);
        }
        for (AD ad : ocd.getAD()) {
            Object value = config.getConfigurationProperties() == null ? null
                    : config.getConfigurationProperties().get(ad.getId());
            gwtParams.add(toGwtConfigParameter(ad, value));
        }
        return gwtParams;
    }

    static String getDefaultValue(final AD ad) {
        final String rawDefault = ad.getDefault();

        if (rawDefault == null) {
            return null;
        }

        final String[] values = StringUtil.splitValues(rawDefault);

        if (values.length == 0) {
            return rawDefault;
        }

        final int cardinality = ad.getCardinality();

        if (ad.isScalarCardinality()) {
            return values[0];
        }

        return Arrays.stream(values).map(value -> value.replace(",", "\\,")).collect(Collectors.joining(","));
    }

    public static GwtConfigParameter toGwtConfigParameter(final AD ad, final Object value) {
        GwtConfigParameter gwtParam = new GwtConfigParameter();
        gwtParam.setId(ad.getId());
        gwtParam.setName(ad.getName());
        gwtParam.setDescription(ad.getDescription());
        gwtParam.setType(GwtConfigParameterType.valueOf(ad.getType().name()));
        gwtParam.setRequired(ad.isRequired());
        gwtParam.setCardinality(ad.getCardinality());
        gwtParam.setMultiValued(!org.eclipse.kura.configuration.ConfigurationConstraints.isScalarValue(ad, value));
        gwtParam.setDefault(getDefaultValue(ad));
        if (ad.getOption() != null && !ad.getOption().isEmpty()) {
            Map<String, String> options = new HashMap<>();
            for (Option option : ad.getOption()) {
                options.put(option.getLabel(), option.getValue());
            }
            gwtParam.setOptions(options);
        }
        gwtParam.setMin(ad.getMin());
        gwtParam.setMax(ad.getMax());

        // handle the value based on the cardinality of the attribute
        int cardinality = ad.getCardinality();

        if (value != null) {
            if (!gwtParam.isMultiValued()) {
                if (gwtParam.getType().equals(GwtConfigParameterType.PASSWORD)) {
                    gwtParam.setValue(GwtServerUtil.PASSWORD_PLACEHOLDER);
                } else {
                    gwtParam.setValue(String.valueOf(value));
                }
            } else {
                if (value instanceof Collection<?> || value.getClass().isArray()) {
                    List<Object> objValues = configurationElements(value);
                    List<String> strValues = new ArrayList<>();
                    for (Object v : objValues) {
                        if (v != null) {
                            if (gwtParam.getType().equals(GwtConfigParameterType.PASSWORD)) {
                                strValues.add(GwtServerUtil.PASSWORD_PLACEHOLDER);
                            } else {
                                strValues.add(String.valueOf(v));
                            }
                        }
                    }
                    gwtParam.setValues(strValues.toArray(new String[] {}));
                }
            }
        }

        return gwtParam;
    }

    public static GwtConfigComponent toGwtConfigComponent(ComponentConfiguration config) {
        return toGwtConfigComponent(config, LocaleContextHolder.getLocale().getLanguage());
    }

    public static GwtConfigComponent toGwtConfigComponent(ComponentConfiguration config, String locale) {
        GwtConfigComponent gwtConfig = null;
        OCD ocd = null;
        if (locale == null) {
            ocd = config.getDefinition();
        } else {
            ocd = config.getLocalizedDefinition(locale);
        }
        if (ocd != null) {

            gwtConfig = new GwtConfigComponent();
            gwtConfig.setComponentId(config.getPid());

            Map<String, Object> props = config.getConfigurationProperties();
            if (props != null && props.get(DRIVER_PID) != null) {
                gwtConfig.set(DRIVER_PID, props.get(DRIVER_PID));
            }

            if (props != null && props.get(ConfigurationAdmin.SERVICE_FACTORYPID) != null) {
                gwtConfig.setFactoryComponent(true);
                gwtConfig.setFactoryPid(String.valueOf(props.get(ConfigurationAdmin.SERVICE_FACTORYPID)));
            } else {
                gwtConfig.setFactoryComponent(false);
            }
            if (props != null && props.get(ConfigurationService.KURA_SERVICE_NAME) != null) {
                gwtConfig.setComponentName((String) props.get(ConfigurationService.KURA_SERVICE_NAME));
            } else if (ocd.getName() != null) {
                gwtConfig.setComponentName(ocd.getName());
            }
            if (props != null && props.get(ConfigurationService.KURA_SERVICE_DESC) != null) {
                gwtConfig.setComponentDescription((String) props.get(ConfigurationService.KURA_SERVICE_DESC));
            } else if (ocd.getDescription() != null) {
                gwtConfig.setComponentDescription(ocd.getDescription());
            }
            if (ocd.getIcon() != null && !ocd.getIcon().isEmpty()) {
                Icon icon = ocd.getIcon().get(0);
                gwtConfig.setComponentIcon(icon.getResource());
            }

            if (gwtConfig.getComponentName() == null) {
                // set a fallback name
                gwtConfig.setComponentName(stripPidPrefix(config.getPid()));
            }

            List<GwtConfigParameter> gwtParams = new ArrayList<>();
            gwtConfig.setParameters(gwtParams);

            List<GwtConfigParameter> metatypeProps = getADProperties(config, locale);
            gwtParams.addAll(metatypeProps);
        }
        return gwtConfig;
    }

    public static GwtConfigComponent toGwtConfigComponent(ComponentConfiguration comConfig, Object descriptor,
            String locale) {
        if (!(descriptor instanceof List<?>)) {
            return null;
        }

        final List<?> ads = (List<?>) descriptor;

        final Tocd ocd = new Tocd();
        if (comConfig != null) {
            ocd.setId(comConfig.getPid());
            Tocd configOcd = (Tocd) comConfig.getDefinition();
            if (configOcd != null) {
                ocd.setLocalization(configOcd.getLocalization());
                ocd.setLocaleUrls(configOcd.getLocaleUrls());
            }
        }
        for (final Object ad : ads) {
            if (!(ad instanceof Tad)) {
                return null;
            }
            ocd.addAD((Tad) ad);
        }

        return GwtServerUtil.toGwtConfigComponent(
                new ComponentConfigurationImpl(comConfig == null ? "" : comConfig.getPid(), ocd, null), locale);
    }

    public static ComponentConfiguration toComponentConfiguration(String pid, Object descriptor) {
        if (!(descriptor instanceof List<?>)) {
            return null;
        }

        final List<?> ads = (List<?>) descriptor;

        final Tocd ocd = new Tocd();
        ocd.setId(pid);
        for (final Object ad : ads) {
            if (!(ad instanceof Tad)) {
                return null;
            }
            ocd.addAD((Tad) ad);
        }
        Tocd tocd = (Tocd) WIRE_ASSET_OCD_CONFIG.getDefinition();
        ocd.setLocalization(tocd.getLocalization());
        ocd.setLocaleUrls(tocd.getLocaleUrls());
        return new ComponentConfigurationImpl(pid, ocd, null);
    }

    /** New local graph instances contain typed fields, not UI model attributes or another factory's values. */
    public static ComponentConfiguration fromNewGwtConfigComponent(GwtConfigComponent component) {
        Map<String, Object> properties = new HashMap<>();
        if (component.getComponentName() != null) {
            properties.put(ConfigurationService.KURA_SERVICE_NAME, component.getComponentName());
        }
        if (component.getComponentDescription() != null) {
            properties.put(ConfigurationService.KURA_SERVICE_DESC, component.getComponentDescription());
        }
        for (GwtConfigParameter parameter : component.getParameters()) {
            Object value = getUserDefinedObject(parameter, null);
            if (!isUnsetPasswordPlaceholder(parameter, value)) { properties.put(parameter.getId(), value); }
        }
        if (component.getFactoryId() != null) {
            properties.put(ConfigurationAdmin.SERVICE_FACTORYPID, component.getFactoryId());
        }
        return new ComponentConfigurationImpl(component.getComponentId(), null, properties);
    }

    public static ComponentConfiguration fromGwtConfigComponent(GwtConfigComponent gwtCompConfig,
            ComponentConfiguration currentCC) {
        if (currentCC == null) {
            return fromNewGwtConfigComponent(gwtCompConfig);
        }

        Map<String, Object> properties = new HashMap<>();

        Map<String, Object> currentConfigProp = currentCC.getConfigurationProperties();
        for (GwtConfigParameter gwtConfigParam : gwtCompConfig.getParameters()) {
            Object objValue;
            Object currentValue = currentConfigProp.get(gwtConfigParam.getId());

            boolean isReadOnly = gwtConfigParam.getMin() != null
                    && gwtConfigParam.getMin().equals(gwtConfigParam.getMax());
            if (isReadOnly) {
                objValue = currentValue;
            } else {
                objValue = GwtServerUtil.getUserDefinedObject(gwtConfigParam, currentValue);
            }
            if (!isUnsetPasswordPlaceholder(gwtConfigParam, objValue)) {
                properties.put(gwtConfigParam.getId(), objValue);
            }
        }

        // Force kura.service.pid into properties, if originally present
        if (currentConfigProp.get(KURA_SERVICE_PID) != null) {
            properties.put(KURA_SERVICE_PID, currentConfigProp.get(KURA_SERVICE_PID));
        }
        if (currentConfigProp.get(ConfigurationService.KURA_SERVICE_NAME) != null
                && !properties.containsKey(ConfigurationService.KURA_SERVICE_NAME)) {
            properties.put(ConfigurationService.KURA_SERVICE_NAME,
                    currentConfigProp.get(ConfigurationService.KURA_SERVICE_NAME));
        }
        if (currentConfigProp.get(ConfigurationService.KURA_SERVICE_DESC) != null
                && !properties.containsKey(ConfigurationService.KURA_SERVICE_DESC)) {
            properties.put(ConfigurationService.KURA_SERVICE_DESC,
                    currentConfigProp.get(ConfigurationService.KURA_SERVICE_DESC));
        }
        final String factoryPid = gwtCompConfig.getFactoryId();
        if (factoryPid != null) {
            properties.put(ConfigurationAdmin.SERVICE_FACTORYPID, factoryPid);
        }

        currentConfigProp.clear();
        currentConfigProp.putAll(properties);
        return currentCC;
    }

    public static GwtConfigComponent toGwtConfigComponent(DriverDescriptor descriptor, String locale) {
        final Object channelDescriptor = descriptor.getChannelDescriptor();
        if (channelDescriptor == null) {
            return null;
        }
        return toGwtConfigComponent(descriptor.getComConfig(), channelDescriptor, locale);
    }

    @SuppressWarnings("unchecked")
    public static <T> Set<T> getArrayProperty(final Object raw, final Class<T> elementValue) {
        if (!(raw instanceof Object[])) {
            return Collections.emptySet();
        }

        final Object[] asArray = (Object[]) raw;

        final Set<T> result = new HashSet<>();

        for (final Object o : asArray) {
            if (elementValue.isInstance(o)) {
                result.add((T) o);
            }
        }

        return result;
    }

    public static boolean isFactoryOf(final String factoryPid, final Predicate<Set<String>> filter) {
        try {
            return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class,
                    scr -> scr != null && isFactoryOf(scr.getComponentDescriptionDTOs(), factoryPid, filter));
        } catch (final Exception e) {
            return false;
        }
    }

    static boolean isFactoryOf(final Collection<ComponentDescriptionDTO> components, final String factoryPid,
            final Predicate<Set<String>> filter) {
        return factoryPid != null && components != null && components.stream()
                .anyMatch(component -> component != null && component.serviceInterfaces != null
                        && factoryConfigurationPids(component).contains(factoryPid)
                        && providedInterfacesMatch(component.serviceInterfaces, filter));
    }

    public static boolean isFactoryOfAnyService(final String factoryPid, final Class<?>... interfaces) {
        return isFactoryOf(factoryPid, s -> {
            for (final Class<?> intf : interfaces) {
                if (s.contains(intf.getName())) {
                    return true;
                }
            }

            return false;
        });
    }

    public static Set<String> getServiceProviderComponentNames(final Predicate<Set<String>> filter)
            throws GwtKuraException {

        try {
            return ServiceLocator
                    .applyToServiceOptionally(ServiceComponentRuntime.class,
                            scr -> scr.getComponentDescriptionDTOs().stream()
                                    .filter(c -> providedInterfacesMatch(c.serviceInterfaces, filter)))
                    .map(c -> c.name).collect(Collectors.toSet());
        } catch (final Exception e) {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR, e);
        }
    }

    public static Set<String> getServiceProviderFactoryPids(final Predicate<Set<String>> filter)
            throws GwtKuraException {
        final Set<String> names = getServiceProviderComponentNames(filter);

        final Set<String> factoryPids = ServiceLocator.applyToServiceOptionally(ConfigurationService.class,
                ConfigurationService::getFactoryComponentPids);

        names.removeIf(n -> !factoryPids.contains(n));

        return names;
    }

    public static List<GwtComponentInstanceInfo> getComponentInstances(final Predicate<Set<String>> filter)
            throws GwtKuraException {
        try {
            return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class,
                    scr -> scr.getComponentDescriptionDTOs().stream()
                            .filter(c -> providedInterfacesMatch(c.serviceInterfaces, filter))
                            .flatMap(c -> scr.getComponentConfigurationDTOs(c).stream()).map(c -> {
                                final Map<String, Object> properties = c.properties;

                                final Object kuraServicePid = properties.get(KURA_SERVICE_PID);
                                final Object rawFactoryPid = properties.get("service.factoryPid");

                                if (!(kuraServicePid instanceof String)) {
                                    return null;
                                }

                                final Optional<String> factoryPid;

                                if (rawFactoryPid instanceof String) {
                                    factoryPid = Optional.of((String) rawFactoryPid);
                                } else {
                                    factoryPid = Optional.empty();
                                }

                                return new GwtComponentInstanceInfo((String) kuraServicePid, factoryPid);

                            }).filter(Objects::nonNull).collect(Collectors.toList()));
        } catch (final Exception e) {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR, e);
        }
    }

    private static boolean providedInterfacesMatch(final String[] providedInterfaces,
            final Predicate<Set<String>> filter) {
        if (providedInterfaces == null) {
            return filter.test(Collections.emptySet());
        }

        return filter.test(Arrays.stream(providedInterfaces).collect(Collectors.toSet()));
    }

    public static boolean providesService(final String kuraServicePid, final Class<?> serviceInterface) {
        return providesService(kuraServicePid, s -> s.contains(serviceInterface.getName()));
    }

    public static boolean providesService(final String kuraServicePid, final Predicate<Set<String>> filter) {
        if (kuraServicePid == null) { return false; }
        final BundleContext context = FrameworkUtil.getBundle(GwtServerUtil.class).getBundleContext();
        final String pidFilter = configurationPidFilter(kuraServicePid);

        try {
            final ServiceReference<?>[] refs = context.getAllServiceReferences(null, pidFilter);

            if (refs == null) {
                return false;
            }

            for (final ServiceReference<?> ref : refs) {
                if (!kuraServicePid.equals(ref.getProperty(KURA_SERVICE_PID))) { continue; }
                final Object rawProvidedInterfaces = ref.getProperty("objectClass");

                final Set<String> providedInterfaces;

                if (rawProvidedInterfaces instanceof String) {
                    providedInterfaces = Collections.singleton((String) rawProvidedInterfaces);
                } else if (rawProvidedInterfaces instanceof String[]) {
                    providedInterfaces = Arrays.asList((String[]) rawProvidedInterfaces).stream()
                            .collect(Collectors.toSet());
                } else {
                    providedInterfaces = Collections.emptySet();
                }

                if (filter.test(providedInterfaces)) {
                    return true;
                }
            }

            return false;
        } catch (InvalidSyntaxException e) {
            return false;
        }
    }

    /** Match a literal Kura PID, never a client-supplied LDAP expression. */
    static String configurationPidFilter(String pid) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < pid.length(); i++) {
            char character = pid.charAt(i);
            if (character == '\\' || character == '*' || character == '(' || character == ')') {
                escaped.append('\\');
            }
            escaped.append(character);
        }
        return "(" + KURA_SERVICE_PID + "=" + escaped + ")";
    }

    private static ServiceReference<Marshaller>[] getXmlMarshallers() {
        String filterString = String.format("(&(kura.service.pid=%s))",
                "org.eclipse.kura.xml.marshaller.unmarshaller.provider");
        return ServiceUtil.getServiceReferences(
                FrameworkUtil.getBundle(DeviceSnapshotsServlet.class).getBundleContext(), Marshaller.class,
                filterString);
    }

    private static void ungetServiceReferences(final ServiceReference<?>[] refs) {
        ServiceUtil.ungetServiceReferences(FrameworkUtil.getBundle(DeviceSnapshotsServlet.class).getBundleContext(),
                refs);
    }

    private static String marshal(Object object) {
        String result = null;
        ServiceReference<Marshaller>[] marshallerSRs = getXmlMarshallers();
        try {
            for (final ServiceReference<Marshaller> marshallerSR : marshallerSRs) {
                Marshaller marshaller = FrameworkUtil.getBundle(DeviceSnapshotsServlet.class).getBundleContext()
                        .getService(marshallerSR);
                result = marshaller.marshal(object);
                if (result != null) {
                    break;
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to marshal configuration.");
        } finally {
            ungetServiceReferences(marshallerSRs);
        }
        return result;
    }

    public static void writeXmlSnapshot(HttpServletResponse response, final String filename,
            List<ComponentConfiguration> configs) throws IOException {
        // build a list of configuration which can be marshalled in XML
        List<ComponentConfiguration> configImpls = new ArrayList<>();
        for (ComponentConfiguration config : configs) {
            configImpls.add(config);
        }
        XmlComponentConfigurations xmlConfigs = new XmlComponentConfigurations();
        xmlConfigs.setConfigurations(configImpls);

        //
        // marshall the response and write it
        String result = marshal(xmlConfigs);

        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/xml;charset=utf-8");
        response.setHeader("Content-Disposition", "attachment; filename=" + filename);
        response.setHeader("Cache-Control", "no-transform, max-age=0");
        try (ServletOutputStream output = response.getOutputStream()) {
            response.getOutputStream().write((result == null ? "" : result).getBytes(StandardCharsets.UTF_8));
        }

    }

    public static void writeJsonSnapshot(HttpServletResponse response, final String filename,
            List<ComponentConfiguration> configs) throws IOException {

        final ComponentConfigurationList dto = DTOUtil.toComponentConfigurationList(configs, null, false);

        final Gson gson = new GsonBuilder().setPrettyPrinting().create();

        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=utf-8");
        response.setHeader("Content-Disposition", "attachment; filename=" + filename);
        response.setHeader("Cache-Control", "no-transform, max-age=0");
        String result = gson.toJson(dto);
        try (ServletOutputStream output = response.getOutputStream()) {
            response.getOutputStream().write((result == null ? "" : result).getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void writeSnapshot(final HttpServletResponse response, final List<ComponentConfiguration> configs,
            final String filename, final String format) throws ServletException {

        String downloadFormat = format;

        if (downloadFormat == null || downloadFormat.isEmpty()) {
            downloadFormat = XML_FORMAT;
        }

        try {

            if (XML_FORMAT.equalsIgnoreCase(downloadFormat)) {
                GwtServerUtil.writeXmlSnapshot(response, filename + ".xml", configs);
            } else if (JSON_FORMAT.equalsIgnoreCase(downloadFormat)) {
                GwtServerUtil.writeJsonSnapshot(response, filename + ".json", configs);
            }

        } catch (Exception e) {
            logger.error("Error exporting snapshot");
            throw new ServletException(e);
        }
    }

    public static List<GwtNetInterfaceConfig> replaceNetworkConfigListSensitivePasswordsWithPlaceholder(
            List<GwtNetInterfaceConfig> gwtNetworkConfigList) {
        for (GwtNetInterfaceConfig netConfig : gwtNetworkConfigList) {
            if (netConfig instanceof GwtWifiNetInterfaceConfig) {
                GwtWifiNetInterfaceConfig wifiConfig = (GwtWifiNetInterfaceConfig) netConfig;
                GwtWifiConfig gwtAPWifiConfig = wifiConfig.getAccessPointWifiConfig();
                if (gwtAPWifiConfig != null && gwtAPWifiConfig.getPassword() != null
                        && !gwtAPWifiConfig.getPassword().isEmpty()) {
                    gwtAPWifiConfig.setPassword(PASSWORD_PLACEHOLDER);
                }

                GwtWifiConfig gwtStationWifiConfig = wifiConfig.getStationWifiConfig();
                if (gwtStationWifiConfig != null && gwtStationWifiConfig.getPassword() != null
                        && !gwtStationWifiConfig.getPassword().isEmpty()) {
                    gwtStationWifiConfig.setPassword(PASSWORD_PLACEHOLDER);
                }
                Gwt8021xConfig gwt8021xConfig = wifiConfig.get8021xConfig();
                if (gwt8021xConfig != null && gwt8021xConfig.getPassword() != null
                        && !gwt8021xConfig.getPassword().isEmpty()) {
                    gwt8021xConfig.setPassword(PASSWORD_PLACEHOLDER);
                }

            } else if (netConfig instanceof GwtModemInterfaceConfig) {
                GwtModemInterfaceConfig modemConfig = (GwtModemInterfaceConfig) netConfig;
                modemConfig.setPassword(PASSWORD_PLACEHOLDER);
            }
        }

        return gwtNetworkConfigList;
    }

    public static GwtPasswordStrenghtRequirements getPasswordStrenghtRequirements() throws GwtKuraException {
        return ServiceLocator.applyToServiceOptionally(PasswordStrengthVerificationService.class, s -> {

            final PasswordStrengthRequirements r = s.getPasswordStrengthRequirements();

            final GwtPasswordStrenghtRequirements result = new GwtPasswordStrenghtRequirements();

            result.setPasswordMinimumLength(r.getPasswordMinimumLength());
            result.setPasswordRequireBothCases(r.bothCasesRequired());
            result.setPasswordRequireDigits(r.digitsRequired());
            result.setPasswordRequireSpecialChars(r.specialCharactersRequired());

            return result;
        });
    }

    public static Optional<String> getPreLoginMessage() throws GwtKuraException {
        return ServiceLocator.applyToServiceOptionally(LoginBannerService.class, LoginBannerService::getPreLoginBanner);
    }

    public static Optional<String> getPostLoginMessage() throws GwtKuraException {
        return ServiceLocator.applyToServiceOptionally(LoginBannerService.class,
                LoginBannerService::getPostLoginBanner);
    }

    public static void validateUserPassword(final Optional<String> username, final String password)
            throws GwtKuraException {

        final List<Validator<String>> validators = PasswordStrengthValidators.fromConfig(username,
                getPasswordStrenghtRequirements());

        final List<String> errors = new ArrayList<>();

        for (final Validator<String> validator : validators) {
            validator.validate(password, errors::add);
        }

        if (!errors.isEmpty()) {
            logger.warn("password strenght requirements not satisfied: {}", errors);
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
    }

    public static String getSessionIdHash(final HttpSession session) {
        return Integer.toUnsignedString(Objects.hash(session.getId()));
    }

    public static void fillDriverDefinitions(List<GwtConfigComponent> resultDefinitions) throws GwtKuraException {
        ServiceLocator.applyToServiceOptionally(OCDService.class, ocdService -> {

            for (ComponentConfiguration config : ocdService.getServiceProviderOCDs("org.eclipse.kura.driver.Driver")) {
                final GwtConfigComponent descriptor = GwtServerUtil.toGwtConfigComponent(config,
                        LocaleContextHolder.getLocale().getLanguage());
                if (descriptor != null) {
                    descriptor.setIsDriver(true);
                    resultDefinitions.add(descriptor);
                }
            }
            return (Void) null;
        });
    }

    public static void fillDriverDescriptors(List<GwtConfigComponent> resultDescriptors) throws GwtKuraException {

        ServiceLocator.applyToServiceOptionally(DriverDescriptorService.class, driverDescriptorService -> {

            driverDescriptorService.listDriverDescriptors().stream()
                    .map(descriptor -> GwtServerUtil.toGwtConfigComponent(descriptor,
                            LocaleContextHolder.getLocale().getLanguage()))
                    .filter(Objects::nonNull).forEach(resultDescriptors::add);
            return (Void) null;
        });
    }

    public static GwtConfigComponent getChannelDescriptor(final String driverPid) throws GwtKuraException {
        final DriverDescriptorService driverDescriptorService = ServiceLocator.getInstance()
                .getService(DriverDescriptorService.class);

        Optional<DriverDescriptor> driverDescriptorOptional = driverDescriptorService.getDriverDescriptor(driverPid);

        if (driverDescriptorOptional.isPresent()) {
            DriverDescriptor driverDescriptor = driverDescriptorOptional.get();
            return toGwtConfigComponent(driverDescriptor, LocaleContextHolder.getLocale().getLanguage());
        } else {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR);
        }
    }
}
