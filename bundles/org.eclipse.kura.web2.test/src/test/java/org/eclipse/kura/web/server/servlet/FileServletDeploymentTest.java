/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.eclipse.kura.deployment.agent.DeploymentAgentService;
import org.eclipse.kura.web.shared.model.GwtSupportedFeatures;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.EventHandler;

import jakarta.servlet.ServletException;

class FileServletDeploymentTest {

    @Test
    void packageInstallStartErrorReleasesTrackerAndExposesOnlyPublicMessage() throws Exception {
        BundleContext context = mock(BundleContext.class);
        Bundle bundle = mock(Bundle.class);
        when(bundle.getBundleContext()).thenReturn(context);
        @SuppressWarnings("unchecked")
        ServiceRegistration<EventHandler> registration = mock(ServiceRegistration.class);
        when(context.registerService(eq(EventHandler.class), any(EventHandler.class), any())).thenReturn(registration);
        DeploymentAgentService deployment = mock(DeploymentAgentService.class);
        String packageUrl = "https://example.invalid/package.dp?ticket=fixture-marker";
        doThrow(new IOException("Download diagnosis for " + packageUrl)).when(deployment)
                .installDeploymentPackageAsync(packageUrl);

        FileServlet servlet;
        try (MockedStatic<FrameworkUtil> framework = mockStatic(FrameworkUtil.class)) {
            framework.when(() -> FrameworkUtil.getBundle(FileServlet.class)).thenReturn(bundle);
            servlet = new FileServlet(mock(GwtSupportedFeatures.class));
        }
        Method install = FileServlet.class.getDeclaredMethod("installPackage", DeploymentAgentService.class,
                String.class);
        install.setAccessible(true);

        InvocationTargetException invocation = assertThrows(InvocationTargetException.class,
                () -> install.invoke(servlet, deployment, packageUrl));
        ServletException error = assertInstanceOf(ServletException.class, invocation.getCause());
        assertEquals("Error installing deployment package", error.getMessage());
        assertNull(error.getCause());
        verify(deployment).installDeploymentPackageAsync(packageUrl);
        verify(registration).unregister();
    }
}
