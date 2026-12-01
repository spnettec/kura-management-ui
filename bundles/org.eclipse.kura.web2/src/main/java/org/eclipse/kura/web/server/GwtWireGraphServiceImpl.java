/*******************************************************************************
 * Copyright (c) 2016, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *  Amit Kumar Mondal
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.web.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.core.configuration.metatype.Tad;
import org.eclipse.kura.core.configuration.metatype.Tocd;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.driver.descriptor.DriverDescriptor;
import org.eclipse.kura.driver.descriptor.DriverDescriptorService;
import org.eclipse.kura.internal.wire.asset.WireAssetChannelDescriptor;
import org.eclipse.kura.internal.wire.asset.WireAssetOCD;
import org.eclipse.kura.locale.LocaleContextHolder;
import org.eclipse.kura.web.server.util.GwtFeatureUtil;
import org.eclipse.kura.web.server.util.GwtServerUtil;
import org.eclipse.kura.web.server.util.GwtWireAssetConstants;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.IdHelper;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtSupportedFeatures;
import org.eclipse.kura.web.shared.model.GwtWireComponentConfiguration;
import org.eclipse.kura.web.shared.model.GwtWireComponentDescriptor;
import org.eclipse.kura.web.shared.model.GwtWireComposerStaticInfo;
import org.eclipse.kura.web.shared.model.GwtWireConfiguration;
import org.eclipse.kura.web.shared.model.GwtWireGraph;
import org.eclipse.kura.web.shared.model.GwtWireGraphConfiguration;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtWireGraphService;
import org.eclipse.kura.wire.WireComponent;
import org.eclipse.kura.wire.WireEmitter;
import org.eclipse.kura.wire.WireReceiver;
import org.eclipse.kura.wire.graph.MultiportWireConfiguration;
import org.eclipse.kura.wire.graph.WireComponentConfiguration;
import org.eclipse.kura.wire.graph.WireComponentDefinition;
import org.eclipse.kura.wire.graph.WireComponentDefinitionService;
import org.eclipse.kura.wire.graph.WireGraphConfiguration;
import org.eclipse.kura.wire.graph.WireGraphService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * The class GwtWireGraphServiceImpl implements {@link GwtWireGraphService}
 */
public final class GwtWireGraphServiceImpl extends OsgiRemoteServiceServlet implements GwtWireGraphService {

    private static final ComponentConfiguration WIRE_ASSET_OCD_CONFIG = new ComponentConfigurationImpl(
            "org.eclipse.kura.wire.WireAsset", new WireAssetOCD(), new HashMap<>());
    private static final Filter DRIVER_FILTER = getFilterUnchecked("(objectClass=org.eclipse.kura.driver.Driver)");
    private static final Filter WIRE_FILTER = getFilterUnchecked("(|(objectClass=org.eclipse.kura.wire.WireComponent)"
            + "(objectClass=org.eclipse.kura.wire.WireEmitter)(objectClass=org.eclipse.kura.wire.WireReceiver))");
    private static final Filter ADDITIONAL_CONFIGS_FILTER = getFilterUnchecked(
            "(|(objectClass=org.eclipse.kura.driver.Driver)(service.factoryPid=org.eclipse.kura.wire.WireAsset))");

    private static final long serialVersionUID = -6577843865830245755L;

