/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

class ConsoleLandingTest {
    private static final String LEGACY = "/admin/console";

    @Test void preferEmbeddedOnlyForHttpsAndACompleteDualRegistration() throws Exception {
        var context = mock(BundleContext.class);
        assertEquals(LEGACY, ConsoleLanding.location(context, LEGACY, true));
        when(context.getAllServiceReferences(anyString(), anyString()))
                .thenReturn(new ServiceReference<?>[] { mock(ServiceReference.class) });
        assertEquals("/console/", ConsoleLanding.location(context, LEGACY, true));
        assertEquals("/custom/", ConsoleLanding.location(context, "/custom/", true));
        assertEquals(LEGACY, ConsoleLanding.location(context, LEGACY, false));
        when(context.getProperty("kura.console.entry")).thenReturn("web2");
        assertEquals(LEGACY, ConsoleLanding.location(context, LEGACY, true));
    }
    @Test void stoppingSharedResourceOrStaticBundleRestoresOldLandingWithoutRestart() throws Exception {
        var context = mock(BundleContext.class);
        var ready = new ServiceReference<?>[] { mock(ServiceReference.class) };
        when(context.getAllServiceReferences(anyString(), anyString())).thenReturn(ready);
        when(context.getAllServiceReferences(eq("org.eclipse.kura.management.local.internal.Features"), anyString()))
                .thenReturn(null);
        assertEquals(LEGACY, ConsoleLanding.location(context, "/console/", true));
        verify(context, never()).getService(any());
    }
}
