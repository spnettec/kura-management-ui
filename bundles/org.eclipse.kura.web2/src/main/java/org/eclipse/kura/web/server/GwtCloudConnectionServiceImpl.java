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
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.web.server;

import static java.lang.String.format;
import static org.eclipse.kura.configuration.ConfigurationService.KURA_SERVICE_PID;
import static org.eclipse.kura.web.server.util.ServiceLocator.withAllServiceReferences;
import static org.eclipse.kura.web.server.util.ServiceLocator.withAllServices;
import static org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry.GwtCloudConnectionState.CONNECTED;
import static org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry.GwtCloudConnectionState.DISCONNECTED;
import static org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry.GwtCloudConnectionState.UNREGISTERED;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Collections;
import java.util.UUID;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.eclipse.kura.KuraConnectException;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.cloud.CloudService;
import org.eclipse.kura.cloud.factory.CloudServiceFactory;
import org.eclipse.kura.cloudconnection.CloudConnectionConstants;
import org.eclipse.kura.cloudconnection.CloudConnectionManager;
import org.eclipse.kura.cloudconnection.CloudEndpoint;
import org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory;
import org.eclipse.kura.cloudconnection.publisher.CloudPublisher;
import org.eclipse.kura.cloudconnection.subscriber.CloudSubscriber;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.data.DataService;
import org.eclipse.kura.locale.LocaleContextHolder;
import org.eclipse.kura.web.server.util.GwtComponentServiceInternal;
import org.eclipse.kura.web.server.util.GwtServerUtil;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.server.util.ServiceLocator.ServiceConsumer;
import org.eclipse.kura.web.server.util.ServiceLocator.ServiceReferenceConsumer;
import org.eclipse.kura.web.shared.FilterUtil;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtCloudComponentFactories;
import org.eclipse.kura.web.shared.model.GwtCloudStackConfiguration;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionEntry.GwtCloudConnectionType;
import org.eclipse.kura.web.shared.model.GwtCloudEntry;
import org.eclipse.kura.web.shared.model.GwtCloudPubSubEntry;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.ComponentConstants;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GwtCloudConnectionServiceImpl extends OsgiRemoteServiceServlet implements GwtCloudConnectionService {

    private static final long serialVersionUID = 693996483299382655L;

    private static final String CLOUD_CONNECTION_FACTORY_FILTER = "(|(objectClass=org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory)(objectClass=org.eclipse.kura.cloud.factory.CloudServiceFactory))";

    private static final String KURA_UI_CSF_PID_DEFAULT = "kura.ui.csf.pid.default";
    private static final String KURA_UI_CSF_PID_REGEX = "kura.ui.csf.pid.regex";

    private static final String CLOUD_PUBLISHER = CloudPublisher.class.getName();
    private static final String CLOUD_SUBSCRIBER = CloudSubscriber.class.getName();

    private static final String DATA_SERVICE_REFERENCE_NAME = "DataService";

    private static final Logger logger = LoggerFactory.getLogger(GwtCloudConnectionServiceImpl.class);

    @Override
    public List<GwtCloudEntry> findCloudEntries() throws GwtKuraException {

        final List<GwtCloudEntry> result = new ArrayList<>();

        withAllCloudConnectionFactories(service -> {

            for (final String pid : service.getManagedCloudConnectionPids()) {
                if (pid == null) {
                    continue;
                }
                final String factoryPid = service.getFactoryPid();
                if (factoryPid == null) {
                    return;
                }
                final GwtCloudConnectionEntry cloudConnectionEntry = new GwtCloudConnectionEntry();
                cloudConnectionEntry.setCloudConnectionFactoryPid(factoryPid);
                cloudConnectionEntry.setPid(pid);
                cloudConnectionEntry.setCloudName(service.getCloudName(pid));
                cloudConnectionEntry.setFactoryName(service.getFactoryName());

                fillState(cloudConnectionEntry);

                result.add(cloudConnectionEntry);
            }

        });

        result.addAll(getPublisherInstances());
        result.addAll(getSubscriberInstances());

        return result;
    }

    private static void fillState(final GwtCloudConnectionEntry cloudConnectionEntry) throws GwtKuraException {

        cloudConnectionEntry.setState(UNREGISTERED);

        final String filter = format("(%s=%s)", KURA_SERVICE_PID, cloudConnectionEntry.getPid());

        withAllServiceReferences(null, filter, (ref, ctx) -> {
            try {
                cloudConnectionEntry.setName((String) ref.getProperties().get("name"));
                cloudConnectionEntry.setComponentDescription((String) ref.getProperties().get("componentDescription"));
                Object service = ctx.getService(ref);
                if (service instanceof CloudConnectionManager) {
                    cloudConnectionEntry
                            .setState(((CloudConnectionManager) service).isConnected() ? CONNECTED : DISCONNECTED);
                    cloudConnectionEntry.setConnectionType(GwtCloudConnectionType.CONNECTION);
                } else if (service instanceof CloudEndpoint) {
                    cloudConnectionEntry.setConnectionType(GwtCloudConnectionType.ENDPOINT);
                } else if (service instanceof CloudService) {
                    cloudConnectionEntry.setState(((CloudService) service).isConnected() ? CONNECTED : DISCONNECTED);
                    cloudConnectionEntry.setConnectionType(GwtCloudConnectionType.CONNECTION);
                }
            } finally {
                ctx.ungetService(ref);
            }
        });
    }

    @Override
    public GwtCloudComponentFactories getCloudComponentFactories() throws GwtKuraException {
        final Map<String, String> cloudConnectionFactoryPidNames = new HashMap<>();

        withAllCloudConnectionFactories(
                service -> cloudConnectionFactoryPidNames.put(service.getFactoryPid(), service.getFactoryName()));

        final List<GwtCloudEntry> pubSubFactories = getPubSubFactories();

        final GwtCloudComponentFactories result = new GwtCloudComponentFactories();

        result.setCloudConnectionFactoryPidNames(cloudConnectionFactoryPidNames);
        result.setPubSubFactories(pubSubFactories);

        return result;
    }

    @Override
    public List<String> findStackPidsByFactory(final String factoryPid, final String cloudServicePid)
            throws GwtKuraException {

        final List<String> result = new ArrayList<>();

        withAllCloudConnectionFactories(factory -> {
            if (factoryPid.equals(factory.getFactoryPid())) {
                result.addAll(factory.getStackComponentsPids(cloudServicePid));
            }
        });

        return result;
    }

    @Override
    public List<GwtConfigComponent> getStackConfigurationsByFactory(final String factoryPid,
            final String cloudServicePid) throws GwtKuraException {

        final List<String> result = new ArrayList<>();

        withAllCloudConnectionFactories(factory -> {
            if (factoryPid.equals(factory.getFactoryPid())) {
                result.addAll(factory.getStackComponentsPids(cloudServicePid));
            }
        });

        final List<GwtConfigComponent> configs = GwtComponentServiceInternal
                .findComponentConfigurations(FilterUtil.getPidFilter(result.iterator()));

        return configs;
    }

    @Override
    public void createCloudServiceFromFactory(GwtXSRFToken xsrfToken, String factoryPid, String cloudServicePid,
            String name, String description) throws GwtKuraException {
        checkXSRFToken(xsrfToken);
        requireCloudFactoryArguments(factoryPid, cloudServicePid == null || cloudServicePid.trim().isEmpty()
                ? factoryPid : cloudServicePid);
        final String pid = cloudServicePid == null || cloudServicePid.trim().isEmpty()
                ? factoryPid + "-Cloud-" + UUID.randomUUID() : cloudServicePid;
        final boolean[] dispatched = { false };
        try {
            withUniqueCloudConnectionFactory(factoryPid, factory -> {
                dispatched[0] = true;
                Set<String> created = factory.createConfigurationIfAbsent(pid, name, description);
                if (created == null || !created.contains(pid)) {
                    throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
                }
                GwtComponentServiceInternal.observeCreatedFactoryComponents(created);
                return null;
            });
        } catch (ConfigurationRevisionService.Rejected e) { throw cloudRejection(e); }
        catch (KuraException | RuntimeException e) {
            throw new GwtKuraException(dispatched[0] ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        } catch (GwtKuraException e) {
            if (dispatched[0]) { throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN); }
            throw e;
        }
    }

    @Override
    public void deleteCloudServiceFromFactory(GwtXSRFToken xsrfToken, String factoryPid, String cloudServicePid)
            throws GwtKuraException {
        checkXSRFToken(xsrfToken);
        throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
    }

    @Override
    public GwtCloudStackConfiguration getCloudStackForEditing(String factoryPid, String cloudServicePid)
            throws GwtKuraException {
        requireCloudFactoryArguments(factoryPid, cloudServicePid);
        try {
            return withUniqueCloudConnectionFactory(factoryPid, factory -> {
                Map<String, ConfigurationRevisionService.ReadView> views = factory.readConfigurationForEditing(cloudServicePid);
                if (views == null || views.isEmpty() || views.size() > 512 || !views.containsKey(cloudServicePid)) {
                    throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
                }
                List<GwtConfigComponent> configurations = new ArrayList<>();
                Map<String, String> revisions = new HashMap<>();
                for (Map.Entry<String, ConfigurationRevisionService.ReadView> entry : views.entrySet()) {
                    GwtConfigComponent configuration = GwtComponentServiceInternal.createPairedGwtComponentConfiguration(entry.getValue());
                    if (!entry.getKey().equals(configuration.getComponentId())) {
                        throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
                    }
                    configurations.add(configuration); revisions.put(entry.getKey(), configuration.getConfigurationRevision());
                }
                GwtCloudStackConfiguration result = new GwtCloudStackConfiguration();
                result.setFactoryPid(factoryPid); result.setRootPid(cloudServicePid);
                result.setConfigurations(configurations); result.setRevisions(revisions);
                return result;
            });
        } catch (ConfigurationRevisionService.Rejected e) { throw cloudRejection(e); }
        catch (KuraException | RuntimeException e) { throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED); }
    }

    @Override
    public void deleteCloudServiceFromFactoryIfUnchanged(GwtXSRFToken token, String factoryPid,
            String cloudServicePid, Map<String, String> revisions) throws GwtKuraException {
        checkXSRFToken(token); requireCloudFactoryArguments(factoryPid, cloudServicePid);
        if (revisions == null || revisions.isEmpty() || revisions.size() > 512 || !revisions.containsKey(cloudServicePid)) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        }
        final Map<String, String> expected = new HashMap<>(revisions);
        for (String revision : expected.values()) {
            if (revision == null || !revision.matches("[0-9a-f]{64}")) {
                throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
            }
        }
        final boolean[] dispatched = { false };
        try {
            withUniqueCloudConnectionFactory(factoryPid, factory -> {
                dispatched[0] = true; factory.deleteConfigurationIfUnchanged(cloudServicePid, expected); return null;
            });
        } catch (ConfigurationRevisionService.Rejected e) { throw cloudRejection(e); }
        catch (KuraException | RuntimeException e) {
            throw new GwtKuraException(dispatched[0] ? GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN
                    : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
        }
    }

    private static GwtKuraException cloudRejection(ConfigurationRevisionService.Rejected error) {
        return new GwtKuraException(error.getReason() == ConfigurationRevisionService.Reason.CONFLICT
                ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                : error.getReason() == ConfigurationRevisionService.Reason.UNSUPPORTED
                        ? GwtKuraErrorCode.OPERATION_NOT_SUPPORTED : GwtKuraErrorCode.ILLEGAL_ARGUMENT);
    }

    private static void requireCloudFactoryArguments(String factoryPid, String pid) throws GwtKuraException {
        if (factoryPid == null || factoryPid.trim().isEmpty() || pid == null || pid.trim().isEmpty()) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_NULL_ARGUMENT);
        }
    }

    @Override
    public String findSuggestedCloudServicePid(String factoryPid) throws GwtKuraException {

        final AtomicReference<String> result = new AtomicReference<>();

        withAllCloudConnectionFactoryRefs((ref, ctx) -> {
            final CloudConnectionFactory cloudServiceFactory = wrap(ctx.getService(ref));
            try {
                if (!cloudServiceFactory.getFactoryPid().equals(factoryPid)) {
                    return;
                }
                Object propertyObject = ref.getProperty(KURA_UI_CSF_PID_DEFAULT);
                if (propertyObject != null) {
                    result.set((String) propertyObject);
                }
            } finally {
                ctx.ungetService(ref);
            }
        });

        return result.get();
    }

    @Override
    public String findCloudServicePidRegex(String factoryPid) throws GwtKuraException {

        final AtomicReference<String> result = new AtomicReference<>();

        withAllCloudConnectionFactoryRefs((ref, ctx) -> {
            final CloudConnectionFactory cloudServiceFactory = wrap(ctx.getService(ref));
            try {
                if (!cloudServiceFactory.getFactoryPid().equals(factoryPid)) {
                    return;
                }
                Object propertyObject = ref.getProperty(KURA_UI_CSF_PID_REGEX);
                ServiceLocator.getInstance().ungetService(ref);
                if (propertyObject != null) {
                    result.set((String) propertyObject);
                }
            } finally {
                ctx.ungetService(ref);
            }
        });

        return result.get();
    }

    @Override
    public void createPubSubInstance(GwtXSRFToken token, String pid, String factoryPid,
            String cloudConnectionPid, String name, String description) throws GwtKuraException {
        checkXSRFToken(token);
        throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
    }

    @Override
    public void createPubSubInstanceIfUnchanged(GwtXSRFToken token, String pid, String factoryPid,
            String cloudConnectionPid, String name, String description, String endpointRevision) throws GwtKuraException {
        checkXSRFToken(token); requireCloudFactoryArguments(factoryPid, cloudConnectionPid);
        if (endpointRevision == null || !endpointRevision.matches("[0-9a-f]{64}")) {
            throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        }
        if (!GwtServerUtil.providesService(cloudConnectionPid, CloudEndpoint.class)
                && !GwtServerUtil.providesService(cloudConnectionPid, CloudService.class)) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
        try {
            ConfigurationRevisionService.ReadView root = ServiceLocator.getInstance()
                    .getService(ConfigurationRevisionService.class).readRevisionView(cloudConnectionPid);
            if (!endpointRevision.equals(root.revision())) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT);
            }
            Object rootFactory = root.configuration().getConfigurationProperties().get(ConfigurationAdmin.SERVICE_FACTORYPID);
            if (!(rootFactory instanceof String)) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED);
            }
            requireIsPubSubFactory(factoryPid, (String) rootFactory);
        } catch (ConfigurationRevisionService.Rejected e) { throw cloudRejection(e); }
        catch (KuraException | RuntimeException e) { throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED); }
        Map<String, Object> properties = new HashMap<>();
        properties.put(CloudConnectionConstants.CLOUD_ENDPOINT_SERVICE_PID_PROP_NAME.value(), cloudConnectionPid);
        if (name != null) { properties.put(ConfigurationService.KURA_SERVICE_NAME, name); }
        if (description != null) { properties.put(ConfigurationService.KURA_SERVICE_DESC, description); }
        GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(factoryPid, pid, properties,
                Collections.singletonMap(cloudConnectionPid, endpointRevision));
    }

    @Override
    public void deletePubSubInstance(final GwtXSRFToken token, final String pid) throws GwtKuraException {
        checkXSRFToken(token);

        // A PID alone cannot authorize deletion of a displayed configuration.
        throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED);
    }

    @Override
    public void deletePubSubInstanceIfUnchanged(final GwtXSRFToken token, final String pid,
            final String revision) throws GwtKuraException {
        checkXSRFToken(token);
        requireIsPubSub(pid);
        GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged(pid, revision);
    }

    private static void requireIsPubSubFactory(String factoryPid, String rootFactory) throws GwtKuraException {
        boolean valid = ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class, runtime -> {
            List<ComponentDescriptionDTO> candidates = runtime.getComponentDescriptionDTOs().stream()
                    .filter(component -> component.properties != null && Objects.equals(factoryPid, GwtServerUtil.getFactoryPid(component))
                            && component.serviceInterfaces != null && Arrays.stream(component.serviceInterfaces)
                                    .anyMatch(type -> CLOUD_PUBLISHER.equals(type) || CLOUD_SUBSCRIBER.equals(type)))
                    .collect(Collectors.toList());
            return candidates.size() == 1 && rootFactory.equals(candidates.get(0).properties
                    .get(CloudConnectionConstants.CLOUD_CONNECTION_FACTORY_PID_PROP_NAME.value()));
        });
        if (!valid) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }

    private static boolean isPubSub(final String pid) {
        return GwtServerUtil.providesService(pid, CloudPublisher.class)
                || GwtServerUtil.providesService(pid, CloudSubscriber.class);
    }

    private static boolean isComponentManagedByFactory(final String pid) {
        final AtomicBoolean result = new AtomicBoolean(false);

        try {
            withAllCloudConnectionFactories(f -> {
                for (final String stackPid : f.getManagedCloudConnectionPids()) {
                    if (f.getStackComponentsPids(stackPid).contains(pid)) {
                        result.set(true);
                        return;
                    }
                }
            });
        } catch (final Exception e) {
            return false;
        }

        return result.get();
    }

    private static void requireIsPubSub(final String pid) throws GwtKuraException {
        if (!isPubSub(pid)) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
        }
    }

    static GwtCloudEntry pubSubToGwt(final ComponentDescriptionDTO component) {

        if (component == null || component.properties == null || component.serviceInterfaces == null
                || Arrays.stream(component.serviceInterfaces)
                .noneMatch(intf -> CLOUD_PUBLISHER.equals(intf) || CLOUD_SUBSCRIBER.equals(intf))) {
            return null;
        }

        final String ccsfFactoryPidPropName = CloudConnectionConstants.CLOUD_CONNECTION_FACTORY_PID_PROP_NAME.value();

        final Object ccsfFactoryPid = component.properties.get(ccsfFactoryPidPropName);
        final String factoryPid = GwtServerUtil.getFactoryPid(component);
        final Object defaultFactoryPid = component.properties.get(KURA_UI_CSF_PID_DEFAULT);
        final Object defaultFactoryPidRegex = component.properties.get(KURA_UI_CSF_PID_REGEX);

        if (factoryPid == null) {
            logger.warn(
                    "component {} defines a CloudPublisher or CloudSubscriber but does not specify the service.pid property, ignoring it",
                    component.name);
            return null;
        }

        if (!(ccsfFactoryPid instanceof String)) {
            logger.warn(
                    "component {} defines a CloudPublisher or CloudSubscriber but does not specify the {} property, ignoring it",
                    component.name, ccsfFactoryPidPropName);
            return null;
        }

        final GwtCloudEntry entry = new GwtCloudEntry();
        String name = factoryPid;
        String desc = name;
        try {
            ConfigurationService cs = ServiceLocator.getInstance().getService(ConfigurationService.class);
            ComponentConfiguration cc = cs.getDefaultComponentConfiguration(factoryPid);
            OCD ocd = cc.getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage());
            if (ocd == null) {
                return null;
            }
            name = ocd.getName();
            desc = ocd.getDescription();

        } catch (Exception e) {
        }
        entry.setName(name);
        entry.setComponentDescription(desc);
        entry.setPid(factoryPid);
        entry.setFactoryPid((String) ccsfFactoryPid);
        entry.setDefaultFactoryPid((String) defaultFactoryPid);
        entry.setDefaultFactoryPidRegex((String) defaultFactoryPidRegex);

        return entry;
    }

    private static List<GwtCloudEntry> getPubSubFactories() throws GwtKuraException {

        return ServiceLocator.applyToServiceOptionally(ServiceComponentRuntime.class, scr ->

        scr.getComponentDescriptionDTOs().stream().map(GwtCloudConnectionServiceImpl::pubSubToGwt)
                .filter(Objects::nonNull).collect(Collectors.toList()));
    }

    private static GwtCloudPubSubEntry pubSubRefToGwt(final ServiceReference<?> ref,
            final GwtCloudPubSubEntry.Type type) {
        final Object ccsPid = ref.getProperty(CloudConnectionConstants.CLOUD_ENDPOINT_SERVICE_PID_PROP_NAME.value());
        final Object factoryPid = ref.getProperty(ConfigurationAdmin.SERVICE_FACTORYPID);

        if (!(ccsPid instanceof String && factoryPid instanceof String)) {
            return null;
        }
        String factoryName = "";
        try {
            factoryName = ServiceLocator.applyToServiceOptionally(ConfigurationService.class, cs -> {
                ComponentConfiguration config = cs.getDefaultComponentConfiguration((String) factoryPid);
                return config.getLocalizedDefinition(LocaleContextHolder.getLocale().getLanguage()).getName();
            });
        } catch (GwtKuraException e) {
            factoryName = (String) factoryPid;
        }

        final String kuraServicePid = (String) ref.getProperty(ConfigurationService.KURA_SERVICE_PID);

        final GwtCloudPubSubEntry result = new GwtCloudPubSubEntry();

        result.setPid(kuraServicePid);
        result.setCloudConnectionPid((String) ccsPid);
        result.setFactoryPid((String) factoryPid);
        result.setFactoryName(factoryName);
        result.setName((String) ref.getProperty(ConfigurationService.KURA_SERVICE_NAME));
        result.setComponentDescription((String) ref.getProperty(ConfigurationService.KURA_SERVICE_DESC));
        result.setType(type);

        return result;
    }

    private static Set<GwtCloudPubSubEntry> getPublisherInstances() throws GwtKuraException {
        final BundleContext context = FrameworkUtil.getBundle(GwtCloudConnectionServiceImpl.class).getBundleContext();

        final Set<GwtCloudPubSubEntry> result = new HashSet<>();

        try {
            context.getServiceReferences(CloudPublisher.class, null).stream()
                    .map(ref -> pubSubRefToGwt(ref, GwtCloudPubSubEntry.Type.PUBLISHER)).filter(Objects::nonNull)
                    .forEach(result::add);

            return result;
        } catch (InvalidSyntaxException e) {
            throw new GwtKuraException("Unexpected error");
        }
    }

    private static Set<GwtCloudPubSubEntry> getSubscriberInstances() throws GwtKuraException {
        final BundleContext context = FrameworkUtil.getBundle(GwtCloudConnectionServiceImpl.class).getBundleContext();

        final Set<GwtCloudPubSubEntry> result = new HashSet<>();

        try {
            context.getServiceReferences(CloudSubscriber.class, null).stream()
                    .map(ref -> pubSubRefToGwt(ref, GwtCloudPubSubEntry.Type.SUBSCRIBER)).filter(Objects::nonNull)
                    .forEach(result::add);

            return result;
        } catch (InvalidSyntaxException e) {
            throw new GwtKuraException("Unexpected error");
        }
    }

    private static void withAllCloudConnectionFactoryRefs(final ServiceReferenceConsumer<Object> consumer)
            throws GwtKuraException {
        ServiceLocator.withAllServiceReferences(CLOUD_CONNECTION_FACTORY_FILTER, consumer);
    }

    @FunctionalInterface
    private interface CloudFactoryOperation<T> {
        T apply(CloudConnectionFactory factory) throws KuraException, GwtKuraException;
    }

    private static <T> T withUniqueCloudConnectionFactory(String factoryPid, CloudFactoryOperation<T> operation)
            throws KuraException, GwtKuraException {
        BundleContext context = FrameworkUtil.getBundle(GwtCloudConnectionServiceImpl.class).getBundleContext();
        List<ServiceReference<?>> held = new ArrayList<>();
        List<CloudConnectionFactory> candidates = new ArrayList<>();
        try {
            ServiceReference<?>[] references = context.getAllServiceReferences(null, CLOUD_CONNECTION_FACTORY_FILTER);
            if (references != null) {
                for (ServiceReference<?> reference : references) {
                    Object value = context.getService(reference);
                    if (value == null) { continue; }
                    boolean keep = false;
                    try {
                        CloudConnectionFactory factory = wrap(value);
                        if (factory != null && factoryPid.equals(factory.getFactoryPid())) {
                            candidates.add(factory); held.add(reference); keep = true;
                        }
                    } finally { if (!keep) { context.ungetService(reference); } }
                }
            }
            if (candidates.size() != 1) {
                throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED);
            }
            return operation.apply(candidates.get(0));
        } catch (InvalidSyntaxException e) {
            throw new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED);
        } finally { for (ServiceReference<?> reference : held) { context.ungetService(reference); } }
    }

    private static void withAllCloudConnectionFactories(final ServiceConsumer<CloudConnectionFactory> consumer)
            throws GwtKuraException {
        withAllServices(CLOUD_CONNECTION_FACTORY_FILTER, o -> consumer.consume(wrap(o)));
    }

    public static CloudConnectionFactory wrap(final Object o) {
        if (o instanceof CloudConnectionFactory) {
            return (CloudConnectionFactory) o;
        } else if (o instanceof CloudServiceFactory) {
            final CloudServiceFactory f = (CloudServiceFactory) o;

            return new CloudConnectionFactory() {

                @Override
                public Map<String, ConfigurationRevisionService.ReadView> readConfigurationForEditing(String pid) throws KuraException {
                    return f.readConfigurationForEditing(pid);
                }

                @Override
                public Set<String> createConfigurationIfAbsent(String pid, String name, String description) throws KuraException {
                    return f.createConfigurationIfAbsent(pid, name, description);
                }

                @Override
                public void deleteConfigurationIfUnchanged(String pid, Map<String, String> revisions) throws KuraException {
                    f.deleteConfigurationIfUnchanged(pid, revisions);
                }

                @Override
                public List<String> getStackComponentsPids(String pid) throws KuraException {
                    return f.getStackComponentsPids(pid);
                }

                @Override
                public Set<String> getManagedCloudConnectionPids() throws KuraException {
                    return f.getManagedCloudServicePids();
                }

                @Override
                public String getFactoryPid() {
                    return f.getFactoryPid();
                }

                @Override
                public void deleteConfiguration(String pid) throws KuraException {
                    f.deleteConfiguration(pid);
                }

                @Override
                public void createConfiguration(String pid, String name, String description) throws KuraException {
                    f.createConfiguration(pid, name, description);
                }

                @Override
                public String getFactoryName() {
                    return f.getFactoryName();
                }

                @Override
                public String getCloudName(String pid) {
                    return f.getCloudName(pid);
                }

                @Override
                public void createConfiguration(String pid) throws KuraException {
                    f.createConfiguration(pid);
                }
            };
        }
        return null;
    }

    @Override
    public GwtConfigComponent getPubSubConfiguration(GwtXSRFToken xsrfToken, String pid) throws GwtKuraException {
        checkXSRFToken(xsrfToken);

        requireIsPubSub(pid);

        return GwtComponentServiceInternal.findFilteredComponentConfiguration(pid).get(0);
    }

    @Override
    public void updateStackComponentConfiguration(GwtXSRFToken xsrfToken, GwtConfigComponent component)
            throws GwtKuraException {
        checkXSRFToken(xsrfToken);

        if (!(isPubSub(component.getComponentId()) || isComponentManagedByFactory(component.getComponentId()))) {
            throw new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR);
        }

        GwtComponentServiceInternal.updateComponentConfiguration(component);
    }

    @Override
    public void connectDataService(GwtXSRFToken xsrfToken, String connectionId) throws GwtKuraException {
        checkXSRFToken(xsrfToken);

        final HttpServletRequest request = getThreadLocalRequest();
        request.getSession(false);

        Collection<ServiceReference<CloudService>> cloudServiceReferences = ServiceLocator.getInstance()
                .getServiceReferences(CloudService.class, null);

        for (ServiceReference<CloudService> cloudServiceReference : cloudServiceReferences) {
            String cloudServicePid = (String) cloudServiceReference.getProperty(KURA_SERVICE_PID);
            if (cloudServicePid.endsWith(connectionId)) {
                String dataServiceRef = (String) cloudServiceReference
                        .getProperty(DATA_SERVICE_REFERENCE_NAME + ComponentConstants.REFERENCE_TARGET_SUFFIX);
                Collection<ServiceReference<DataService>> dataServiceReferences = ServiceLocator.getInstance()
                        .getServiceReferences(DataService.class, dataServiceRef);

                for (ServiceReference<DataService> dataServiceReference : dataServiceReferences) {
                    DataService dataService = ServiceLocator.getInstance().getService(dataServiceReference);
                    if (dataService != null) {
                        GwtKuraException gwtKuraException = null;
                        int counter = 10;
                        try {
                            dataService.connect();
                            while (!dataService.isConnected() && counter > 0) {
                                Thread.sleep(1000);
                                counter--;
                            }
                        } catch (KuraConnectException e) {
                            logger.warn("Error connecting", e);
                            gwtKuraException = new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE, e,
                                    "Error connecting. Please review your configuration.");
                        } catch (InterruptedException e) {
                            logger.warn("Interrupt Exception");
                            gwtKuraException = new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR, e,
                                    "Interrupt Exception");
                        } catch (IllegalStateException e) {
                            logger.warn("Illegal client state", e);
                            gwtKuraException = new GwtKuraException(GwtKuraErrorCode.INTERNAL_ERROR, e,
                                    "Illegal client state");
                        }

                        if (gwtKuraException != null) {
                            throw gwtKuraException;
                        }
                    }
                    ServiceLocator.getInstance().ungetService(dataServiceReference);
                }
            }
            ServiceLocator.getInstance().ungetService(cloudServiceReference);
        }

        Collection<ServiceReference<CloudConnectionManager>> cloudConnectionManagerReferences = ServiceLocator
                .getInstance().getServiceReferences(CloudConnectionManager.class, null);

        for (ServiceReference<CloudConnectionManager> cloudConnectionManagerReference : cloudConnectionManagerReferences) {
            String cloudConnectionManagerPid = (String) cloudConnectionManagerReference.getProperty(KURA_SERVICE_PID);
            if (cloudConnectionManagerPid.endsWith(connectionId)) {
                CloudConnectionManager cloudConnectionManager = ServiceLocator.getInstance()
                        .getService(cloudConnectionManagerReference);
                try {
                    cloudConnectionManager.connect();
                } catch (KuraException e) {
                    logger.warn("Error connecting");
                    throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE, e,
                            "Error connecting. Please review your configuration.");
                }
            }
            ServiceLocator.getInstance().ungetService(cloudConnectionManagerReference);
        }
    }

    @Override
    public void disconnectDataService(GwtXSRFToken xsrfToken, String connectionId) throws GwtKuraException {
        checkXSRFToken(xsrfToken);

        Collection<ServiceReference<CloudService>> cloudServiceReferences = ServiceLocator.getInstance()
                .getServiceReferences(CloudService.class, null);

        for (ServiceReference<CloudService> cloudServiceReference : cloudServiceReferences) {
            String cloudServicePid = (String) cloudServiceReference.getProperty(KURA_SERVICE_PID);
            if (cloudServicePid.endsWith(connectionId)) {
                String dataServiceRef = (String) cloudServiceReference
                        .getProperty(DATA_SERVICE_REFERENCE_NAME + ComponentConstants.REFERENCE_TARGET_SUFFIX);
                Collection<ServiceReference<DataService>> dataServiceReferences = ServiceLocator.getInstance()
                        .getServiceReferences(DataService.class, dataServiceRef);

                for (ServiceReference<DataService> dataServiceReference : dataServiceReferences) {
                    DataService dataService = ServiceLocator.getInstance().getService(dataServiceReference);
                    if (dataService != null) {
                        dataService.disconnect(10);
                    }
                    ServiceLocator.getInstance().ungetService(dataServiceReference);
                }
            }
            ServiceLocator.getInstance().ungetService(cloudServiceReference);
        }

        Collection<ServiceReference<CloudConnectionManager>> cloudConnectionManagerReferences = ServiceLocator
                .getInstance().getServiceReferences(CloudConnectionManager.class, null);

        for (ServiceReference<CloudConnectionManager> cloudConnectionManagerReference : cloudConnectionManagerReferences) {
            String cloudConnectionManagerPid = (String) cloudConnectionManagerReference.getProperty(KURA_SERVICE_PID);
            if (cloudConnectionManagerPid.endsWith(connectionId)) {
                CloudConnectionManager cloudConnectionManager = ServiceLocator.getInstance()
                        .getService(cloudConnectionManagerReference);
                try {
                    cloudConnectionManager.disconnect();
                } catch (KuraException e) {
                    logger.warn("Error disconnecting");
                    throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE, e,
                            "Error disconnecting. Please review your configuration.");
                }
            }
            ServiceLocator.getInstance().ungetService(cloudConnectionManagerReference);
        }
    }

    @Override
    public boolean isConnected(GwtXSRFToken xsrfToken, String connectionId) throws GwtKuraException {
        checkXSRFToken(xsrfToken);
        boolean isConnected = false;

        Collection<ServiceReference<CloudService>> cloudServiceReferences = ServiceLocator.getInstance()
                .getServiceReferences(CloudService.class, null);

        for (ServiceReference<CloudService> cloudServiceReference : cloudServiceReferences) {
            String cloudServicePid = (String) cloudServiceReference.getProperty(KURA_SERVICE_PID);
            if (cloudServicePid.endsWith(connectionId)) {
                String dataServiceRef = (String) cloudServiceReference
                        .getProperty(DATA_SERVICE_REFERENCE_NAME + ComponentConstants.REFERENCE_TARGET_SUFFIX);
                Collection<ServiceReference<DataService>> dataServiceReferences = ServiceLocator.getInstance()
                        .getServiceReferences(DataService.class, dataServiceRef);

                for (ServiceReference<DataService> dataServiceReference : dataServiceReferences) {
                    DataService dataService = ServiceLocator.getInstance().getService(dataServiceReference);
                    if (dataService != null) {
                        isConnected = dataService.isConnected();
                    }
                    ServiceLocator.getInstance().ungetService(dataServiceReference);
                }
            }
            ServiceLocator.getInstance().ungetService(cloudServiceReference);
        }

        Collection<ServiceReference<CloudConnectionManager>> cloudConnectionManagerReferences = ServiceLocator
                .getInstance().getServiceReferences(CloudConnectionManager.class, null);

        for (ServiceReference<CloudConnectionManager> cloudConnectionManagerReference : cloudConnectionManagerReferences) {
            String cloudConnectionManagerPid = (String) cloudConnectionManagerReference.getProperty(KURA_SERVICE_PID);
            if (cloudConnectionManagerPid.endsWith(connectionId)) {
                CloudConnectionManager cloudConnectionManager = ServiceLocator.getInstance()
                        .getService(cloudConnectionManagerReference);

                isConnected = cloudConnectionManager.isConnected();
            }
            ServiceLocator.getInstance().ungetService(cloudConnectionManagerReference);
        }

        return isConnected;
    }
}
