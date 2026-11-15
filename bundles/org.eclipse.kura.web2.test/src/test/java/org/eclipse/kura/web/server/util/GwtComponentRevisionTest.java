package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

class GwtComponentRevisionTest {
    @Test void aMissingDisplayedBaselineCannotFallBackToTheLegacyWriter() throws Exception {
        try (var framework = mockStatic(FrameworkUtil.class)) {
            var bundle = mock(Bundle.class);
            when(bundle.getBundleContext()).thenReturn(mock(BundleContext.class));
            framework.when(() -> FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            var current = mock(ComponentConfiguration.class);
            when(current.getConfigurationProperties()).thenReturn(Map.of("name", "remote-value"));
            var cs = mock(ConfigurationService.class);
            when(cs.getComponentConfiguration("fixture.edit")).thenReturn(current);
            var locator = mock(ServiceLocator.class);
            when(locator.getService(ConfigurationService.class)).thenReturn(cs);
            var field = new GwtConfigParameter(); field.setId("name"); field.setType(GwtConfigParameterType.STRING);
            field.setValue("stale-page-value");
            var submitted = new GwtConfigComponent(); submitted.setComponentId("fixture.edit");
            submitted.setParameters(List.of(field));
            try (var statics = mockStatic(ServiceLocator.class)) {
                statics.when(ServiceLocator::getInstance).thenReturn(locator);
                assertThrows(GwtKuraException.class,
                        () -> GwtComponentServiceInternal.updateComponentConfiguration(submitted));
                verify(cs, never()).updateConfiguration(anyString(), anyMap());
                verify(cs, never()).updateConfigurations(anyList());
            }
        }
    }
}
