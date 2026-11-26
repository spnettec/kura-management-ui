/*******************************************************************************
 * Copyright (c) 2011, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.web.server;

import static java.lang.String.format;
import static java.util.Collections.sort;
import static java.util.Comparator.comparing;
import static java.util.Comparator.naturalOrder;
import static java.util.Comparator.nullsFirst;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.eclipse.kura.cloud.CloudService;
import org.eclipse.kura.cloudconnection.CloudConnectionManager;
import org.eclipse.kura.cloudconnection.CloudEndpoint;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.data.DataService;
import org.eclipse.kura.data.DataTransportService;
import org.eclipse.kura.position.PositionService;
import org.eclipse.kura.security.tamper.detection.TamperDetectionProperties;
import org.eclipse.kura.security.tamper.detection.TamperDetectionService;
import org.eclipse.kura.security.tamper.detection.TamperStatus;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.type.TypedValue;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.server.util.WatchdogStatusRows;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtCloudConnectionInfo;
import org.eclipse.kura.web.shared.model.GwtGroupedNVPair;
import org.eclipse.kura.web.shared.model.GwtModemInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetIfConfigMode;
import org.eclipse.kura.web.shared.model.GwtNetIfStatus;
import org.eclipse.kura.web.shared.model.GwtNetIfType;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetRouterMode;
import org.eclipse.kura.web.shared.model.GwtWifiConfig;
import org.eclipse.kura.web.shared.model.GwtWifiNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtWifiWirelessMode;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtStatusService;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.ComponentConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GwtStatusServiceImpl extends OsgiRemoteServiceServlet implements GwtStatusService {

    private static final String IP_ACQUISITION = "IP Acquisition: ";
    private static final String MODE = "Mode: ";
    private static final String SUBNET_MASK = "Subnet Mask: ";
    private static final String POSITION_STATUS = "positionStatus";
    private static final Logger logger = LoggerFactory.getLogger(GwtStatusServiceImpl.class);
    private static final long serialVersionUID = 8256280782910423734L;
    private static final String KURA_SERVICE_PID = ConfigurationService.KURA_SERVICE_PID;
    private static final String DATA_SERVICE_REFERENCE_NAME = "DataService";
    private static final String DATA_TRANSPORT_SERVICE_REFERENCE_NAME = "DataTransportService";
    private static final String NL = "<br />";
    private static final String TAB = "&nbsp&nbsp&nbsp&nbsp";
    private static final long NETWORK_INFO_REFRESH_TIMEOUT = 30000l;

    private static List<GwtGroupedNVPair> networkStatus;
    private static long lastUpdate;

    @Override
    public ArrayList<GwtGroupedNVPair> getDeviceConfig(GwtXSRFToken xsrfToken, boolean hasNetAdmin, boolean recompute)
            throws GwtKuraException {
        checkXSRFToken(xsrfToken);
        List<GwtGroupedNVPair> pairs = new ArrayList<>();

        // Always include the device summary + basic IP listing. These come from
        // SystemService (monorepo, always available) and the JDK; they keep the
        // Status page useful when the networking / cloud / position siblings
        // are not installed (e.g. UI-only or UI+firewall-only deployments).
        pairs.addAll(getDeviceSummary());
        pairs.addAll(getCloudStatus());
        if (hasNetAdmin) {
            pairs.addAll(getNetworkStatus(recompute));
        } else {
            pairs.addAll(getBasicNetworkInfo());
        }
        pairs.addAll(getPositionStatus());
        pairs.addAll(getTamperDetectionStatus());
        pairs.addAll(getWatchdogStatus());

        return new ArrayList<>(pairs);
    }

    private List<GwtGroupedNVPair> getWatchdogStatus() {
        try {
            return WatchdogStatusRows.collect();
        } catch (NoClassDefFoundError e) {
            // Watchdog API is optional: older/minimal installations still serve the status page.
            logger.debug("Watchdog status API is not wired", e);
            return new ArrayList<>();
        } catch (Exception e) {
            logger.warn("Failed to get watchdog status", e);
            return WatchdogStatusRows.unavailable();
        }
    }

    private List<GwtGroupedNVPair> getDeviceSummary() {
        final List<GwtGroupedNVPair> pairs = new ArrayList<>();
        try {
            ServiceLocator.applyToServiceOptionally(SystemService.class, systemService -> {
                if (systemService == null) {
                    return null;
                }
                addPair(pairs, "deviceInfo", "Kura Version", systemService.getKuraVersion());
                addPair(pairs, "deviceInfo", "Device Name", systemService.getDeviceName());
                addPair(pairs, "deviceInfo", "Hostname", systemService.getHostname());
                addPair(pairs, "deviceInfo", "Platform", systemService.getPlatform());
                addPair(pairs, "deviceInfo", "Model", systemService.getModelName());
                addPair(pairs, "deviceInfo", "Serial Number", systemService.getSerialNumber());
                addPair(pairs, "deviceInfo", "Firmware Version", systemService.getFirmwareVersion());
                addPair(pairs, "deviceInfo", "OS",
                        joinNonEmpty(systemService.getOsName(), systemService.getOsVersion()));
                addPair(pairs, "deviceInfo", "OS Architecture", systemService.getOsArch());
                addPair(pairs, "deviceInfo", "Java VM",
                        joinNonEmpty(systemService.getJavaVmName(), systemService.getJavaVmVersion()));
                addPair(pairs, "deviceInfo", "Java Version",
                        joinNonEmpty(systemService.getJavaVendor(), systemService.getJavaVersion()));
                addPair(pairs, "deviceInfo", "OSGi Framework",
                        joinNonEmpty(systemService.getOsgiFwName(), systemService.getOsgiFwVersion()));
                addPair(pairs, "deviceInfo", "Uptime", formatUptime(ManagementFactory.getRuntimeMXBean().getUptime()));
                return null;
            });
        } catch (GwtKuraException e) {
            logger.warn("failed to get device summary", e);
        }
        return pairs;
    }

    private static void addPair(List<GwtGroupedNVPair> pairs, String group, String name, String value) {
        if (value == null || value.isEmpty() || "UNKNOWN".equalsIgnoreCase(value)) {
            return;
        }
        pairs.add(new GwtGroupedNVPair(group, name, value));
    }

    private static String joinNonEmpty(String a, String b) {
        if (a == null || a.isEmpty()) {
            return b == null ? "" : b;
        }
        if (b == null || b.isEmpty()) {
            return a;
        }
        return a + " " + b;
    }

    private static String formatUptime(long millis) {
        long seconds = TimeUnit.MILLISECONDS.toSeconds(millis);
        long days = seconds / 86400;
        long hours = (seconds % 86400) / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        if (days > 0) {
            return format("%dd %02dh %02dm %02ds", days, hours, minutes, secs);
        }
        if (hours > 0) {
            return format("%02dh %02dm %02ds", hours, minutes, secs);
        }
        return format("%02dm %02ds", minutes, secs);
    }

    // Fallback when kura-networking is not installed: enumerate IP addresses
    // straight from the JDK. We deliberately leave out interface mode / WiFi
    // SSID / router mode / etc. — those need the NetworkConfigurationService.
    private List<GwtGroupedNVPair> getBasicNetworkInfo() {
        final List<GwtGroupedNVPair> pairs = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) {
                return pairs;
            }
            List<NetworkInterface> sorted = new ArrayList<>(Collections.list(ifaces));
            sorted.sort(comparing(NetworkInterface::getName, nullsFirst(naturalOrder())));

            for (NetworkInterface iface : sorted) {
                try {
                    if (iface.isLoopback() || !iface.isUp()) {
                        continue;
                    }
                } catch (Exception e) {
                    continue;
                }
                String value = formatInterfaceAddresses(iface);
                if (value.isEmpty()) {
                    continue;
                }
                pairs.add(new GwtGroupedNVPair("networkStatus", iface.getName(), value));
            }
        } catch (Exception e) {
            logger.warn("failed to enumerate network interfaces for basic status", e);
        }
        return pairs;
    }

    private static String formatInterfaceAddresses(NetworkInterface iface) {
        StringBuilder ipv4 = new StringBuilder();
        StringBuilder ipv6 = new StringBuilder();
        Enumeration<InetAddress> addrs = iface.getInetAddresses();
        while (addrs.hasMoreElements()) {
            InetAddress addr = addrs.nextElement();
            String host = addr.getHostAddress();
            // Strip zone id like fe80::1%eth0
            int pct = host.indexOf('%');
            if (pct >= 0) {
                host = host.substring(0, pct);
            }
            StringBuilder target = host.contains(":") ? ipv6 : ipv4;
            if (target.length() != 0) {
                target.append(NL).append(TAB);
            }
            target.append(host);
        }
        StringBuilder sb = new StringBuilder();
        if (ipv4.length() != 0) {
            sb.append("<b>IPv4</b>").append(NL).append(TAB).append(ipv4);
        }
        if (ipv6.length() != 0) {
            if (sb.length() != 0) {
                sb.append(NL);
            }
            sb.append("<b>IPv6</b>").append(NL).append(TAB).append(ipv6);
        }
        return sb.toString();
    }

    private List<GwtGroupedNVPair> getTamperDetectionStatus() {
        final List<GwtGroupedNVPair> result = new ArrayList<>();

        try {
            ServiceLocator.applyToAllServices(TamperDetectionService.class, t -> {

                final TamperStatus tamperStatus = t.getTamperStatus();

                result.add(new GwtGroupedNVPair("tamperDetection", t.getDisplayName(),
                        tamperStatus.isDeviceTampered() ? "Tampered" : "Not Tampered"));

                final TypedValue<?> timestamp = tamperStatus.getProperties()
                        .get(TamperDetectionProperties.TIMESTAMP_PROPERTY_KEY.getValue());

                if (timestamp != null && timestamp.getValue() instanceof Number) {
                    result.add(new GwtGroupedNVPair("tamperDetection", "Last Tamper Event Timestamp",
                            new Date(((Number) timestamp.getValue()).longValue()).toString()));
                }

            });

        } catch (final GwtKuraException e) {
            logger.warn("failed to get tamper status", e);
        }

        return result;
    }

    private List<GwtGroupedNVPair> getCloudStatus() throws GwtKuraException {
        final List<GwtGroupedNVPair> pairs = new ArrayList<>();

        final List<GwtCloudConnectionInfo> connectionInfos = new ArrayList<>();

        try {
            final Collection<ServiceReference<CloudEndpoint>> cloudEndpointReferences = ServiceLocator.getInstance()
                    .getServiceReferences(CloudEndpoint.class, null);

            List<ServiceReference<CloudEndpoint>> cloudEndpointReferencesList = new ArrayList<>(
                    cloudEndpointReferences);

            for (ServiceReference<CloudEndpoint> cloudEndpointReference : cloudEndpointReferencesList) {
                GwtCloudConnectionInfo cloudConnectionInfo = new GwtCloudConnectionInfo();

                String cloudServicePid = (String) cloudEndpointReference.getProperty(KURA_SERVICE_PID);
                cloudConnectionInfo.setCloudServicePid(cloudServicePid);

                final String filter = format("(%s=%s)", KURA_SERVICE_PID, cloudServicePid);
                final Collection<ServiceReference<CloudConnectionManager>> cloudConnectionManagerReferences = ServiceLocator
                        .getInstance().getServiceReferences(CloudConnectionManager.class, filter);

                cloudConnectionManagerReferences.forEach(cloudConnectionManagerReference -> {
                    CloudConnectionManager cloudConnectionManager;
                    try {
                        cloudConnectionManager = ServiceLocator.getInstance()
                                .getService(cloudConnectionManagerReference);
                        cloudConnectionInfo.addConnectionProperty("Service Status",
                                cloudConnectionManager.isConnected() ? "CONNECTED" : "DISCONNECTED");
                    } catch (GwtKuraException e) {
                        // endpoint not connection oriented
                    }

                });

                CloudEndpoint cloudEndpoint = ServiceLocator.getInstance().getService(cloudEndpointReference);

                Map<String, String> connectionProps = cloudEndpoint.getInfo();
                connectionProps.forEach(cloudConnectionInfo::addConnectionProperty);

                connectionInfos.add(cloudConnectionInfo);
            }
        } catch (GwtKuraException e) {
            logger.warn("Get cloud status failed", e);
        }

        try {
            final Collection<ServiceReference<CloudService>> cloudServiceReferences = ServiceLocator.getInstance()
                    .getServiceReferences(CloudService.class, null);

            List<ServiceReference<CloudService>> cloudServiceReferencesList = new ArrayList<>(cloudServiceReferences);

            for (ServiceReference<CloudService> cloudServiceReference : cloudServiceReferencesList) {
                String cloudServicePid = (String) cloudServiceReference.getProperty(KURA_SERVICE_PID);

                if (connectionInfos.stream()
                        .noneMatch(connectionInfo -> connectionInfo.getCloudServicePid().equals(cloudServicePid))) {
                    GwtCloudConnectionInfo cloudConnectionInfo = fillFromCloudService(cloudServiceReference,
                            cloudServicePid);
                    connectionInfos.add(cloudConnectionInfo);
                }
            }
        } catch (GwtKuraException e) {
            logger.warn("Get cloud status failed", e);
        }

        connectionInfos.sort((c1, c2) -> c1.getCloudServicePid().compareTo(c2.getCloudServicePid()));

        fillCloudConnectionInfo(pairs, connectionInfos);
        return pairs;
    }

    private void fillCloudConnectionInfo(List<GwtGroupedNVPair> pairs, List<GwtCloudConnectionInfo> connectionInfos) {
        connectionInfos.forEach(connectionInfo -> {
            pairs.add(new GwtGroupedNVPair("cloudStatus", "Connection Name", connectionInfo.getCloudServicePid()));

            Map<String, Object> connectionProperties = connectionInfo.getConnectionProperties();
            connectionProperties
                    .forEach((key, value) -> pairs.add(new GwtGroupedNVPair("cloudStatus", key, (String) value)));
        });
    }

    private GwtCloudConnectionInfo fillFromCloudService(ServiceReference<CloudService> cloudServiceReference,
            String cloudServicePid) throws GwtKuraException {

        GwtCloudConnectionInfo result = new GwtCloudConnectionInfo();
        result.setCloudServicePid(cloudServicePid);

        final CloudService cloudService = ServiceLocator.getInstance().getService(cloudServiceReference);
        try {
            result.addConnectionProperty("Service Status", cloudService.isConnected() ? "CONNECTED" : "DISCONNECTED");

            final String dataServiceRef = (String) cloudServiceReference
                    .getProperty(DATA_SERVICE_REFERENCE_NAME + ComponentConstants.REFERENCE_TARGET_SUFFIX);
            if (dataServiceRef != null) {
                fillFromDataService(result, dataServiceRef);
            }
        } finally {
            ServiceLocator.getInstance().ungetService(cloudServiceReference);
        }
        return result;
    }

    private void fillFromDataService(GwtCloudConnectionInfo cloudConnectionInfo, final String dataServiceRef)
            throws GwtKuraException {
        final Collection<ServiceReference<DataService>> dataServiceReferences = ServiceLocator.getInstance()
                .getServiceReferences(DataService.class, dataServiceRef);

        for (ServiceReference<DataService> dataServiceReference : dataServiceReferences) {
            final DataService dataService = ServiceLocator.getInstance().getService(dataServiceReference);
            try {
                if (dataService != null) {
                    cloudConnectionInfo.addConnectionProperty("Auto-connect",
                            dataService.isAutoConnectEnabled()
                                    ? "ON (Retry Interval is " + Integer.toString(dataService.getRetryInterval()) + "s)"
                                    : "OFF");
                }

                final String dataTransportRef = (String) dataServiceReference.getProperty(
                        DATA_TRANSPORT_SERVICE_REFERENCE_NAME + ComponentConstants.REFERENCE_TARGET_SUFFIX);
                final List<DataTransportService> dataTransportServices = ServiceLocator.getInstance()
                        .getServices(DataTransportService.class, dataTransportRef);
                for (DataTransportService dataTransportService : dataTransportServices) {
                    cloudConnectionInfo.addConnectionProperty("Broker URL", dataTransportService.getBrokerUrl());
                    cloudConnectionInfo.addConnectionProperty("Account", dataTransportService.getAccountName());
                    cloudConnectionInfo.addConnectionProperty("Username", dataTransportService.getUsername());
                    cloudConnectionInfo.addConnectionProperty("Client ID", dataTransportService.getClientId());
                }
            } finally {
                ServiceLocator.getInstance().ungetService(dataServiceReference);
            }
        }
    }

    private static List<GwtGroupedNVPair> getNetworkStatus(boolean recompute) throws GwtKuraException {
        long currentTime = System.currentTimeMillis();
        if (GwtStatusServiceImpl.networkStatus != null
                && currentTime - GwtStatusServiceImpl.lastUpdate < NETWORK_INFO_REFRESH_TIMEOUT) {
            return GwtStatusServiceImpl.networkStatus;
        }

        List<GwtGroupedNVPair> pairs = new ArrayList<>();
        GwtNetworkServiceImpl gwtNetworkService = new GwtNetworkServiceImpl();
        List<GwtNetInterfaceConfig> gwtNetInterfaceConfigs;

        try {
            gwtNetInterfaceConfigs = gwtNetworkService.findNetInterfaceConfigurations(recompute);
        } catch (GwtKuraException e) {
            logger.warn("Get network status failed", e);
            return Collections.emptyList();
        }

        sort(gwtNetInterfaceConfigs, comparing(GwtNetInterfaceConfig::getName, nullsFirst(naturalOrder())));

        for (GwtNetInterfaceConfig gwtNetInterfaceConfig : gwtNetInterfaceConfigs) {

            Optional<String> statusGroup = getStatusGroup(gwtNetInterfaceConfig);
            Optional<String> statusName = getStatusName(gwtNetInterfaceConfig);
            Optional<String> statusValue = getStatusValue(gwtNetInterfaceConfig);

            if (statusGroup.isPresent() && statusName.isPresent() && statusValue.isPresent()) {
                pairs.add(new GwtGroupedNVPair(statusGroup.get(), statusName.get(), statusValue.get()));
            }

        }

        networkStatus = pairs;
        lastUpdate = System.currentTimeMillis();
        return networkStatus;
    }

    private static Optional<String> getStatusGroup(GwtNetInterfaceConfig gwtNetInterfaceConfig) {
        if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.ETHERNET) {
            return Optional.of("networkStatusEthernet");
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.WIFI) {
            return Optional.of("networkStatusWifi");
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.MODEM) {
            return Optional.of("networkStatusModem");
        } else {
            return Optional.empty();
        }
    }

    private static Optional<String> getStatusName(GwtNetInterfaceConfig gwtNetInterfaceConfig) {
        if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.ETHERNET
                || gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.WIFI) {
            return Optional.of(gwtNetInterfaceConfig.getName());
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.MODEM) {
            String name = (gwtNetInterfaceConfig).getName();
            String interfaceName = (gwtNetInterfaceConfig).getInterfaceName();
            if (Objects.nonNull(interfaceName) && !interfaceName.isEmpty()) {
                name = name + " (" + interfaceName + ")";
            }
            return Optional.of(name);
        } else {
            return Optional.empty();
        }
    }

    private static Optional<String> getStatusValue(GwtNetInterfaceConfig gwtNetInterfaceConfig) {
        StringBuilder sb = new StringBuilder();
        Optional<String> statusIPv4 = getIPv4Status(gwtNetInterfaceConfig);
        statusIPv4.ifPresent(sb::append);

        Optional<String> statusIPv6 = getIPv6Status(gwtNetInterfaceConfig);
        statusIPv6.ifPresent(status -> {
            if (sb.length() != 0) {
                sb.append(NL);
            }
            sb.append(status);
        });

        if (sb.length() == 0) {
            return Optional.empty();
        } else {
            return Optional.of(sb.toString());
        }

    }

    private static Optional<String> getIPv4Status(GwtNetInterfaceConfig gwtNetInterfaceConfig) {
        String currentAddress = gwtNetInterfaceConfig.getIpAddress();
        String currentSubnetMask = gwtNetInterfaceConfig.getSubnetMask();

        String currentConfigMode;
        if (gwtNetInterfaceConfig.getConfigModeEnum() == GwtNetIfConfigMode.netIPv4ConfigModeDHCP) {
            currentConfigMode = "DHCP";
        } else {
            currentConfigMode = "Manual";
        }

        String currentRouterMode;
        if (gwtNetInterfaceConfig.getRouterModeEnum() == GwtNetRouterMode.netRouterDchp) {
            currentRouterMode = "DHCPD";
        } else if (gwtNetInterfaceConfig.getRouterModeEnum() == GwtNetRouterMode.netRouterNat) {
            currentRouterMode = "NAT";
        } else if (gwtNetInterfaceConfig.getRouterModeEnum() == GwtNetRouterMode.netRouterDchpNat) {
            currentRouterMode = "DHCPD & NAT";
        } else {
            currentRouterMode = "";
        }

        StringBuilder sb = new StringBuilder();
        if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.ETHERNET) {
            if (gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusDisabled
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusUnmanaged
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusL2Only) {
                sb.append("<b>IPv4</b>").append(NL).append(TAB)
                        .append(gwtNetInterfaceConfig.getStatusEnum().getValue());
            } else {
                sb.append("<b>IPv4</b>").append(NL).append(TAB).append(currentAddress).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentSubnetMask).append(NL).append(TAB).append(TAB)
                        .append(MODE).append(gwtNetInterfaceConfig.getStatusEnum().getValue()).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentConfigMode).append(NL).append(TAB).append(TAB)
                        .append("Router Mode: ").append(currentRouterMode);
            }
            return Optional.of(sb.toString());
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.WIFI
                && !gwtNetInterfaceConfig.getName().startsWith("mon")) {
            String currentWifiMode = ((GwtWifiNetInterfaceConfig) gwtNetInterfaceConfig)
                    .getWirelessModeEnum() == GwtWifiWirelessMode.netWifiWirelessModeStation ? "Station Mode"
                            : "Access Point";
            GwtWifiConfig gwtActiveWifiConfig = ((GwtWifiNetInterfaceConfig) gwtNetInterfaceConfig)
                    .getActiveWifiConfig();
            String currentWifiSsid = null;
            if (gwtActiveWifiConfig != null) {
                currentWifiSsid = gwtActiveWifiConfig.getWirelessSsid();
            }
            if (gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusDisabled
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusUnmanaged
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusL2Only) {
                sb.append("<b>IPv4</b>").append(NL).append(TAB)
                        .append(gwtNetInterfaceConfig.getStatusEnum().getValue());
            } else {
                sb.append("<b>IPv4</b>").append(NL).append(TAB).append(currentAddress).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentSubnetMask).append(NL).append(TAB).append(TAB)
                        .append(MODE).append(gwtNetInterfaceConfig.getStatusEnum().getValue()).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentConfigMode).append(NL).append(TAB).append(TAB)
                        .append("Router Mode: ").append(currentRouterMode).append(NL).append(TAB).append(TAB)
                        .append("Wireless Mode:").append(currentWifiMode).append(NL).append(TAB).append(TAB)
                        .append("SSID: ").append(currentWifiSsid).append(NL);
            }
            return Optional.of(sb.toString());
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.MODEM) {
            String currentModemApn = ((GwtModemInterfaceConfig) gwtNetInterfaceConfig).getApn();
            String name = (gwtNetInterfaceConfig).getName();
            String interfaceName = (gwtNetInterfaceConfig).getInterfaceName();
            if (Objects.nonNull(interfaceName) && !interfaceName.isEmpty()) {
                name = name + " (" + interfaceName + ")";
            }
            if (gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusDisabled
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusUnmanaged
                    || gwtNetInterfaceConfig.getStatusEnum() == GwtNetIfStatus.netIPv4StatusL2Only) {
                sb.append("<b>IPv4</b>").append(NL).append(TAB)
                        .append(gwtNetInterfaceConfig.getStatusEnum().getValue());
            } else {
                sb.append("<b>IPv4</b>").append(NL).append(TAB).append(currentAddress).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentSubnetMask).append(NL).append(TAB).append(TAB)
                        .append(MODE).append(gwtNetInterfaceConfig.getStatusEnum().getValue()).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentConfigMode).append(NL).append(TAB).append(TAB)
                        .append("APN: ").append(currentModemApn).append(NL).append(TAB).append(TAB)
                        .append("Interface: ").append(interfaceName);
            }
            return Optional.of(sb.toString());
        } else {
            return Optional.empty();
        }
    }

    private static Optional<String> getIPv6Status(GwtNetInterfaceConfig gwtNetInterfaceConfig) {
        String currentIPv6Address = gwtNetInterfaceConfig.getIpv6Address();
        String currentIPv6SubnetMask = String.valueOf(gwtNetInterfaceConfig.getIpv6SubnetMask());

        String currentIPv6ConfigMode;
        String currentIPv6ConfigModeString = gwtNetInterfaceConfig.getIpv6ConfigMode();
        if (Objects.nonNull(currentIPv6ConfigModeString)) {
            if (gwtNetInterfaceConfig.getIpv6ConfigMode().equals("netIPv6MethodAuto")) {
                currentIPv6ConfigMode = "Auto";
            } else if (currentIPv6ConfigModeString.equals("netIPv6MethodDhcp")) {
                currentIPv6ConfigMode = "DHCP";
            } else {
                currentIPv6ConfigMode = "Manual";
            }
        } else {
            currentIPv6ConfigMode = "Manual";
        }

        String statusIPv6 = gwtNetInterfaceConfig.getIpv6Status();
        if (Objects.isNull(statusIPv6)) {
            statusIPv6 = "netIPv6StatusDisabled";

        }

        StringBuilder sb = new StringBuilder();
        if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.ETHERNET) {
            if (statusIPv6.equals("netIPv6StatusDisabled") || statusIPv6.equals("netIPv6StatusUnmanaged")
                    || statusIPv6.equals("netIPv6StatusL2Only")) {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(convertIPv6Status(statusIPv6));
            } else {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(currentIPv6Address).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentIPv6SubnetMask).append(NL).append(TAB)
                        .append(TAB).append(MODE).append(convertIPv6Status(statusIPv6)).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentIPv6ConfigMode);
            }
            return Optional.of(sb.toString());
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.WIFI
                && !gwtNetInterfaceConfig.getName().startsWith("mon")) {
            String currentWifiMode = ((GwtWifiNetInterfaceConfig) gwtNetInterfaceConfig)
                    .getWirelessModeEnum() == GwtWifiWirelessMode.netWifiWirelessModeStation ? "Station Mode"
                            : "Access Point";
            GwtWifiConfig gwtActiveWifiConfig = ((GwtWifiNetInterfaceConfig) gwtNetInterfaceConfig)
                    .getActiveWifiConfig();
            String currentWifiSsid = null;
            if (gwtActiveWifiConfig != null) {
                currentWifiSsid = gwtActiveWifiConfig.getWirelessSsid();
            }
            if (statusIPv6.equals("netIPv6StatusDisabled") || statusIPv6.equals("netIPv6StatusUnmanaged")
                    || statusIPv6.equals("netIPv6StatusL2Only")) {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(convertIPv6Status(statusIPv6));
            } else {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(currentIPv6Address).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentIPv6SubnetMask).append(NL).append(TAB)
                        .append(TAB).append(MODE).append(convertIPv6Status(statusIPv6)).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentIPv6ConfigMode).append(NL).append(TAB)
                        .append(TAB).append("Wireless Mode:").append(currentWifiMode).append(NL).append(TAB).append(TAB)
                        .append("SSID: ").append(currentWifiSsid).append(NL);
            }
            return Optional.of(sb.toString());
        } else if (gwtNetInterfaceConfig.getHwTypeEnum() == GwtNetIfType.MODEM) {
            String currentModemApn = ((GwtModemInterfaceConfig) gwtNetInterfaceConfig).getApn();
            String name = (gwtNetInterfaceConfig).getName();
            String interfaceName = (gwtNetInterfaceConfig).getInterfaceName();
            if (Objects.nonNull(interfaceName) && !interfaceName.isEmpty()) {
                name = name + " (" + interfaceName + ")";
            }
            if (statusIPv6.equals("netIPv6StatusDisabled") || statusIPv6.equals("netIPv6StatusUnmanaged")
                    || statusIPv6.equals("netIPv6StatusL2Only")) {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(convertIPv6Status(statusIPv6));
            } else {
                sb.append("<b>IPv6</b>").append(NL).append(TAB).append(currentIPv6Address).append(NL).append(TAB)
                        .append(TAB).append(SUBNET_MASK).append(currentIPv6SubnetMask).append(NL).append(TAB)
                        .append(TAB).append(MODE).append(convertIPv6Status(statusIPv6)).append(NL).append(TAB)
                        .append(TAB).append(IP_ACQUISITION).append(currentIPv6ConfigMode).append(NL).append(TAB)
                        .append(TAB).append("APN: ").append(currentModemApn).append(NL).append(TAB).append(TAB)
                        .append("Interface: ").append(interfaceName);
            }
            return Optional.of(sb.toString());
        } else {
            return Optional.empty();
        }

    }

    private static String convertIPv6Status(String status) {
        if (Objects.isNull(status)) {
            return "netIPv6StatusDisabled";
        }
        switch (status) {
        case "netIPv6StatusDisabled":
            return "Disabled";
        case "netIPv6StatusUnmanaged":
            return "Unmanaged";
        case "netIPv6StatusL2Only":
            return "L2Only";
        case "netIPv6StatusEnabledLAN":
            return "LAN";
        case "netIPv6StatusEnabledWAN":
            return "WAN";
        case "netIPv6StatusUnknown":
            return "Unknown";
        default:
            return "Unknown";
        }

    }

    private List<GwtGroupedNVPair> getPositionStatus() throws GwtKuraException {
        final List<GwtGroupedNVPair> pairs = new ArrayList<>();

        ServiceLocator.applyToServiceOptionally(PositionService.class, positionService -> {
            if (positionService != null) {
                pairs.add(new GwtGroupedNVPair(POSITION_STATUS, "Longitude",
                        Double.toString(Math.toDegrees(positionService.getPosition().getLongitude().getValue()))));
                pairs.add(new GwtGroupedNVPair(POSITION_STATUS, "Latitude",
                        Double.toString(Math.toDegrees(positionService.getPosition().getLatitude().getValue()))));
                pairs.add(new GwtGroupedNVPair(POSITION_STATUS, "Altitude",
                        positionService.getPosition().getAltitude().toString()));
            }
            return null;
        });

        return pairs;
    }
}
