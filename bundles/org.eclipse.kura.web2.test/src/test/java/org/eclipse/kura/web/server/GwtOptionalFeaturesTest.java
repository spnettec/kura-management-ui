/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.kura.driver.descriptor.DriverDescriptorService;
import org.eclipse.kura.web.server.util.GwtFeatureUtil;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.wire.graph.WireComponentDefinitionService;
import org.eclipse.kura.wire.graph.WireGraphService;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.namespace.PackageNamespace;
import org.osgi.framework.wiring.BundleWiring;

class GwtOptionalFeaturesTest {

    private static final class DriverServlet extends GwtDriverAndAssetServiceImpl {

        private boolean denyXsrf;

        @Override
        public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            if (denyXsrf) {
                throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void sessionFeatureDiscoveryReadsCurrentProvidersAndKeepsXsrfPrecedence() throws Exception {
        var context = mock(BundleContext.class);
        var bundle = mock(Bundle.class);
        var wiring = mock(BundleWiring.class);
        when(bundle.getBundleContext()).thenReturn(context);
        when(context.getBundle()).thenReturn(bundle);
        when(bundle.adapt(BundleWiring.class)).thenReturn(wiring);
        when(wiring.getRequiredWires(PackageNamespace.PACKAGE_NAMESPACE)).thenReturn(List.of());

        var token = new GwtXSRFToken();
        var device = spy(new GwtDeviceServiceImpl());
        doNothing().when(device).checkXSRFToken(token);
        var drivers = new DriverServlet();

        try (var framework = mockStatic(FrameworkUtil.class)) {
            framework.when(() -> FrameworkUtil.getBundle(GwtFeatureUtil.class)).thenReturn(bundle);

            assertFalse(device.getSupportedFeatures(token).areDriverServicesAvailable());
            assertFalse(device.getSupportedFeatures(token).areWiresServicesAvailable());
            assertEquals(GwtKuraErrorCode.SERVICE_NOT_ENABLED, assertThrows(GwtKuraException.class,
                    () -> drivers.getDriverAndAssetInfo(token)).getCode());

            when(context.getServiceReference(DriverDescriptorService.class)).thenReturn(mock(ServiceReference.class));
            when(context.getServiceReference(WireComponentDefinitionService.class))
                    .thenReturn(mock(ServiceReference.class));
            assertTrue(device.getSupportedFeatures(token).areDriverServicesAvailable());
            assertFalse(device.getSupportedFeatures(token).areWiresServicesAvailable());

            when(context.getServiceReference(WireGraphService.class)).thenReturn(mock(ServiceReference.class));
            assertTrue(device.getSupportedFeatures(token).areWiresServicesAvailable());

            when(context.getServiceReference(DriverDescriptorService.class)).thenReturn(null);
            when(context.getServiceReference(WireComponentDefinitionService.class)).thenReturn(null);
            assertFalse(device.getSupportedFeatures(token).areDriverServicesAvailable());
            assertFalse(device.getSupportedFeatures(token).areWiresServicesAvailable());

            drivers.denyXsrf = true;
            assertEquals(GwtKuraErrorCode.ILLEGAL_ACCESS, assertThrows(GwtKuraException.class,
                    () -> drivers.getDriverAndAssetInfo(token)).getCode());
        }
    }
}
