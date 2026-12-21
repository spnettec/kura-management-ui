/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

class ServiceLocatorRestartTest {
    @Test void sameClassLoaderUsesTheCurrentBundleContextAfterRestart() {
        var bundle = mock(Bundle.class);
        var first = mock(BundleContext.class);
        var next = mock(BundleContext.class);
        try (var framework = mockStatic(FrameworkUtil.class)) {
            framework.when(() -> FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            when(bundle.getBundleContext()).thenReturn(first);
            var locator = ServiceLocator.getInstance();
            assertFalse(locator.getServiceOptional(Runnable.class).isPresent());
            when(bundle.getBundleContext()).thenReturn(next);
            assertFalse(locator.getServiceOptional(Runnable.class).isPresent());
            verify(first, times(1)).getServiceReference(Runnable.class);
            verify(next, times(1)).getServiceReference(Runnable.class);
        }
    }
}
