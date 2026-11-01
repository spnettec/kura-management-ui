/*******************************************************************************
 * Copyright (c) 2026 YOFC and/or its affiliates and others
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.server.net2.configuration;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.eclipse.kura.net.status.NetworkInterfaceType;
import org.eclipse.kura.net.transaction.NetworkTransactionException;
import org.eclipse.kura.web.shared.model.GwtNetIfType;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;

/** Server-held edit baseline. Never rebuild it from a submitted form or a newer revision. */
public final class NetplanNetworkEdit implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final String EDIT_ID = "netplan.editId";
    public static final String ACTIVE = "netplan.active";
    public static final String WRITABLE = "netplan.writable";
    private static final Set<String> EDITABLE = Set.of("configMode", "ipAddress", "subnetMask", "gateway",
            "dnsServers", "mtu");
    private final String id = UUID.randomUUID().toString();
    private final String name;
    private final Object revision;
    private final String sourceDigest;
    private final Map<String, Object> config;
    private final Map<String, Object> display;
    private final Map<String, Object> enterprise;
    private final long created = System.currentTimeMillis();
    private final boolean writable;

    public NetplanNetworkEdit(Map<String, Object> view, Map<String, Object> entry) {
        this.config = entry.get("config") instanceof Map ? copy(map(entry.get("config"))) : null;
        this.name = (String) (this.config == null ? entry.get("interface") : this.config.get("interface"));
        this.revision = view.get("revision");
        this.sourceDigest = (String) view.get("sourceDigest");
        this.writable = this.config != null && Boolean.TRUE.equals(entry.get("writable"));
        GwtNetInterfaceConfig model = new GwtNetInterfaceConfigBuilder().forInterface(this.name)
                .forType(NetworkInterfaceType.ETHERNET).build();
        model.setHwType(GwtNetIfType.ETHERNET.name());
        model.set(ACTIVE, true);
        model.set(EDIT_ID, this.id);
        model.set(WRITABLE, this.writable);
        model.set("netplan.revision", String.valueOf(this.revision));
        model.set("netplan.sourceDigest", this.sourceDigest);
        if (this.config != null) {
            model.setStatus("netIPv4StatusEnabledWAN");
            model.setConfigMode(Boolean.TRUE.equals(this.config.get("dhcp4"))
                    ? "netIPv4ConfigModeDHCP" : "netIPv4ConfigModeManual");
            List<String> addresses = strings(this.config.get("addresses"));
            String[] primary = addresses.isEmpty() ? new String[] { "", "0" } : addresses.get(0).split("/");
            model.setIpAddress(primary[0]);
            model.setSubnetMask(addresses.isEmpty() ? "" : mask(Integer.parseInt(primary[1])));
            List<Map<String, Object>> defaults = routes(this.config).stream().filter(NetplanNetworkEdit::isDefault)
                    .collect(Collectors.toList());
            model.setGateway(defaults.size() == 1 ? (String) defaults.get(0).get("via") : "");
            model.setDnsServers(strings(this.config.get("nameservers")).stream().filter(v -> !v.contains(":"))
                    .collect(Collectors.joining("\n")));
            model.setMtu(((Number) this.config.get("mtu")).intValue());
        }
        this.display = copy(model.getProperties());
        this.enterprise = copy(model.getEnterpriseConfigProps());
    }

    public String getId() { return this.id; }
    public String getName() { return this.name; }
    public long getCreated() { return this.created; }
    public GwtNetInterfaceConfig model() {
        GwtNetInterfaceConfig result = new GwtNetInterfaceConfig();
        result.setProperties(copy(this.display));
        result.getEnterpriseConfigProps().putAll(copy(this.enterprise));
        return result;
    }

    public Map<String, Object> change(GwtNetInterfaceConfig edited, int confirmSeconds)
            throws NetworkTransactionException {
        if (!this.writable) { throw error("FORBIDDEN"); }
        if (edited == null || !this.name.equals(edited.getName())
                || !this.id.equals(edited.get(EDIT_ID)) || confirmSeconds < 30 || confirmSeconds > 300) {
            throw error("INVALID_ARGUMENT");
        }
        if (!this.enterprise.equals(edited.getEnterpriseConfigProps())) { throw error("UNSUPPORTED"); }
        Set<String> keys = new HashSet<>(this.display.keySet());
        keys.addAll(edited.getProperties().keySet());
        Set<String> changed = new HashSet<>();
        for (String key : keys) {
            if (!Objects.deepEquals(this.display.get(key), edited.getProperties().get(key))) {
                if (!EDITABLE.contains(key)) { throw error("UNSUPPORTED"); }
                changed.add(key);
            }
        }
        Map<String, Object> candidate = copy(this.config);
        if (changed.contains("configMode")) {
            String mode = edited.getConfigMode();
            if (!"netIPv4ConfigModeManual".equals(mode) && !"netIPv4ConfigModeDHCP".equals(mode)) {
                throw error("UNSUPPORTED");
            }
            candidate.put("dhcp4", "netIPv4ConfigModeDHCP".equals(mode));
        }
        if (changed.contains("ipAddress") || changed.contains("subnetMask")) {
            List<String> addresses = strings(candidate.get("addresses"));
            String address = text(edited.getIpAddress());
            String subnet = text(edited.getSubnetMask());
            if (address.isEmpty() && subnet.isEmpty()) {
                if (!addresses.isEmpty()) { addresses.remove(0); }
            } else {
                ipv4(address);
                String primary = address + "/" + prefix(subnet);
                if (addresses.isEmpty()) { addresses.add(primary); } else { addresses.set(0, primary); }
            }
            candidate.put("addresses", addresses);
        }
        if (changed.contains("gateway")) {
            List<Map<String, Object>> routes = routes(candidate);
            List<Map<String, Object>> defaults = routes.stream().filter(NetplanNetworkEdit::isDefault)
                    .collect(Collectors.toList());
            if (defaults.size() > 1) { throw error("UNSUPPORTED"); }
            String gateway = text(edited.getGateway());
            if (gateway.isEmpty()) { routes.removeAll(defaults); }
            else {
                ipv4(gateway);
                Map<String, Object> route;
                if (defaults.isEmpty()) {
                    route = new LinkedHashMap<>();
                    route.put("to", "default"); route.put("metric", 100L); routes.add(route);
                } else { route = defaults.get(0); }
                route.put("via", gateway);
            }
            candidate.put("routes", routes);
        }
        if (changed.contains("dnsServers")) {
            List<String> requested = new ArrayList<>();
            String value = text(edited.getDnsServers());
            if (!value.isEmpty()) {
                for (String server : value.split("[\\s,;]+")) { ipv4(server); requested.add(server); }
            }
            // Replace only the displayed IPv4 slots; preserve IPv6 servers and their relative order.
            List<String> servers = new ArrayList<>();
            int next = 0;
            for (String previous : strings(candidate.get("nameservers"))) {
                if (previous.contains(":")) { servers.add(previous); }
                else if (next < requested.size()) { servers.add(requested.get(next++)); }
            }
            while (next < requested.size()) { servers.add(requested.get(next++)); }
            candidate.put("nameservers", servers);
        }
        if (changed.contains("mtu")) {
            Object mtu = edited.getProperties().get("mtu");
            if (!(mtu instanceof Integer) || (Integer) mtu < 1) { throw error("INVALID_ARGUMENT"); }
            candidate.put("mtu", ((Integer) mtu).longValue());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("expectedRevision", this.revision);
        result.put("sourceDigest", this.sourceDigest);
        result.put("confirmSeconds", confirmSeconds);
        result.put("config", candidate);
        return result;
    }

    private static String text(String value) throws NetworkTransactionException {
        if (value == null || value.length() > 8192) { throw error("INVALID_ARGUMENT"); }
        return value.trim();
    }
    private static long ipv4(String value) throws NetworkTransactionException {
        if (!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) { throw error("INVALID_ARGUMENT"); }
        long result = 0;
        for (String part : value.split("\\.")) {
            int number = Integer.parseInt(part);
            if (number > 255 || (part.length() > 1 && part.startsWith("0"))) { throw error("INVALID_ARGUMENT"); }
            result = (result << 8) | number;
        }
        return result;
    }
    private static int prefix(String value) throws NetworkTransactionException {
        long bits = ipv4(value);
        long inverted = (~bits) & 0xffffffffL;
        if ((inverted & (inverted + 1)) != 0) { throw error("INVALID_ARGUMENT"); }
        return Long.bitCount(bits);
    }
    private static String mask(int prefix) {
        long bits = prefix == 0 ? 0 : (0xffffffffL << (32 - prefix)) & 0xffffffffL;
        return ((bits >>> 24) & 255) + "." + ((bits >>> 16) & 255) + "." + ((bits >>> 8) & 255) + "." + (bits & 255);
    }
    private static boolean isDefault(Map<String, Object> route) {
        return "default".equals(route.get("to")) || "0.0.0.0/0".equals(route.get("to"));
    }
    private static NetworkTransactionException error(String code) { return new NetworkTransactionException(code, ""); }
    @SuppressWarnings("unchecked") private static Map<String, Object> map(Object value) { return (Map<String, Object>) value; }
    @SuppressWarnings("unchecked") private static List<String> strings(Object value) { return new ArrayList<>((List<String>) value); }
    @SuppressWarnings("unchecked") private static List<Map<String, Object>> routes(Map<String, Object> config) {
        return (List<Map<String, Object>>) detach(config.get("routes"));
    }
    private static Map<String, Object> copy(Map<String, Object> value) { return map(detach(value)); }
    private static Object detach(Object value) {
        if (value instanceof Map) {
            Map<String, Object> result = new HashMap<>();
            map(value).forEach((key, item) -> result.put(key, detach(item)));
            return result;
        }
        if (value instanceof List) {
            List<Object> result = new ArrayList<>();
            for (Object item : (List<?>) value) { result.add(detach(item)); }
            return result;
        }
        return value;
    }
}
