/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.react;

import java.io.IOException;
import java.util.Arrays;
import java.util.Hashtable;
import java.util.Set;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.BundleListener;
import org.osgi.framework.ServiceRegistration;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A React-only installation has no Web2 landing page. Keep the existing
 * redirect owner and the site's custom appRoot whenever Web2 is installed,
 * even while Web2 is restarting. Never register an RPC or catch-all route.
 */
public final class StandaloneLanding implements BundleListener {
    private static final String WEB2 = "org.eclipse.kura.web2";
    private BundleContext context;
    private ServiceRegistration<Servlet> landing;

    synchronized void activate(BundleContext context) {
        this.context = context;
        context.addBundleListener(this);
        update();
    }

    @Override
    public synchronized void bundleChanged(BundleEvent event) {
        if (WEB2.equals(event.getBundle().getSymbolicName())) {
            update();
        }
    }

    private void update() {
        if (context == null) { return; }
        // An old entry preference can survive a dual -> React upgrade. Only
        // Web2 itself can honour it, and only when that bundle is installed.
        if (Arrays.stream(context.getBundles()).anyMatch(b ->
                    WEB2.equals(b.getSymbolicName()) && b.getState() != Bundle.UNINSTALLED)) {
            remove();
        } else if (landing == null) {
            var properties = new Hashtable<String, Object>();
            properties.put("osgi.http.whiteboard.servlet.name", "kuraPureConsoleLanding");
            properties.put("osgi.http.whiteboard.servlet.pattern", new String[] { "", "/admin/auth", "/admin/console" });
            properties.put("service.ranking", Integer.MIN_VALUE);
            landing = context.registerService(Servlet.class, new Redirect(), properties);
        }
    }

    synchronized void deactivate() {
        context.removeBundleListener(this);
        context = null;
        remove();
    }

    private void remove() {
        if (landing != null) {
            landing.unregister();
            landing = null;
        }
    }

    static final class Redirect extends HttpServlet {
        private static final long serialVersionUID = 1L;
        private static final Set<String> PATHS = Set.of("/", "/admin/auth", "/admin/console");

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            response.setHeader("Cache-Control", "no-store");
            if (!request.isSecure() || !PATHS.contains(request.getRequestURI())) {
                response.sendError(404);
                return;
            }
            // Old query parameters, tokens, and fragments are not login credentials.
            response.setHeader("Location", "/console/#/");
            response.setStatus(HttpServletResponse.SC_FOUND);
        }
    }
}
