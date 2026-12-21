/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.react;

import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.ServiceRegistration;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

class StandaloneLandingTest {
    @Test
    void staleWeb2PreferenceDoesNotDisableReactBookmarksAfterUpgrade() {
        var component = new StandaloneLanding();
        var context = mock(BundleContext.class);
        when(context.getProperty("kura.console.entry")).thenReturn("web2");
        when(context.getBundles()).thenReturn(new Bundle[0]);
        component.activate(context);
        verify(context).registerService(eq(Servlet.class), any(StandaloneLanding.Redirect.class), any());
        component.deactivate();
    }

    @Test
    @SuppressWarnings("unchecked")
    void web2OwnsRedirectsEvenWhenItIsRestarting() {
        var component = new StandaloneLanding();
        var context = mock(BundleContext.class);
        var service = (ServiceRegistration<Servlet>) mock(ServiceRegistration.class);
        when(context.registerService(eq(Servlet.class), any(Servlet.class), any())).thenReturn(service);
        var web2 = mock(Bundle.class);
        when(web2.getSymbolicName()).thenReturn("org.eclipse.kura.web2");
        when(web2.getState()).thenReturn(Bundle.RESOLVED);
        when(context.getBundles()).thenReturn(new Bundle[] { web2 });
        component.activate(context);
        verify(context, never()).registerService(eq(Servlet.class), any(Servlet.class), any());
        when(context.getBundles()).thenReturn(new Bundle[0]);
        component.bundleChanged(new BundleEvent(BundleEvent.UNINSTALLED, web2));
        component.bundleChanged(new BundleEvent(BundleEvent.UNINSTALLED, web2));
        verify(context).registerService(eq(Servlet.class), any(Servlet.class), any());
        when(context.getBundles()).thenReturn(new Bundle[] { web2 });
        component.bundleChanged(new BundleEvent(BundleEvent.INSTALLED, web2));
        component.deactivate();
        verify(service).unregister();
        verify(context).removeBundleListener(component);
    }

    @Test
    void onlySecureBookmarksRedirectToTheFixedEntry() throws Exception {
        for (String path : List.of("/", "/admin/auth", "/admin/console", "/admin/rpc", "/console/", "/services/")) {
            var servlet = new StandaloneLanding.Redirect();
            var request = mock(HttpServletRequest.class);
            var response = mock(HttpServletResponse.class);
            when(request.getRequestURI()).thenReturn(path);
            servlet.doGet(request, response);
            verify(response).sendError(404);
            verify(response, never()).setHeader(eq("Location"), any());
            clearInvocations(response);
            when(request.isSecure()).thenReturn(true);
            servlet.doGet(request, response);
            if (List.of("/", "/admin/auth", "/admin/console").contains(path)) {
                verify(response).setHeader("Location", "/console/#/");
                verify(response).setHeader("Cache-Control", "no-store");
                verify(response).setStatus(302);
            } else {
                verify(response).sendError(404);
                verify(response, never()).setHeader(eq("Location"), any());
            }
        }
    }
}