    @Override
    public GwtConfigComponent getGwtChannelDescriptor(final GwtXSRFToken xsrfToken, final String driverPid)
            throws GwtKuraException {
        checkWiresRequest(xsrfToken);
        
        final DriverDescriptorService driverDescriptorService = ServiceLocator.getInstance()
                .getService(DriverDescriptorService.class);

        Optional<DriverDescriptor> driverDescriptorOptional = driverDescriptorService.getDriverDescriptor(driverPid);

        if (driverDescriptorOptional.isPresent()) {
            DriverDescriptor driverDescriptor = driverDescriptorOptional.get();
            return GwtServerUtil.toGwtConfigComponent(driverDescriptor, LocaleContextHolder.getLocale().getLanguage());
        } else {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR);
        }
    }

    private void fillGwtRenderingProperties(GwtWireComponentConfiguration component,
            Map<String, Object> renderingProperties) {
        component.setInputPortCount((Integer) renderingProperties.get("inputPortCount"));
        component.setOutputPortCount((Integer) renderingProperties.get("outputPortCount"));
        component.setPositionX(getOrDefault(renderingProperties, "position.x", 0.0f));
        component.setPositionY(getOrDefault(renderingProperties, "position.y", 0.0f));
    }

    @SuppressWarnings("unchecked")
    private static <T> T getOrDefault(final Map<String, Object> properties, final String key, final T defaultValue) {
        final Object raw = properties.get(key);

        if (defaultValue.getClass().isInstance(raw)) {
            return (T) raw;
        }

        return defaultValue;
    }

    @Override
    public GwtWireGraphConfiguration getWiresConfiguration(final GwtXSRFToken xsrfToken) throws GwtKuraException {
        checkWiresRequest(xsrfToken);

        return getWiresConfigurationInternal();
    }

    private GwtWireGraphConfiguration getWiresConfigurationInternal() throws GwtKuraException {
        final List<String> allActivePids = new ArrayList<>();
        final Set<String> driverPids = new HashSet<>();
        for (ServiceReference<?> ref : getAllServiceReferences()) {
            Object pid = ref.getProperty(ConfigurationService.KURA_SERVICE_PID);
            if (pid instanceof String) {
                allActivePids.add((String) pid);
                if (DRIVER_FILTER.match(ref)) { driverPids.add((String) pid); }
            }
        }
        List<ComponentConfiguration> candidates = ServiceLocator.applyToServiceOptionally(ConfigurationService.class,
                cs -> cs.getComponentConfigurations(ADDITIONAL_CONFIGS_FILTER));
        Set<String> additionalPids = new HashSet<>();
        for (ComponentConfiguration candidate : candidates) { additionalPids.add(candidate.getPid()); }
        WireGraphService.EditingView view = readEditingView(additionalPids);
        GwtWireGraphConfiguration result = new GwtWireGraphConfiguration();
        Map<String, String> revisions = new HashMap<>();
        view.views().forEach((pid, read) -> revisions.put(pid, read.revision()));
        result.setConfigurationRevisions(revisions);
        Set<String> inGraph = new HashSet<>();
        List<GwtWireComponentConfiguration> components = new ArrayList<>();
        for (WireComponentConfiguration component : view.graph().getWireComponentConfigurations()) {
            String pid = component.getConfiguration().getPid();
            GwtConfigComponent config = editableView(view.views().get(pid));
            if (config == null) { config = new GwtConfigComponent(); config.setComponentId(pid); }
            config.setIsWireComponent(true);
            GwtWireComponentConfiguration wireComponent = new GwtWireComponentConfiguration();
            wireComponent.setConfiguration(config); fillGwtRenderingProperties(wireComponent, component.getProperties());
            components.add(wireComponent); inGraph.add(pid);
        }
        result.setWireComponentConfigurations(components);
        result.setWires(view.graph().getWireConfigurations().stream().map(wire -> {
            GwtWireConfiguration config = new GwtWireConfiguration();
            config.setEmitterPid(wire.getEmitterPid()); config.setEmitterPort(wire.getEmitterPort());
            config.setReceiverPid(wire.getReceiverPid()); config.setReceiverPort(wire.getReceiverPort());
            return config;
        }).collect(Collectors.toList()));
        List<GwtConfigComponent> additional = new ArrayList<>();
        for (String pid : additionalPids) {
            ConfigurationRevisionService.ReadView read = view.views().get(pid);
            Object factory = read.configuration().getConfigurationProperties().get(ConfigurationAdmin.SERVICE_FACTORYPID);
            boolean driver = driverPids.contains(pid);
            if (driver || "org.eclipse.kura.wire.WireAsset".equals(factory) && !inGraph.contains(pid)) {
                GwtConfigComponent config = editableView(read);
                if (config != null) { config.setIsDriver(driver); additional.add(config); }
            }
        }
        result.setAdditionalConfigurations(additional); result.setAllActivePids(allActivePids);
        return result;
    }

    private static GwtConfigComponent editableView(ConfigurationRevisionService.ReadView read) {
        GwtConfigComponent config = GwtServerUtil.toGwtConfigComponent(read.configuration(),
                LocaleContextHolder.getLocale().getLanguage());
        if (config != null) { config.setConfigurationRevision(read.revision()); }
        return config;
    }

    private static WireGraphService.EditingView readEditingView(Set<String> additionalPids) throws GwtKuraException {
        WireGraphService service = ServiceLocator.getInstance().getService(WireGraphService.class);
        try { return service.getForEditing(additionalPids); }
        catch (ConfigurationRevisionService.Rejected e) { throw rejected(e); }
        catch (KuraException e) { throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR); }
    }

    private static GwtKuraException rejected(ConfigurationRevisionService.Rejected e) {
        switch (e.getReason()) {
        case CONFLICT: case NOT_FOUND: return new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        case UNSUPPORTED: return new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        default: return new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
    }

    private Map<String, Object> getRenderingProperties(GwtWireComponentConfiguration component) {

        final Map<String, Object> result = new HashMap<>();

        result.put("inputPortCount", component.getInputPortCount());
        result.put("outputPortCount", component.getOutputPortCount());
        result.put("position.x", (float) component.getPositionX());
        result.put("position.y", (float) component.getPositionY());

        return result;
    }

    @Override
    public void updateWireConfiguration(final GwtXSRFToken xsrfToken, GwtWireGraphConfiguration graph,
            List<GwtConfigComponent> additional) throws GwtKuraException {
        checkWiresRequest(xsrfToken);
        if (graph == null || graph.getWireComponentConfigurations() == null || graph.getWires() == null
                || additional == null || graph.getConfigurationRevisions().isEmpty()) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        }
        for (GwtWireComponentConfiguration component : graph.getWireComponentConfigurations()) {
            if (component == null || component.getConfiguration() == null || component.getConfiguration().getParameters() == null
                    || !GwtServerUtil.isFactoryOfAnyService(component.getConfiguration().getFactoryId(),
                            WireComponent.class, WireEmitter.class, WireReceiver.class)) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            }
        }
        for (GwtConfigComponent component : additional) {
            if (component == null || component.getComponentId() == null || component.getParameters() == null) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            }
        }
        Map<String, String> baselines = graph.getConfigurationRevisions();
        WireGraphService.EditingView view = readEditingView(baselines.keySet());
        Set<String> existingDrivers = validateBaselineScope(view);
        for (GwtConfigComponent component : additional) {
            String pid = component.getComponentId();
            if (!existingDrivers.contains(pid)) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            }
            ConfigurationRevisionService.ReadView original = view.views().get(pid);
            if (original == null || original.configuration() == null) {
                throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
            }
            Map<String, Object> properties = original.configuration().getConfigurationProperties();
            String factory = component.getFactoryId();
            if (factory == null || properties == null || !factory.equals(properties.get(ConfigurationAdmin.SERVICE_FACTORYPID))) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            }
        }
        List<WireComponentConfiguration> components = new ArrayList<>();
        for (GwtWireComponentConfiguration component : graph.getWireComponentConfigurations()) {
            GwtConfigComponent received = component.getConfiguration();
            ConfigurationRevisionService.ReadView original = view.views().get(received.getComponentId());
            ComponentConfiguration previous = original == null ? null : original.configuration();
            if (previous != null && !Objects.equals(received.getFactoryId(),
                    previous.getConfigurationProperties().get(ConfigurationAdmin.SERVICE_FACTORYPID))) {
                // A replacement factory does not inherit another factory's secrets,
                // read-only values or implicit component name/description.
                previous = null;
            }
            ComponentConfiguration config = previous == null ? GwtServerUtil.fromNewGwtConfigComponent(received)
                    : GwtServerUtil.fromGwtConfigComponent(received, previous);
            components.add(new WireComponentConfiguration(config, getRenderingProperties(component)));
        }
        List<MultiportWireConfiguration> wires = graph.getWires().stream().map(wire ->
                new MultiportWireConfiguration(wire.getEmitterPid(), wire.getReceiverPid(),
                        wire.getEmitterPort(), wire.getReceiverPort())).collect(Collectors.toList());
        List<ComponentConfiguration> additions = new ArrayList<>();
        for (GwtConfigComponent component : additional) {
            ConfigurationRevisionService.ReadView original = view.views().get(component.getComponentId());
            additions.add(GwtServerUtil.fromGwtConfigComponent(component, original.configuration()));
        }
        WireGraphService service = ServiceLocator.getInstance().getService(WireGraphService.class);
        try { service.updateIfUnchanged(new WireGraphConfiguration(components, wires), additions, baselines); }
        catch (ConfigurationRevisionService.Rejected e) { throw rejected(e); }
        catch (KuraException | RuntimeException e) {
            // A dispatched graph plan can already have changed factories or properties.
            // No legacy fallback, compensating replay or automatic resubmission.
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
        }
    }

    private static Set<String> validateBaselineScope(WireGraphService.EditingView view) throws GwtKuraException {
        Set<String> existingWires = new HashSet<>();
        Set<String> existingDrivers = new HashSet<>();
        // Classify exact service PIDs, without interpreting client strings as LDAP filters.
        for (ServiceReference<?> reference : getAllServiceReferences()) {
            Object pid = reference.getProperty(ConfigurationService.KURA_SERVICE_PID);
            if (!(pid instanceof String)) { continue; }
            if (WIRE_FILTER.match(reference)) { existingWires.add((String) pid); }
            if (DRIVER_FILTER.match(reference)) { existingDrivers.add((String) pid); }
        }
        Set<String> graphMembers = new HashSet<>();
        for (WireComponentConfiguration component : view.graph().getWireComponentConfigurations()) {
            String pid = component.getConfiguration().getPid(); graphMembers.add(pid);
            if (!existingWires.contains(pid)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        }
        for (Map.Entry<String, ConfigurationRevisionService.ReadView> entry : view.views().entrySet()) {
            if (graphMembers.contains(entry.getKey()) || "org.eclipse.kura.wire.graph.WireGraphService".equals(entry.getKey())) { continue; }
            Object factory = entry.getValue().configuration().getConfigurationProperties().get(ConfigurationAdmin.SERVICE_FACTORYPID);
            if (!existingDrivers.contains(entry.getKey())
                    && !("org.eclipse.kura.wire.WireAsset".equals(factory) && existingWires.contains(entry.getKey()))) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            }
        }
        return existingDrivers;
    }

    private void fillWireComponentDefinitions(List<GwtWireComponentDescriptor> resultDescriptors,
            List<GwtConfigComponent> resultDefinitions, GwtSupportedFeatures supportedFeatures)
            throws GwtKuraException {

        ServiceLocator.applyToServiceOptionally(WireComponentDefinitionService.class,
                wireComponentDefinitionService -> {
                    for (WireComponentDefinition wireComponentDefinition : wireComponentDefinitionService
                            .getComponentDefinitions()) {
                        ComponentConfigurationImpl impl = (ComponentConfigurationImpl) wireComponentDefinition
                                .getComponentOCD();
                        if (impl.getPid().equals(WIRE_ASSET_OCD_CONFIG.getPid())) {
                            impl.setDefinition((Tocd) WIRE_ASSET_OCD_CONFIG
                                    .getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage()));
                        } else {
                            Tocd ocd0 = (Tocd) impl
                                    .getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage());
                            impl.setDefinition(ocd0);
                        }

                        final GwtWireComponentDescriptor result = new GwtWireComponentDescriptor(
                                toComponentName(wireComponentDefinition),
                                toComponentDescription(wireComponentDefinition),
                                wireComponentDefinition.getFactoryPid(), wireComponentDefinition.getMinInputPorts(),
                                wireComponentDefinition.getMaxInputPorts(),
                                wireComponentDefinition.getDefaultInputPorts(),
                                wireComponentDefinition.getMinOutputPorts(),
                                wireComponentDefinition.getMaxOutputPorts(),
                                wireComponentDefinition.getDefaultOutputPorts(),
                                wireComponentDefinition.getInputPortNames(),
                                wireComponentDefinition.getOutputPortNames());

                        final GwtConfigComponent ocd = GwtServerUtil.toGwtConfigComponent(
                                wireComponentDefinition.getComponentOCD(),
                                LocaleContextHolder.getLocale().getLanguage());
                        if (ocd != null) {
                            resultDefinitions.add(ocd);
                        }
                        result.setToolsSorted(wireComponentDefinition.getToolsSorted());
                        resultDescriptors.add(result);
                    }

                    if (supportedFeatures.isAssetAvailable() && supportedFeatures.areDriverServicesAvailable()) {
                        resultDefinitions.add(GwtServerUtil.toGwtConfigComponent(WIRE_ASSET_OCD_CONFIG, LocaleContextHolder.getLocale().getLanguage()));
                    }
                    if (supportedFeatures.isAssetAvailable() && !supportedFeatures.areDriverServicesAvailable()) {
                        resultDescriptors.removeIf(c -> GwtWireAssetConstants.WIRE_ASSET_PID.equals(c.getFactoryPid()));
                    }
                    return null;
                });
    }

    private void checkWiresRequest(final GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token);
        if (!GwtFeatureUtil.areWiresServicesAvailable()) {
            throw new GwtKuraException(GwtKuraErrorCode.SERVICE_NOT_ENABLED);
        }
    }

    private String toComponentName(WireComponentDefinition wireComponentDefinition) {
        if (wireComponentDefinition.getComponentOCD() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        if (wireComponentDefinition.getComponentOCD().getDefinition() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        if (wireComponentDefinition.getComponentOCD().getDefinition().getName() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        return wireComponentDefinition.getComponentOCD().getDefinition().getName();
    }

    private String toComponentDescription(WireComponentDefinition wireComponentDefinition) {
        if (wireComponentDefinition.getComponentOCD() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        if (wireComponentDefinition.getComponentOCD().getDefinition() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        if (wireComponentDefinition.getComponentOCD().getDefinition().getName() == null) {
            return IdHelper.getLastIdComponent(wireComponentDefinition.getFactoryPid());
        }

        return wireComponentDefinition.getComponentOCD().getDefinition().getDescription();
    }

    @Override
    public GwtWireComposerStaticInfo getWireComposerStaticInfo(GwtXSRFToken xsrfToken) throws GwtKuraException {
        checkWiresRequest(xsrfToken);

        return getWireComposerStaticInfoInternal();
    }

    private GwtWireComposerStaticInfo getWireComposerStaticInfoInternal() throws GwtKuraException {
        final GwtWireComposerStaticInfo result = new GwtWireComposerStaticInfo();

        final List<GwtWireComponentDescriptor> componentDescriptors = new ArrayList<>();
        final List<GwtConfigComponent> componentDefinitions = new ArrayList<>();
        final List<GwtConfigComponent> driverDescriptors = new ArrayList<>();

        final GwtSupportedFeatures supportedFeatures = GwtFeatureUtil.getSupportedFeatures();
        fillWireComponentDefinitions(componentDescriptors, componentDefinitions, supportedFeatures);

        if (supportedFeatures.areDriverServicesAvailable()) {
            GwtServerUtil.fillDriverDefinitions(componentDefinitions);
            GwtServerUtil.fillDriverDescriptors(driverDescriptors);
        }

        result.setComponentDefinitions(componentDefinitions);
        result.setWireComponentDescriptors(componentDescriptors);
        result.setDriverDescriptors(driverDescriptors);

        if (supportedFeatures.isAssetAvailable() && supportedFeatures.areDriverServicesAvailable()) {
            GwtConfigComponent wireAssetChannelDescriptor = GwtServerUtil.toGwtConfigComponent(
                    toComponentConfiguration("", WireAssetChannelDescriptor.get().getDescriptor()),
                    LocaleContextHolder.getLocale().getLanguage());
            result.setBaseChannelDescriptor(wireAssetChannelDescriptor);
        }

        return result;
    }

    private ComponentConfiguration toComponentConfiguration(String pid, Object descriptor) {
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

    private static Filter getFilterUnchecked(final String filter) {
        try {
            return FrameworkUtil.createFilter(filter);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Filter getFilter(final String filter) throws GwtKuraException {
        try {
            return FrameworkUtil.createFilter(filter);
        } catch (final Exception e) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
    }

    private static ServiceReference<?>[] getAllServiceReferences() {
        final BundleContext context = FrameworkUtil.getBundle(GwtDriverAndAssetServiceImpl.class).getBundleContext();
        try {
            ServiceReference<?>[] references = context.getAllServiceReferences(null, null);
            return references == null ? new ServiceReference<?>[0] : references;
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public GwtWireGraph getWireGraph(final GwtXSRFToken xsrfToken) throws GwtKuraException {
        checkWiresRequest(xsrfToken);

        final GwtWireComposerStaticInfo staticInfo = getWireComposerStaticInfoInternal();
        final GwtWireGraphConfiguration wireGraphConfiguration = getWiresConfigurationInternal();

        return new GwtWireGraph(staticInfo, wireGraphConfiguration);
    }

}
