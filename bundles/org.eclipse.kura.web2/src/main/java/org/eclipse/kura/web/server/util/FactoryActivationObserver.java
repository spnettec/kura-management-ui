/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.web.server.util;

import java.util.concurrent.TimeUnit;

import org.eclipse.kura.configuration.ConfigurationService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentConfigurationDTO;

/** Observes factory service readiness without obtaining or activating the target service. */
final class FactoryActivationObserver {
    private FactoryActivationObserver() {
    }

    static boolean await(BundleContext context, ServiceComponentRuntime runtime, String pid, long timeoutMillis)
            throws InterruptedException, InvalidSyntaxException {
        if (timeoutMillis <= 0) { throw new IllegalArgumentException("positive observation timeout required"); }
        long started = System.nanoTime();
        long budget = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        String filter = GwtServerUtil.configurationPidFilter(pid);
        while (true) {
            ServiceReference<?>[] references = context.getAllServiceReferences(null, filter);
            if (references != null) {
                for (ServiceReference<?> reference : references) {
                    if (!pid.equals(reference.getProperty(ConfigurationService.KURA_SERVICE_PID))) { continue; }
                    Object componentId = reference.getProperty("component.id");
                    // Non-DS services expose registration only; this is not a business health check.
                    if (componentId == null) { return true; }
                    Object serviceId = reference.getProperty(Constants.SERVICE_ID);
                    if (!(componentId instanceof Long) || !(serviceId instanceof Long)) { continue; }
                    for (var description : runtime.getComponentDescriptionDTOs()) {
                        for (var component : runtime.getComponentConfigurationDTOs(description)) {
                            if (component.id == (Long) componentId && component.properties != null
                                    && pid.equals(component.properties.get(ConfigurationService.KURA_SERVICE_PID))) {
                                // Bind current SCR metadata to this precise registry instance.
                                if (component.service == null || component.service.id != (Long) serviceId
                                        || component.description == null) { continue; }
                                if (component.state == ComponentConfigurationDTO.ACTIVE) { return true; }
                                if (component.state == ComponentConfigurationDTO.FAILED_ACTIVATION) { return false; }
                                // DS deliberately registers a satisfied delayed service before
                                // instantiating it. Creating a configuration must preserve that lifecycle.
                                var currentDescription = component.description;
                                if (component.state == ComponentConfigurationDTO.SATISFIED
                                        && !currentDescription.immediate && currentDescription.factory == null
                                        && currentDescription.serviceInterfaces != null
                                        && currentDescription.serviceInterfaces.length > 0) { return true; }
                            }
                        }
                    }
                }
            }
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) { return false; }
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
        }
    }
}
