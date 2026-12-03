/*******************************************************************************
 * Copyright (c) 2020, 2025 Eurotech and/or its affiliates and others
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

import static java.util.Objects.isNull;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;


import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurableComponent;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.SelfConfiguringComponent;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.Icon;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Option;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.locale.LocaleContextHolder;
import org.eclipse.kura.util.service.ServiceUtil;
import org.eclipse.kura.web.shared.AssetConstants;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.eclipse.kura.web.shared.service.GwtWireGraphService;
import org.eclipse.kura.wire.WireComponent;
import org.eclipse.kura.wire.WireEmitter;
import org.eclipse.kura.wire.WireReceiver;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;
import org.osgi.service.component.runtime.dto.ReferenceDTO;

public class GwtComponentServiceInternal {

    private static final String DRIVER_PID = "driver.pid";
    private static final String KURA_SERVICE_PID = ConfigurationService.KURA_SERVICE_PID;
    private static final String SERVICE_FACTORY_PID = "service.factoryPid";
    private static final String KURA_UI_SERVICE_HIDE = "kura.ui.service.hide";

    private static final int SERVICE_WAIT_TIMEOUT = 60;

    private GwtComponentServiceInternal() {
    }

    public static List<String> findTrackedPids() throws GwtKuraException {
        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);

        return new ArrayList<>(cs.getConfigurableComponentPids());
    }

    public static List<GwtConfigComponent> findFilteredComponentConfigurations() throws GwtKuraException {
        return findFilteredComponentConfigurationsInternal();
    }

    public static List<GwtConfigComponent> findComponentConfigurations(String osgiFilter) throws GwtKuraException {

        try {
            final Filter filter = FrameworkUtil.createFilter(osgiFilter);
            return ServiceLocator.applyToServiceOptionally(ConfigurationService.class, configurationService -> {
                List<GwtConfigComponent> result = new ArrayList<>();
                for (ComponentConfiguration config : configurationService.getComponentConfigurations(filter)) {
                    GwtConfigComponent editable = createEditableGwtComponentConfiguration(config, false);
                    if (editable != null) { result.add(editable); }
                }
                return result;
            });

        } catch (InvalidSyntaxException e) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT, e);
        } catch (Exception e) {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR, e);
        }
    }

    public static List<GwtConfigComponent> findFilteredComponentConfiguration(String componentPid)
            throws GwtKuraException {
        return findFilteredComponentConfigurationInternal(componentPid);
    }

    public static List<GwtConfigComponent> findComponentConfigurations() throws GwtKuraException {
        return findComponentConfigurationsInternal();
    }

    public static List<GwtConfigComponent> findComponentConfiguration(String componentPid) throws GwtKuraException {
        return findComponentConfigurationInternal(componentPid);
    }

    public static void updateComponentConfiguration(GwtConfigComponent gwtCompConfig) throws GwtKuraException {
        updateComponentConfigurations(Collections.singletonList(gwtCompConfig));
    }

    public static void updateComponentConfigurations(List<GwtConfigComponent> gwtCompConfigs) throws GwtKuraException {
        updateComponentConfigurations(gwtCompConfigs, Collections.emptySet());
    }

    public static void updateAssetConfiguration(GwtConfigComponent config, List<String> removedChannels)
            throws GwtKuraException {
        String separator = AssetConstants.CHANNEL_PROPERTY_SEPARATOR.value();
        if (removedChannels == null || removedChannels.stream()
                .anyMatch(name -> name == null || name.isEmpty() || name.contains(separator))) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
        updateComponentConfigurations(Collections.singletonList(config), new HashSet<>(removedChannels));
    }

    private static void updateComponentConfigurations(List<GwtConfigComponent> gwtCompConfigs,
            Set<String> removedChannels) throws GwtKuraException {
        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<ComponentConfiguration> componentConfigurations = new ArrayList<>();
        Map<String, String> revisions = new HashMap<>();
        boolean dispatched = false;
        try {
            if (gwtCompConfigs == null || gwtCompConfigs.isEmpty()) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.INVALID_ARGUMENT);
            }
            for (GwtConfigComponent gwtCompConfig : gwtCompConfigs) {
                if (gwtCompConfig == null || gwtCompConfig.getConfigurationRevision() == null
                        || !gwtCompConfig.getConfigurationRevision().matches("[0-9a-f]{64}")
                        || revisions.put(gwtCompConfig.getComponentId(), gwtCompConfig.getConfigurationRevision()) != null) {
                    throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT);
                }
                componentConfigurations.add(getComponentConfiguration(cs, gwtCompConfig, removedChannels));
            }
            ConfigurationRevisionService service = ServiceLocator.getInstance()
                    .getService(ConfigurationRevisionService.class);
            dispatched = true;
            service.updateConfigurationsIfUnchanged(componentConfigurations, revisions);
        } catch (ConfigurationRevisionService.Rejected e) {
            GwtKuraErrorCode code = e.getReason() == ConfigurationRevisionService.Reason.CONFLICT
                    ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                    : e.getReason() == ConfigurationRevisionService.Reason.UNSUPPORTED
                            ? GwtKuraErrorCode.OPERATION_NOT_SUPPORTED : GwtKuraErrorCode.ILLEGAL_ARGUMENT;
            throw new GwtKuraException(code);
        } catch (KuraException | RuntimeException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
    }

    private static ComponentConfiguration getComponentConfiguration(ConfigurationService cs,
            GwtConfigComponent gwtCompConfig, Set<String> removedChannels) throws KuraException {
        Map<String, Object> properties = new HashMap<>();
        ComponentConfiguration currentCC = cs.getComponentConfiguration(gwtCompConfig.getComponentId());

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
            if (!GwtServerUtil.isUnsetPasswordPlaceholder(gwtConfigParam, objValue)) {
                properties.put(gwtConfigParam.getId(), objValue);
            }
        }

        // Force kura.service.pid into properties, if originally present
        if (currentConfigProp.get(KURA_SERVICE_PID) != null) {
            properties.put(KURA_SERVICE_PID, currentConfigProp.get(KURA_SERVICE_PID));
        }
        for (String channel : removedChannels) {
            String prefix = channel + AssetConstants.CHANNEL_PROPERTY_SEPARATOR.value();
            if (properties.keySet().stream().anyMatch(key -> key.startsWith(prefix))) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.INVALID_ARGUMENT);
            }
            // The ordinary Core write is a patch. Null explicitly removes a stored property.
            boolean found = false;
            for (String key : currentConfigProp.keySet()) {
                if (key.startsWith(prefix)) {
                    properties.put(key, null);
                    found = true;
                }
            }
            if (!found) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT);
            }
        }
        return new ComponentConfigurationImpl(currentCC.getPid(), null, properties);
    }

    public static void createFactoryComponent(String factoryPid, String pid) throws GwtKuraException {
        internalCreateFactoryComponent(factoryPid, pid, null);
    }

    public static void createFactoryComponent(String factoryPid, String pid, GwtConfigComponent properties)
            throws GwtKuraException {

        Map<String, Object> propertiesMap = GwtServerUtil.fillPropertiesFromConfiguration(properties, null);

        internalCreateFactoryComponent(factoryPid, pid, propertiesMap);
    }

    public static void createFactoryComponent(String factoryPid, String pid, Map<String, Object> properties)
            throws GwtKuraException {

        internalCreateFactoryComponent(factoryPid, pid, properties);
    }

    public static void createFactoryComponentIfDependenciesUnchanged(String factoryPid, String pid,
            Map<String, Object> properties, Map<String, String> expectedDependencies) throws GwtKuraException {
        if (expectedDependencies == null || expectedDependencies.isEmpty()) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        }
        internalCreateFactoryComponent(factoryPid, pid, properties, new HashMap<>(expectedDependencies));
    }

    private static void internalCreateFactoryComponent(String factoryPid, String pid, Map<String, Object> properties)
            throws GwtKuraException {
        internalCreateFactoryComponent(factoryPid, pid, properties, Collections.emptyMap());
    }

    private static void internalCreateFactoryComponent(String factoryPid, String pid, Map<String, Object> properties,
            Map<String, String> expectedDependencies) throws GwtKuraException {
        internalCreateFactoryComponent(null,factoryPid,pid,properties,expectedDependencies);
    }

    public static void createFactoryComponentRecorded(String operationId,String factoryPid,String pid,
            Map<String,Object> properties) throws GwtKuraException {
        GwtConfigurationOperations.validateId(operationId);
        if(pid==null||pid.trim().isEmpty())throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        internalCreateFactoryComponent(operationId,factoryPid,pid,properties,Collections.emptyMap());
    }

    public static void createFactoryComponentRecorded(String operationId,String factoryPid,String pid,
            GwtConfigComponent properties) throws GwtKuraException {
        GwtConfigurationOperations.validateId(operationId);
        createFactoryComponentRecorded(operationId,factoryPid,pid,
                GwtServerUtil.fillPropertiesFromConfiguration(properties,null));
    }

    private static void internalCreateFactoryComponent(String operationId,String factoryPid, String pid,
            Map<String,Object> properties,Map<String,String> expectedDependencies) throws GwtKuraException {
        boolean dispatched = false;
        try {
            if (factoryPid == null || factoryPid.trim().isEmpty()) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.INVALID_ARGUMENT);
            }
            if (pid == null || pid.trim().isEmpty()) {
                pid = factoryPid + "-Component-" + new Date().getTime();
            }
            String filterString = GwtServerUtil.configurationPidFilter(pid);
            // Parse before admission; an invalid observation filter cannot trigger a write.
            FrameworkUtil.createFilter(filterString);
            ConfigurationRevisionService service = ServiceLocator.getInstance()
                    .getService(ConfigurationRevisionService.class);
            ConfigurationRevisionService.Creation creation = new ConfigurationRevisionService.Creation(
                    factoryPid, pid, properties == null ? Collections.emptyMap() : properties);
            dispatched = true;
            if(operationId==null) {
                service.applyConfigurationPlanIfUnchanged(Collections.emptyList(),Collections.singletonList(creation),
                        Collections.emptySet(),expectedDependencies);
            } else {
                service.applyConfigurationPlanIfUnchanged(operationId,Collections.emptyList(),Collections.singletonList(creation),
                        Collections.emptySet(),expectedDependencies);
            }
            // This observes activation only. Timeout never authorizes deleting an admitted creation.
            if (!FactoryActivationObserver.await(FrameworkUtil.getBundle(GwtComponentServiceInternal.class)
                    .getBundleContext(), ServiceLocator.getInstance().getService(ServiceComponentRuntime.class),
                    pid, TimeUnit.SECONDS.toMillis(SERVICE_WAIT_TIMEOUT))) {
                throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
            }
        } catch (ConfigurationRevisionService.Rejected e) {
            throw new GwtKuraException(e.getReason() == ConfigurationRevisionService.Reason.CONFLICT
                    ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                    : e.getReason() == ConfigurationRevisionService.Reason.UNSUPPORTED
                            ? GwtKuraErrorCode.OPERATION_NOT_SUPPORTED : GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        } catch (GwtKuraException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        } catch (InvalidSyntaxException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        } catch (KuraException | RuntimeException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        }
    }

    /** Legacy PID-only calls cannot authorize deletion of a displayed instance. */
    public static void deleteFactoryConfiguration(String pid, boolean takeSnapshot) throws GwtKuraException {
        throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
    }

    public static void deleteFactoryConfigurationIfUnchanged(String pid, String revision) throws GwtKuraException {
        internalDeleteFactoryConfiguration(null,pid,revision);
    }

    public static void deleteFactoryConfigurationRecorded(String operationId,String pid,String revision)
            throws GwtKuraException {
        GwtConfigurationOperations.validateId(operationId);
        internalDeleteFactoryConfiguration(operationId,pid,revision);
    }

    private static void internalDeleteFactoryConfiguration(String operationId,String pid,String revision)
            throws GwtKuraException {
        boolean dispatched = false;
        try {
            if (pid == null || pid.trim().isEmpty() || revision == null || !revision.matches("[0-9a-f]{64}")) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT);
            }
            ConfigurationRevisionService service = ServiceLocator.getInstance()
                    .getService(ConfigurationRevisionService.class);
            dispatched = true;
            if(operationId==null) {
                service.applyConfigurationPlanIfUnchanged(Collections.emptyList(),Collections.emptyList(),
                        Collections.singleton(pid),Collections.singletonMap(pid,revision));
            } else {
                service.applyConfigurationPlanIfUnchanged(operationId,Collections.emptyList(),Collections.emptyList(),
                        Collections.singleton(pid),Collections.singletonMap(pid,revision));
            }
        } catch (ConfigurationRevisionService.Rejected e) {
            throw new GwtKuraException(e.getReason() == ConfigurationRevisionService.Reason.CONFLICT
                    ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                    : e.getReason() == ConfigurationRevisionService.Reason.UNSUPPORTED
                            ? GwtKuraErrorCode.OPERATION_NOT_SUPPORTED : GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        } catch (GwtKuraException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        } catch (KuraException | RuntimeException e) {
            throw new GwtKuraException(dispatched ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        }
    }

    public static List<String> findFactoryComponents() throws GwtKuraException {

        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<String> result = new ArrayList<>();
        List<String> servicesToBeHidden = new ArrayList<>();

        // finding all wire components to remove from the list as these factory
        // instances
        // are only shown in Kura Wires UI
        List<String> allWireComponents = findWireComponents();

        // find components that declare the
        // kura.ui.factory.hide component property
        List<String> hiddenFactories = findFactoryHideComponents();

        // finding services with kura.service.ui.hide property
        fillServicesToHideList(servicesToBeHidden);

        // get all the factory PIDs tracked by Configuration Service
        result.addAll(cs.getFactoryComponentPids());

        // remove all the wire components and the services to be hidden as these
        // are shown in different UI
        result.removeAll(allWireComponents);
        result.removeAll(servicesToBeHidden);
        result.removeAll(hiddenFactories);
        return result;
    }

    private static List<String> findWireComponents() throws GwtKuraException {
        final Set<String> wiresInterfaces = new HashSet<>(Arrays.asList(WireEmitter.class.getName(),
                WireReceiver.class.getName(), WireComponent.class.getName()));

        return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class,
                scr -> scr.getComponentDescriptionDTOs().stream().filter(dto -> {

                    for (String s : dto.serviceInterfaces) {
                        if (wiresInterfaces.contains(s)) {
                            return true;
                        }
                    }

                    return false;
                }).map(dto -> dto.name).collect(Collectors.toList()));

    }

    private static List<String> findFactoryHideComponents() throws GwtKuraException {
        final String hideStr = "kura.ui.factory.hide";
        return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class,
                scr -> scr.getComponentDescriptionDTOs().stream().filter(dto -> {

                    if (dto.properties.containsKey(hideStr)) {
                        Boolean ishide = false;
                        Object ishideObj = dto.properties.get(hideStr);
                        if (ishideObj instanceof Boolean) {
                            ishide = (Boolean) ishideObj;
                        } else {
                            ishide = Boolean.parseBoolean(ishideObj.toString());
                        }
                        if (ishide == null || ishide.equals(Boolean.TRUE)) {
                            return true;
                        } else {
                            return false;
                        }
                    } else if (Arrays.asList(dto.serviceInterfaces).contains("org.eclipse.kura.driver.Driver")) {
                        return true;
                    } else {
                        return false;
                    }
                }).map(dto -> dto.name).collect(Collectors.toList()));
    }

    private static List<ComponentConfiguration> sortConfigurationsByName(List<ComponentConfiguration> configs) {
        Collections.sort(configs, (arg0, arg1) -> {
            String name0;
            int start = arg0.getPid().lastIndexOf('.');
            int substringIndex = start + 1;
            if (start != -1 && substringIndex < arg0.getPid().length()) {
                name0 = arg0.getPid().substring(substringIndex);
            } else {
                name0 = arg0.getPid();
            }

            String name1;
            start = arg1.getPid().lastIndexOf('.');
            substringIndex = start + 1;
            if (start != -1 && substringIndex < arg1.getPid().length()) {
                name1 = arg1.getPid().substring(substringIndex);
            } else {
                name1 = arg1.getPid();
            }
            return name0.compareTo(name1);
        });
        return configs;
    }

    private static String stripPidPrefix(String pid) {
        int start = pid.lastIndexOf('.');
        if (start < 0) {
            return pid;
        } else {
            int begin = start + 1;
            if (begin < pid.length()) {
                return pid.substring(begin);
            } else {
                return pid;
            }
        }
    }

    private static void fillServicesToHideList(List<String> hidePidsList) throws GwtKuraException {
        Collection<ServiceReference<ConfigurableComponent>> configurableComponentReferences = ServiceLocator
                .getInstance().getServiceReferences(ConfigurableComponent.class, null);

        Collection<ServiceReference<SelfConfiguringComponent>> selfConfiguringComponentReferences = ServiceLocator
                .getInstance().getServiceReferences(SelfConfiguringComponent.class, null);

        List<ServiceReference<?>> componentReferences = new ArrayList<>();
        componentReferences.addAll(configurableComponentReferences);
        componentReferences.addAll(selfConfiguringComponentReferences);

        for (ServiceReference<?> componentReference : componentReferences) {
            Object propertyObject = componentReference.getProperty(KURA_SERVICE_PID);
            if (componentReference.getProperty(KURA_UI_SERVICE_HIDE) != null && propertyObject != null) {
                String servicePid = (String) propertyObject;
                hidePidsList.add(servicePid);
            }
            ServiceLocator.getInstance().ungetService(componentReference);
        }
    }

    private static List<GwtConfigComponent> findFilteredComponentConfigurationsInternal() throws GwtKuraException {

        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<GwtConfigComponent> gwtConfigs = new ArrayList<>();
        try {

            List<ComponentConfiguration> configs = cs.getComponentConfigurations();
            sortConfigurationsByName(configs);

            for (ComponentConfiguration config : configs) {
                GwtConfigComponent gwtConfigComponent = createEditableGwtComponentConfiguration(config, false);
                if (gwtConfigComponent != null) {
                    gwtConfigs.add(gwtConfigComponent);
                }
            }
        } catch (Exception e) {
            KuraExceptionHandler.handle(e);
        }

        return gwtConfigs;
    }

    private static List<GwtConfigComponent> findComponentConfigurationInternal(String componentPid)
            throws GwtKuraException {

        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<GwtConfigComponent> gwtConfigs = new ArrayList<>();
        try {
            ComponentConfiguration config = cs.getComponentConfiguration(componentPid);
            GwtConfigComponent fullGwtConfigComponent = config == null ? null
                    : createEditableGwtComponentConfiguration(config, true);
            if (fullGwtConfigComponent != null) {
                gwtConfigs.add(fullGwtConfigComponent);
            }
        } catch (Exception e) {
            KuraExceptionHandler.handle(e);
        }

        return gwtConfigs;
    }

    private static List<GwtConfigComponent> findFilteredComponentConfigurationInternal(String componentPid)
            throws GwtKuraException {

        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<GwtConfigComponent> gwtConfigs = new ArrayList<>();
        try {
            ComponentConfiguration config = cs.getComponentConfiguration(componentPid);

            if (config != null) {
                GwtConfigComponent gwtConfigComponent = createEditableGwtComponentConfiguration(config, false);
                gwtConfigs.add(gwtConfigComponent);
            }
        } catch (Exception e) {
            KuraExceptionHandler.handle(e);
        }

        return gwtConfigs;
    }

    private static GwtConfigComponent addNonMetatypeProperties(GwtConfigComponent baseGwtConfig,
            ComponentConfiguration config) {
        if (baseGwtConfig == null) { return null; }
        // Keep the localized declared definitions, including defaults and read-only
        // constraints. Only properties absent from that view need runtime typing.
        List<GwtConfigParameter> parameters = new ArrayList<>(baseGwtConfig.getParameters());
        Set<String> declared = parameters.stream().map(GwtConfigParameter::getId).collect(Collectors.toSet());
        if (config.getConfigurationProperties() != null) {
            parameters.addAll(getNonMetatypeProperties(config, declared));
        }
        baseGwtConfig.setParameters(parameters);
        return baseGwtConfig;
    }

    private static List<GwtConfigComponent> findComponentConfigurationsInternal() throws GwtKuraException {

        ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
        List<GwtConfigComponent> gwtConfigs = new ArrayList<>();
        try {

            List<ComponentConfiguration> configs = cs.getComponentConfigurations();
            sortConfigurationsByName(configs);

            for (ComponentConfiguration config : configs) {
                GwtConfigComponent gwtConfigComponent = createEditableGwtComponentConfiguration(config, false);
                gwtConfigs.add(gwtConfigComponent);
            }
        } catch (Exception e) {
            KuraExceptionHandler.handle(e);
        }

        return gwtConfigs;
    }

    private static GwtConfigComponent createMetatypeOnlyGwtComponentConfigurationInternal(
            ComponentConfiguration config) {
        GwtConfigComponent gwtConfig = null;

        OCD ocd = config.getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage());
        if (ocd != null) {

            gwtConfig = new GwtConfigComponent();
            gwtConfig.setComponentId(config.getPid());

            Map<String, Object> props = config.getConfigurationProperties();
            if (props != null && props.get(DRIVER_PID) != null) {
                gwtConfig.set(DRIVER_PID, props.get(DRIVER_PID));
            }

            if (props != null && props.get(SERVICE_FACTORY_PID) != null) {
                String name = ocd.getName();
                if (props.containsKey(ConfigurationService.KURA_SERVICE_NAME)) {
                    name = (String) props.get(ConfigurationService.KURA_SERVICE_NAME);
                }
                if (name == null || name.equals("")) {
                    name = stripPidPrefix(config.getPid());
                }
                gwtConfig.setComponentName(name);
                gwtConfig.setFactoryComponent(true);
                gwtConfig.setFactoryPid(String.valueOf(props.get(ConfigurationAdmin.SERVICE_FACTORYPID)));
            } else {
                gwtConfig.setComponentName(ocd.getName());
                gwtConfig.setFactoryComponent(false);
            }
            String descCription = "";
            if (props != null && props.containsKey(ConfigurationService.KURA_SERVICE_DESC)) {
                descCription = (String) props.get(ConfigurationService.KURA_SERVICE_DESC);
            }
            if (descCription == null || descCription.equals("")) {
                gwtConfig.setComponentDescription(ocd.getDescription());
            } else {
                gwtConfig.setComponentDescription(descCription);
            }
            if (ocd.getIcon() != null && !ocd.getIcon().isEmpty()) {
                Icon icon = ocd.getIcon().get(0);
                gwtConfig.setComponentIcon(icon.getResource());
            }

            List<GwtConfigParameter> gwtParams = new ArrayList<>();
            gwtConfig.setParameters(gwtParams);

            if (config.getConfigurationProperties() != null) {
                List<GwtConfigParameter> metatypeProps = getADProperties(config);
                gwtParams.addAll(metatypeProps);
            }
        }
        return gwtConfig;
    }

    /** Converts an already paired native read without obtaining a second revision. */
    public static GwtConfigComponent createPairedGwtComponentConfiguration(ConfigurationRevisionService.ReadView read)
            throws GwtKuraException {
        if (read == null || read.configuration() == null || read.revision() == null
                || !read.revision().matches("[0-9a-f]{64}")) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        }
        ComponentConfiguration config = read.configuration();
        GwtConfigComponent result = createMetatypeOnlyGwtComponentConfigurationInternal(config);
        if (result == null) {
            // Even a native stack member without editable ADs must remain visible
            // in the membership/revision view used to authorize whole-stack deletion.
            result = new GwtConfigComponent(); result.setComponentId(config.getPid());
            result.setComponentName(config.getPid()); result.setParameters(new ArrayList<>());
            Object factory = config.getConfigurationProperties().get(SERVICE_FACTORY_PID);
            result.setFactoryComponent(factory instanceof String);
            if (factory instanceof String) { result.setFactoryPid((String) factory); }
        }
        result.setConfigurationRevision(read.revision());
        return result;
    }

    /** One bounded read-only observation budget for an admitted native stack. */
    public static void observeCreatedFactoryComponents(Set<String> pids) throws GwtKuraException {
        if (pids == null || pids.isEmpty() || pids.size() > 512) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SERVICE_WAIT_TIMEOUT);
        try {
            BundleContext context = FrameworkUtil.getBundle(GwtComponentServiceInternal.class).getBundleContext();
            ServiceComponentRuntime runtime = ServiceLocator.getInstance().getService(ServiceComponentRuntime.class);
            for (String pid : new HashSet<>(pids)) {
                long remaining = deadline - System.nanoTime();
                if (pid == null || pid.isEmpty() || remaining <= 0 || !FactoryActivationObserver.await(context, runtime,
                        pid, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)))) {
                    throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        } catch (InvalidSyntaxException e) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        }
    }

    static GwtConfigComponent createEditableGwtComponentConfiguration(ComponentConfiguration config,
            boolean includeNonMetatype) throws GwtKuraException {
        String revision = null;
        try {
            ConfigurationRevisionService.ReadView read = ServiceLocator.getInstance()
                    .getService(ConfigurationRevisionService.class).readRevisionView(config.getPid());
            config = read.configuration();
            revision = read.revision();
        } catch (ConfigurationRevisionService.Rejected e) {
            // Keep read access for externally owned or currently uncertain components,
            // but never manufacture a writable baseline for that view.
        } catch (KuraException e) {
            KuraExceptionHandler.handle(e);
        }
        GwtConfigComponent result = createMetatypeOnlyGwtComponentConfiguration(config);
        if (result != null && includeNonMetatype) { result = addNonMetatypeProperties(result, config); }
        if (result != null) { result.setConfigurationRevision(revision); }
        return result;
    }

    private static GwtConfigComponent createMetatypeOnlyGwtComponentConfiguration(ComponentConfiguration config)
            throws GwtKuraException {
        final GwtConfigComponent gwtConfig = createMetatypeOnlyGwtComponentConfigurationInternal(config);
        if (gwtConfig != null) {

            boolean isWireComponent;

            final BundleContext bundleContext = FrameworkUtil.getBundle(GwtComponentServiceInternal.class)
                    .getBundleContext();

            try {
                isWireComponent = !bundleContext.getServiceReferences(WireComponent.class,
                        "(kura.service.pid=" + gwtConfig.getComponentName() + ")").isEmpty();
            } catch (InvalidSyntaxException e) {
                isWireComponent = false;
            }

            gwtConfig.setIsWireComponent(isWireComponent);
        }
        return gwtConfig;
    }

    private static List<GwtConfigParameter> getNonMetatypeProperties(ComponentConfiguration config) {
        return getNonMetatypeProperties(config, Collections.emptySet());
    }

    private static List<GwtConfigParameter> getNonMetatypeProperties(ComponentConfiguration config,
            Set<String> declared) {
        List<GwtConfigParameter> parameters = new ArrayList<>();
        for (Map.Entry<String, Object> entry : config.getConfigurationProperties().entrySet()) {
            if (declared.contains(entry.getKey())) { continue; }
            Object value = entry.getValue();
            if (value == null) { throw new IllegalArgumentException("Unresolved configuration field type"); }
            boolean array = value.getClass().isArray();
            boolean list = value instanceof List<?>;
            List<Object> elements = new ArrayList<>();
            if (array) {
                int length = Array.getLength(value);
                if (length > 256) { throw new IllegalArgumentException("Configuration field size exceeded"); }
                for (int i = 0; i < length; i++) { elements.add(Array.get(value, i)); }
            } else if (list) {
                if (((List<?>) value).size() > 256) {
                    throw new IllegalArgumentException("Configuration field size exceeded");
                }
                elements.addAll((List<?>) value);
            }
            Class<?> elementType = array ? value.getClass().getComponentType()
                    : list ? elements.isEmpty() || elements.get(0) == null ? null : elements.get(0).getClass()
                            : value.getClass();
            GwtConfigParameterType type = nonMetatypeType(elementType);
            GwtConfigParameter parameter = new GwtConfigParameter();
            parameter.setId(entry.getKey()); parameter.setName(entry.getKey()); parameter.setType(type);
            parameter.setCardinality(array ? Integer.MAX_VALUE : list ? -Integer.MAX_VALUE : 0);
            parameter.setMultiValued(array || list);
            if (array || list) {
                List<String> values = new ArrayList<>();
                for (Object element : elements) {
                    if (element == null || nonMetatypeType(element.getClass()) != type) {
                        throw new IllegalArgumentException("Unresolved configuration field type");
                    }
                    values.add(type == GwtConfigParameterType.PASSWORD ? GwtServerUtil.PASSWORD_PLACEHOLDER
                            : String.valueOf(element));
                }
                parameter.setValues(values.toArray(new String[0]));
            } else {
                parameter.setValue(type == GwtConfigParameterType.PASSWORD ? GwtServerUtil.PASSWORD_PLACEHOLDER
                        : String.valueOf(value));
            }
            parameters.add(parameter);
        }
        return parameters;
    }

    private static GwtConfigParameterType nonMetatypeType(Class<?> type) {
        if (type == String.class) { return GwtConfigParameterType.STRING; }
        if (type == Long.class || type == long.class) { return GwtConfigParameterType.LONG; }
        if (type == Double.class || type == double.class) { return GwtConfigParameterType.DOUBLE; }
        if (type == Float.class || type == float.class) { return GwtConfigParameterType.FLOAT; }
        if (type == Integer.class || type == int.class) { return GwtConfigParameterType.INTEGER; }
        if (type == Byte.class || type == byte.class) { return GwtConfigParameterType.BYTE; }
        if (type == Character.class || type == char.class) { return GwtConfigParameterType.CHAR; }
        if (type == Boolean.class || type == boolean.class) { return GwtConfigParameterType.BOOLEAN; }
        if (type == Short.class || type == short.class) { return GwtConfigParameterType.SHORT; }
        if (type == Password.class) { return GwtConfigParameterType.PASSWORD; }
        throw new IllegalArgumentException("Unsupported configuration field type");
    }

    private static List<GwtConfigParameter> getADProperties(ComponentConfiguration config) {
        List<GwtConfigParameter> gwtParams = new ArrayList<>();
        OCD ocd = config.getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage());
        for (AD ad : ocd.getAD()) {
            gwtParams.add(GwtServerUtil.toGwtConfigParameter(ad, config.getConfigurationProperties().get(ad.getId())));
        }
        return gwtParams;
    }

    /** Raw CM updates lack a displayed revision and bypass Core validation/snapshots. */
    public static void updateProperties(String pid, Map<String, Object> properties) throws GwtKuraException {
        throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
    }

    public static List<String> getDriverFactoriesList() throws GwtKuraException {
        return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class,
                runtime -> runtime == null ? Collections.emptyList()
                        : getDriverFactoryPids(runtime.getComponentDescriptionDTOs()));
    }

    static List<String> getDriverFactoryPids(final Collection<ComponentDescriptionDTO> components) {
        return components.stream().filter(component -> component != null && component.serviceInterfaces != null
                && "require".equals(component.configurationPolicy)
                && Arrays.asList(component.serviceInterfaces).contains(Driver.class.getName())
                && (Arrays.asList(component.serviceInterfaces).contains(ConfigurableComponent.class.getName())
                        || Arrays.asList(component.serviceInterfaces).contains(SelfConfiguringComponent.class.getName())))
                .map(GwtServerUtil::getFactoryPid).filter(Objects::nonNull).distinct().collect(Collectors.toList());
    }





    public static Map<String, String> getPidsFromTarget(final String componentName, final String targetRef) {

        Map<String, String> result = new HashMap<>();

        final BundleContext context = FrameworkUtil.getBundle(GwtWireGraphService.class).getBundleContext();
        ServiceReference<ServiceComponentRuntime> scrServiceRef = context
                .getServiceReference(ServiceComponentRuntime.class);
        try {
            final ServiceComponentRuntime scrService = context.getService(scrServiceRef);

            final Set<String> referenceInterfaces = scrService.getComponentDescriptionDTOs().stream()
                    .filter(componentDescription -> componentDescription.name.equals(componentName))
                    .map(componentDescription -> {
                        ReferenceDTO[] references = componentDescription.references;
                        for (ReferenceDTO reference : references) {
                            if (targetRef.equals(reference.name)) {
                                return reference.interfaceName;
                            }
                        }
                        return null;
                    }).filter(Objects::nonNull).collect(Collectors.toSet());

            referenceInterfaces.forEach(reference -> {
                try {
                    ServiceReference<?>[] serviceReferences = context.getServiceReferences(reference, null);

                    if (isNull(serviceReferences)) {
                        return;
                    }

                    Arrays.stream(serviceReferences).forEach(serviceReference -> {
                        String servicePid = (String) serviceReference.getProperty(KURA_SERVICE_PID);
                        String serviceName = (String) serviceReference
                                .getProperty(ConfigurationService.KURA_SERVICE_NAME);
                        result.put(servicePid, serviceName);
                        ServiceLocator.getInstance().ungetService(serviceReference);
                    });
                } catch (InvalidSyntaxException e) {
                    // Nothing to do
                }
            });

        } finally {
            context.ungetService(scrServiceRef);
        }

        return result;
    }

}
