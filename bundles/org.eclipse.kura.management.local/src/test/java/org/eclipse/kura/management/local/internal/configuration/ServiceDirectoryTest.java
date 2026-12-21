// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.OCD;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.runtime.ServiceComponentRuntime;

class ServiceDirectoryTest {
    private static final String CONFIG = "org.eclipse.kura.configuration.ConfigurableComponent";
    private static final String DRIVER = "org.eclipse.kura.driver.Driver";
    private static final String FACTORY = "com.example.Logger";
    private final ComponentLifecycle resource = new ComponentLifecycle();

    private ServiceReference<?> registered(String pid, String factory, String... classes) {
        var ref = mock(ServiceReference.class);
        when(ref.getProperty("kura.service.pid")).thenReturn(pid);
        when(ref.getProperty("service.factoryPid")).thenReturn(factory);
        when(ref.getProperty("objectClass")).thenReturn(classes);
        return ref;
    }

    private FactoryCatalog catalog() throws Exception {
        resource.configuration = mock(ConfigurationService.class);
        resource.runtime = mock(ServiceComponentRuntime.class);
        resource.context = mock(BundleContext.class);
        var first = registered("a", FACTORY, CONFIG);
        when(first.getProperty("kura.service.name")).thenReturn("Line 1");
        var hidden = registered("private", FACTORY, CONFIG);
        when(hidden.getProperty("kura.ui.service.hide")).thenReturn(true);
        var asset = registered("asset", ChangePlan.ASSET, CONFIG);
        when(asset.getProperty("driver.pid")).thenReturn("driver");
        var refs = new ServiceReference<?>[] { first, registered("b", FACTORY, CONFIG), hidden, asset,
                registered("driver", "sim", CONFIG, DRIVER), registered("clock", null, CONFIG),
                registered("lost", null, CONFIG), registered("wire", null, CONFIG,"org.eclipse.kura.wire.WireEmitter"),
                registered("x.SslManagerService", null, CONFIG), registered("unrelated", null, "example.Other") };
        when(resource.context.getAllServiceReferences(null, "(kura.service.pid=*)")).thenReturn(refs);
        when(resource.configuration.getConfigurableComponentPids()).thenReturn(Set.of("a","b","private","asset",
                "driver","clock","wire","x.SslManagerService","unrelated"));
        when(resource.configuration.getFactoryComponentPids()).thenReturn(Set.of(FACTORY, "sim", ChangePlan.ASSET));
        return new FactoryCatalog(resource, true);
    }

    @Test void readsOnlyVisibleServiceMetadataAndKeepsUserAliases() throws Exception {
        var types = catalog();
        var config = mock(ComponentConfiguration.class);
        var definition = mock(OCD.class);
        when(resource.configuration.getDefaultComponentConfiguration(FACTORY)).thenReturn(config);
        when(config.getLocalizedDefinition("zh")).thenReturn(definition);
        when(definition.getName()).thenReturn("日志");
        when(definition.getDescription()).thenReturn("写入文件");
        var directory = new ServiceDirectory(resource.configuration, "zh");
        assertEquals(List.of(new ServiceDirectory.Service("a","Line 1",FACTORY,true),
                new ServiceDirectory.Service("b","日志",FACTORY,true),
                new ServiceDirectory.Service("clock","clock",null,false)), directory.items(types));
        var choices = types.choices(true);
        assertEquals(Set.of(FACTORY),choices.keySet());
        assertEquals(Map.of(FACTORY,new ServiceDirectory.Label("日志","写入文件")),directory.factoryLabels(choices));
        assertEquals(Map.of("a",FACTORY,"b",FACTORY),types.describe(choices,true).get("instances"));
        assertEquals(Set.of(),types.describe(choices,true).get("drivers"));
        assertEquals(Set.of("driver"),types.describe(types.choices(false),false).get("drivers"));
        verify(resource.configuration,times(1)).getDefaultComponentConfiguration(FACTORY);
        verify(resource.configuration,never()).getDefaultComponentConfiguration("sim");
        verify(resource.configuration,never()).getDefaultComponentConfiguration(ChangePlan.ASSET);
        verify(resource.configuration,never()).getComponentConfiguration(anyString());
    }

    @Test void uninstalledOrMissingResourcesFallBackToTheRegisteredPid() throws Exception {
        var types = catalog();
        var config = mock(ComponentConfiguration.class);
        var definition = mock(OCD.class);
        when(resource.configuration.getDefaultComponentConfiguration(FACTORY)).thenReturn(config);
        when(config.getLocalizedDefinition("en")).thenReturn(definition);
        when(definition.getName()).thenReturn("%notTranslated");
        when(definition.getDescription()).thenReturn("%missingHelp");
        when(resource.configuration.getDefaultComponentConfiguration("clock")).thenThrow(new IllegalStateException());
        var directory = new ServiceDirectory(resource.configuration, "en");
        assertEquals(List.of("Line 1",FACTORY,"clock"),
                directory.items(types).stream().map(ServiceDirectory.Service::name).toList());
        assertNull(directory.factoryLabels(types.choices(true)).get(FACTORY).description());
    }

    @Test void permissionsFollowTheLiveServiceAndItsFactory() throws Exception {
        var types = catalog();
        assertTrue(types.editableService("a", FACTORY));
        assertTrue(types.editableService("clock", ""));
        assertFalse(types.editableService("a", ""));
        assertFalse(types.editableService("clock", FACTORY));
        assertFalse(types.editableService("private", FACTORY));
        assertFalse(types.editableService("asset", ChangePlan.ASSET));
        assertFalse(types.editableService("driver", "sim"));
        assertFalse(types.editableService("wire", ""));
        assertFalse(types.editableService("x.SslManagerService", ""));
        assertFalse(types.editableService("unrelated", ""));
    }
}
