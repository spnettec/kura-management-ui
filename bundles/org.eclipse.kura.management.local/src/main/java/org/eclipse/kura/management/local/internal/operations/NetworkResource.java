// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.net.IPAddress;
import org.eclipse.kura.net.NetworkAdminService;
import org.eclipse.kura.net.status.NetworkInterfaceIpAddressStatus;
import org.eclipse.kura.net.status.NetworkInterfaceStatus;
import org.eclipse.kura.net.status.NetworkStatusService;
import org.eclipse.kura.net.status.ethernet.EthernetInterfaceStatus;
import org.eclipse.kura.net.status.modem.ModemInterfaceStatus;
import org.eclipse.kura.net.status.vlan.VlanInterfaceStatus;
import org.eclipse.kura.net.status.wifi.WifiAccessPoint;
import org.eclipse.kura.net.status.wifi.WifiChannel;
import org.eclipse.kura.net.status.wifi.WifiInterfaceStatus;
import org.eclipse.kura.net.wifi.WifiConfig;
import org.eclipse.kura.net.wifi.WifiMode;
import org.eclipse.kura.net.wifi.WifiSecurity;
import org.osgi.framework.BundleContext;

import com.google.gson.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/** Read from the active Kura backend. Never use a shell, a host interface, or a client-supplied device name. */
@Path("/local/v1/interfaces")
@Produces(MediaType.APPLICATION_JSON)
public final class NetworkResource {
    private static final String NETWORK = "kura.network.admin";

    IdentityService identities;
    NetworkStatusService status;
    volatile NetworkAdminService admin;
    private BundleContext context;

    void activate(BundleContext context) { this.context = context; }

    private NetworkAdminService writer() {
        if ("netplan".equals(context.getProperty("kura.networking.provider"))
                || context.getServiceReference("org.eclipse.kura.net.transaction.NetworkTransactionService") != null) {
            return null;
        }
        return this.admin;
    }

    @GET
    public Response interfaces(@Context HttpServletRequest request, @Context SecurityContext security) {
        return run(request, security, identities, NETWORK, null, user -> status.getInterfaceIds());
    }

    private NetworkInterfaceStatus resolve(String id, boolean scan) throws Exception {
        require(id != null && !id.isBlank() && id.length() <= 256 && id.codePoints().noneMatch(Character::isISOControl));
        if (!status.getInterfaceIds().contains(id)) throw new Rejected(404, "UNKNOWN_INTERFACE");
        var current = status.getNetworkStatus(id, scan).orElseThrow(() -> new Rejected(404, "UNKNOWN_INTERFACE"));
        if (!id.equals(current.getInterfaceId())) throw new Rejected(409, "INTERFACE_CHANGED");
        return current;
    }

    @GET @Path("detail")
    public Response detail(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("id") String id, @QueryParam("refresh") boolean refresh) {
        return run(request, security, identities, NETWORK, null, user -> {
            var network = resolve(id, refresh);
            var values = describe(network);
            var backend = writer();
            values.put("administration", backend != null);
            if (backend != null && network instanceof WifiInterfaceStatus) {
                try { values.put("ac", backend.isWifiIEEE80211AC(network.getInterfaceName())); }
                catch (Exception | LinkageError unavailable) { /* Unknown capability is not a positive result. */ }
            }
            return values;
        });
    }

    private record Lease(String address, String hardware, String hostname) {}

    @GET @Path("leases")
    public Response leases(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("id") String id) {
        return run(request, security, identities, NETWORK, null, user -> {
            var network = resolve(id, false);
            return present(writer()).getDhcpLeases(network.getInterfaceName()).stream()
                    .map(item -> new Lease(item.getIpAddress(), item.getMacAddress(), item.getHostname())).toList();
        });
    }

    @POST @Path("renew") @Consumes(MediaType.APPLICATION_JSON)
    public Response renew(@Context HttpServletRequest request, @Context SecurityContext security, String raw) {
        return run(request, security, identities, NETWORK, "interfaces.renew", user -> {
            var input = parse(raw, 2048);
            keys(input, "id", "mac", "name");
            var network = checked(input);
            present(writer()).renewDhcpLease(network.getInterfaceName());
            return Map.of("requested", true);
        });
    }

    private NetworkInterfaceStatus checked(JsonObject input) throws Exception {
        var network = resolve(id(input, "id"), false);
        if (!id(input, "name").equals(network.getInterfaceName())
                || !string(input, "mac").equals(mac(network.getHardwareAddress()))) {
            throw new Rejected(409, "INTERFACE_CHANGED");
        }
        return network;
    }

    @POST @Path("verify") @Consumes(MediaType.APPLICATION_JSON)
    public Response verify(@Context HttpServletRequest request, @Context SecurityContext security, String raw) {
        return run(request, security, identities, NETWORK, "interfaces.verify", user -> {
            var input = parse(raw, 4096);
            keys(input, "id", "mac", "name", "ssid", "security", "passphrase");
            var network = checked(input);
            require(network instanceof WifiInterfaceStatus);
            var config = credentials(input);
            try {
                return Map.of("verified", present(writer()).verifyWifiCredentials(network.getInterfaceName(), config, 10));
            } finally {
                config.setPasskey("");
            }
        });
    }

