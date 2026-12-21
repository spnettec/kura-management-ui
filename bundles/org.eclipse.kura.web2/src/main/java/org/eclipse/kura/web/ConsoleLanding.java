/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web;

import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;

/** Web2 remains the single owner of the historical "/" redirect in a dual installation. */
final class ConsoleLanding {
    private static final String CLASSIC = "/admin/console";
    private static final String EMBEDDED = "/console/";
    private ConsoleLanding() {}

    static String location(BundleContext context, String configured, boolean secure) {
        // An existing custom application, including a site's own landing page, wins.
        if (!CLASSIC.equals(configured) && !EMBEDDED.equals(configured) && !"/console".equals(configured)) {
            return configured;
        }
        if (!secure || context == null) { return CLASSIC; }
        try {
            if ("web2".equalsIgnoreCase(context.getProperty("kura.console.entry"))) { return CLASSIC; }
            // Look up registrations on each root request, without obtaining or starting any service.
            // Old authentication URLs and post-login navigation stay bound to Web2.
            if (available(context, "jakarta.servlet.Servlet", "(osgi.http.whiteboard.servlet.name=yofcEmbeddedConsole)")
                    && available(context, "org.osgi.service.servlet.context.ServletContextHelper",
                            "(&(osgi.http.whiteboard.context.name=yofc.console)(osgi.http.whiteboard.context.path=/console))")
                    && available(context, "org.eclipse.kura.management.local.internal.Features", "(osgi.jakartars.resource=true)")
                    && available(context, "org.eclipse.kura.internal.rest.auth.SessionRestService", "(osgi.jakartars.resource=true)")) {
                return EMBEDDED;
            }
        } catch (InvalidSyntaxException | IllegalStateException | SecurityException unavailable) {
            // A stopping framework or restricted registry must leave existing bookmarks usable.
        }
        return CLASSIC;
    }

    private static boolean available(BundleContext context, String type, String filter) throws InvalidSyntaxException {
        var references = context.getAllServiceReferences(type, filter);
        return references != null && references.length > 0;
    }
}
