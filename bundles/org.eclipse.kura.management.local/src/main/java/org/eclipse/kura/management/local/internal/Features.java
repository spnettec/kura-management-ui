/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.identity.IdentityService;
import org.osgi.framework.BundleContext;

/** Availability hints only. Nothing here grants a permission, starts a bundle or obtains its service. */
@Path("/local/v1/features")
@Produces(MediaType.APPLICATION_JSON)
public final class Features {
    private static final String CORE = "org.eclipse.kura.internal.rest.";
    private static final String LOCAL = "org.eclipse.kura.management.local.internal.";
    private static final String NETWORK_PROVIDER = "org.eclipse.kura.net.transaction.NetworkTransactionService";
    private BundleContext context;
    IdentityService identities;

    void activate(BundleContext context) {
        this.context = context;
    }

    private record Feature(String id, String role, String service) {}

    private static final Feature[] FEATURES = {
        new Feature("events", "kura.admin", LOCAL + "operations.EventsResource"),
        new Feature("device", "system", "org.eclipse.kura.rest.system.SystemRestService"),
        new Feature("inventory", "inventory", CORE + "inventory.InventoryRestService"),
        new Feature("configuration", "configuration", LOCAL + "configuration.ComponentResource"),
        new Feature("icons", "configuration", LOCAL + "operations.IconResource"),
        new Feature("components", "kura.admin", LOCAL + "configuration.ComponentLifecycle"),
        new Feature("points", "kura.admin", LOCAL + "configuration.PointResource"),
        new Feature("exchange", "kura.admin", LOCAL + "configuration.ExchangeResource"),
        new Feature("snapshotFiles", "kura.admin", LOCAL + "configuration.SnapshotFiles"),
        new Feature("snapshots", "configuration", LOCAL + "configuration.SnapshotResource"),
        new Feature("wires", "wires.admin", LOCAL + "wires.WireWorkspace"),
        new Feature("users", "identity", CORE + "identity.provider.IdentityRestServiceV2"),
        new Feature("stores", "kura.admin", LOCAL + "configuration.StoreResource"),
        new Feature("certificates", "keystores", CORE + "keystore.provider.KeystoreRestServiceV2"),
        new Feature("ssl", "kura.admin", LOCAL + "configuration.SslResource"),
        new Feature("scripts", "kura.admin", LOCAL + "maintenance.ScriptResource"),
        new Feature("keys", "kura.admin", LOCAL + "key.KeyResource"),
        new Feature("cloudSettings", "kura.admin", LOCAL + "configuration.CloudResource"),
        new Feature("cloud", "cloudconnection", CORE + "cloudconnection.provider.CloudConnectionRestService"),
        new Feature("deployment", "deploy", CORE + "deployment.agent.DeploymentRestService"),
        new Feature("firewall", "kura.admin", LOCAL + "firewall.FirewallResource"),
        new Feature("network", "network.configuration", CORE + "network.configuration.NetworkTransactionRestService"),
        new Feature("interfaces", "network.status", "org.eclipse.kura.internal.network.status.provider.NetworkStatusRestServiceImpl")
    };

    // Once per authenticated session or on explicit refresh. A user who only has a
    // session can still change their password. The registry itself is never exposed.
    @GET
    public Response features(@Context HttpServletRequest request, @Context SecurityContext security) {
        try {
            String user = principal(request, security);
            Set<String> resources = new HashSet<>();
            var services = this.context.getAllServiceReferences(null, "(osgi.jakartars.resource=true)");
            if (services != null) {
                for (var reference : services) {
                    if (reference.getProperty("component.name") instanceof String name) { resources.add(name); }
                    if (reference.getProperty("objectClass") instanceof String[] names) {
                        resources.addAll(Arrays.asList(names));
                    }
                }
            }
            // The REST component can be active while its optional network writer
            // is absent. Do not advertise a permanently unavailable transaction API.
            if (this.context.getAllServiceReferences(NETWORK_PROVIDER, null) != null) {
                resources.add(NETWORK_PROVIDER);
            }
            var legacyLogin = context.getAllServiceReferences("jakarta.servlet.Servlet",
                    "(osgi.http.whiteboard.servlet.name=gwtPasswordAuthenticationService)");
            boolean legacy = legacyLogin != null && legacyLogin.length > 0;
            boolean admin = allowed(identities,user,"kura.admin");
            var features = visible(resources, security, admin);
            if (resources.contains(LOCAL + "maintenance.LogResource") &&
                    (admin || allowed(identities,user,"kura.device"))) features.add("logs");
            if (resources.contains(LOCAL + "operations.DiagnosticsResource")
                    && (admin || allowed(identities,user,"kura.device"))) features.add("diagnostics");
            if (resources.contains(LOCAL + "operations.ProtectionResource")
                    && (admin || allowed(identities,user,"kura.maintenance"))) features.add("protection");
            boolean manageNetwork = admin || allowed(identities, user, "kura.network.admin");
            if (manageNetwork && resources.contains(LOCAL + "operations.NetworkResource")) features.add("networkTools");
            if (manageNetwork && security.isUserInRole("network.configuration")
                    && resources.contains(CORE + "network.configuration.NetworkConfigurationRestService")) {
                if (!"netplan".equals(context.getProperty("kura.networking.provider")) && !resources.contains(NETWORK_PROVIDER)
                        && configured("NetworkConfigurationService")) features.add("networkManager");
                if (!"agent".equals(context.getProperty("kura.firewall.provider"))
                        && context.getAllServiceReferences("org.eclipse.kura.net.firewall.transaction.FirewallTransactionService", null) == null) {
                    if (configured("FirewallConfigurationService")) features.add("legacyIpv4");
                    if (configured("ipv6.FirewallConfigurationServiceIPv6")) features.add("legacyIpv6");
                }
            }
            if (admin && resources.contains(LOCAL + "operations.RemoteResource")
                    && org.eclipse.kura.management.local.remote.AgentInstallation.isInstalled()) features.add("remote");
            return json(200, Map.of("web2", legacy, "features", features));
        } catch (SecurityException denied) { return error(403, "FORBIDDEN"); }
        catch (Exception unavailable) { return error(503, "UNAVAILABLE"); }
    }

    private boolean configured(String component) throws org.osgi.framework.InvalidSyntaxException {
        return context.getAllServiceReferences(null, "(kura.service.pid=org.eclipse.kura.net.admin." + component + ")") != null;
    }

    static Set<String> visible(Set<String> resources, SecurityContext security, boolean admin) {
        Set<String> result = new java.util.TreeSet<>();
        for (var feature : FEATURES) {
            if (!security.isUserInRole(feature.role) || !resources.contains(feature.service)) { continue; }
            if ("kura.admin".equals(feature.role) && !admin) { continue; }
            if ("keys".equals(feature.id) && !security.isSecure()) { continue; }
            if ("configuration".equals(feature.role)
                    && !resources.contains(CORE + "configuration.ConfigurationRestService")) { continue; }
            if ("cloudSettings".equals(feature.id) && !resources.contains(CORE + "cloudconnection.provider.CloudConnectionRestService")) continue;
            if ("network".equals(feature.id) && !resources.contains(NETWORK_PROVIDER)) { continue; }
            result.add(feature.id);
        }
        return result;
    }
}