    static WifiConfig credentials(JsonObject input) {
        var ssid = id(input, "ssid");
        var method = id(input, "security");
        var password = string(input, "passphrase");
        require(ssid.getBytes(StandardCharsets.UTF_8).length <= 32);
        require(Set.of("WPA2", "WPA2_WPA3", "WPA3").contains(method));
        require(!password.isBlank() && password.length() <= 64 && password.codePoints().noneMatch(Character::isISOControl));
        var config = new WifiConfig();
        config.setMode(WifiMode.INFRA);
        config.setSSID(ssid);
        config.setSecurity(WifiSecurity.valueOf("SECURITY_" + method));
        config.setPasskey(password);
        return config;
    }

    private static String mac(byte[] value) { return value == null ? "" : HexFormat.ofDelimiter(":").formatHex(value); }

    record Addresses(List<String> addresses, String gateway, List<String> dns) {}
    static Addresses addresses(NetworkInterfaceIpAddressStatus<?> ip) {
        return new Addresses(ip.getAddresses().stream().map(a -> a.getAddress().getHostAddress() + "/" + a.getPrefix()).toList(),
                ip.getGateway().map(IPAddress::getHostAddress).orElse(null),
                ip.getDnsServerAddresses().stream().map(IPAddress::getHostAddress).toList());
    }

    record Channel(int channel, int frequency, Boolean disabled, Boolean passive, Boolean radar, Float attenuation) {}
    static Channel channel(WifiChannel item) {
        return new Channel(item.getChannel(), item.getFrequency(), item.getDisabled().orElse(null),
                item.getNoInitiatingRadiation().orElse(null), item.getRadarDetection().orElse(null),
                item.getAttenuation().orElse(null));
    }

    record AccessPoint(String ssid, String mac, Channel channel, int quality, int strength, long bitrate,
            Object mode, Object wpa, Object rsn, Object flags) {}

    static AccessPoint accessPoint(WifiAccessPoint item) {
        return new AccessPoint(item.getSsid(), mac(item.getHardwareAddress()),
                item.getChannel() == null ? null : channel(item.getChannel()),
                item.getSignalQuality(), item.getSignalStrength(), item.getMaxBitrate(), item.getMode(),
                item.getWpaSecurity(), item.getRsnSecurity(), item.getFlags());
    }

    record SimInfo(boolean active, boolean primary, String operator, String operatorId, Object type) {}
    record BearerInfo(String name, String apn, boolean connected, Object ipTypes, long rx, long tx) {}

    static Map<String,Object> describe(NetworkInterfaceStatus network) {
        Map<String,Object> data = new LinkedHashMap<>();
        data.put("id", network.getInterfaceId());
        data.put("name", network.getInterfaceName());
        data.put("mac", mac(network.getHardwareAddress()));
        data.put("type", network.getType());
        data.put("state", network.getState());
        data.put("virtual", network.isVirtual());
        data.put("autoConnect", network.isAutoConnect());
        data.put("mtu", network.getMtu());
        data.put("driver", network.getDriver());
        data.put("driverVersion", network.getDriverVersion());
        data.put("firmware", network.getFirmwareVersion());
        network.getInterfaceIp4Addresses().ifPresent(ip -> data.put("ipv4", addresses(ip)));
        network.getInterfaceIp6Addresses().ifPresent(ip -> data.put("ipv6", addresses(ip)));
        if (network instanceof EthernetInterfaceStatus ethernet) data.put("link", ethernet.isLinkUp());
        if (network instanceof VlanInterfaceStatus vlan) {
            data.put("parent", vlan.getParentInterface());
            data.put("vlan", vlan.getVlanId());
        }
        if (network instanceof WifiInterfaceStatus wifi) {
            data.put("country", wifi.getCountryCode());
            data.put("mode", wifi.getMode());
            data.put("capabilities", wifi.getCapabilities());
            wifi.getActiveWifiAccessPoint().ifPresent(ap -> data.put("active", accessPoint(ap)));
            data.put("accessPoints", wifi.getAvailableWifiAccessPoints().stream().map(NetworkResource::accessPoint).toList());
            data.put("channels", wifi.getChannels().stream().map(NetworkResource::channel).toList());
        }
        if (network instanceof ModemInterfaceStatus modem) {
            data.put("model", modem.getModel());
            data.put("manufacturer", modem.getManufacturer());
            data.put("hardware", modem.getHardwareRevision());
            data.put("software", modem.getSoftwareRevision());
            data.put("port", modem.getPrimaryPort());
            data.put("power", modem.getPowerState());
            data.put("registered", modem.getRegistrationStatus());
            data.put("connection", modem.getConnectionStatus());
            data.put("operator", modem.getOperatorName());
            data.put("technologies", modem.getAccessTechnologies());
            data.put("bands", modem.getCurrentBands());
            data.put("quality", modem.getSignalQuality());
            data.put("strength", modem.getSignalStrength());
            data.put("gps", modem.isGpsSupported());
            data.put("locked", modem.isSimLocked());
            data.put("sims", modem.getAvailableSims().stream().map(s -> new SimInfo(s.isActive(), s.isPrimary(),
                    s.getOperatorName(), s.getOperatorIdentifier(), s.getSimType())).toList());
            data.put("bearers", modem.getBearers().stream().map(b -> new BearerInfo(b.getName(), b.getApn(),
                    b.isConnected(), b.getIpTypes(), b.getBytesReceived(), b.getBytesTransmitted())).toList());
        }
        return data;
    }
}
