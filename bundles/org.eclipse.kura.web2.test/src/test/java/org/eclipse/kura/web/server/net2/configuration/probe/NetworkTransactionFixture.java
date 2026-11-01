/*******************************************************************************
 * Copyright (c) 2026 YOFC and/or its affiliates and others
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.server.net2.configuration.probe;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.kura.net.transaction.NetworkTransactionException;
import org.eclipse.kura.net.transaction.NetworkTransactionService;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

/** Test-only RPC/UI fixture. Never calls Netplan, UDS or a system command. */
public final class NetworkTransactionFixture implements BundleActivator, NetworkTransactionService {
    private ServiceRegistration<NetworkTransactionService> registration;
    private BigInteger revision = new BigInteger("9007199254740993");
    private String digest = "fixture-source-0";
    private Map<String, Object> confirmed = config("fixture0");
    private Map<String, Object> candidate;
    private Map<String, Object> transaction;
    private int prepares;
    private int confirms;
    private int rollbacks;

    private static Map<String, Object> config(String name) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("interface", name); result.put("dhcp4", false);
        result.put("addresses", List.of("192.0.2.2/24", "192.0.2.3/24"));
        result.put("routes", List.of(Map.of("to", "default", "via", "192.0.2.1", "metric", 73L),
                Map.of("to", "198.51.100.0/24", "via", "192.0.2.8", "metric", 41L)));
        result.put("nameservers", List.of("192.0.2.53", "2001:db8::53", "192.0.2.54"));
        result.put("searchDomains", List.of("example.test")); result.put("optional", true);
        result.put("dhcpMetric", 117L); result.put("mtu", 1500L);
        return result;
    }

    @Override public void start(BundleContext context) throws Exception {
        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put("service.ranking", Integer.MAX_VALUE);
        this.registration = context.registerService(NetworkTransactionService.class, this, properties);
        record();
    }
    @Override public void stop(BundleContext context) { this.registration.unregister(); }

    @Override public synchronized Map<String, Object> getNetworkView() {
        expire();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("schemaVersion", 1L); view.put("revision", this.revision); view.put("sourceDigest", this.digest);
        view.put("interfaces", List.of());
        view.put("configurations", List.of(Map.of("config", new LinkedHashMap<>(this.confirmed), "writable", true),
                Map.of("config", config("fixture-ro0"), "writable", false)));
        if (this.transaction != null) { view.put("transaction", new LinkedHashMap<>(this.transaction)); }
        return view;
    }
    @SuppressWarnings("unchecked")
    @Override public synchronized Map<String, Object> prepareNetworkChange(String requestId, Map<String, Object> change)
            throws NetworkTransactionException {
        this.prepares++;
        if (!this.revision.equals(new BigInteger(change.get("expectedRevision").toString()))
                || !this.digest.equals(change.get("sourceDigest"))) { throw error("CONFLICT"); }
        Map<String, Object> next = (Map<String, Object>) change.get("config");
        if (!"fixture0".equals(next.get("interface"))) { throw error("FORBIDDEN"); }
        if (((Number) next.get("mtu")).intValue() == 1301) { throw error("INVALID_ARGUMENT"); }
        expire();
        if (this.transaction != null && "WAIT_CONFIRM".equals(this.transaction.get("state"))) { throw error("CONFLICT"); }
        this.candidate = new LinkedHashMap<>(next);
        this.transaction = new LinkedHashMap<>();
        this.transaction.put("id", UUID.randomUUID().toString());
        this.transaction.put("state", "WAIT_CONFIRM");
        this.transaction.put("confirmationToken", UUID.randomUUID().toString());
        this.transaction.put("deadlineUnixMs", System.currentTimeMillis() + 120000);
        record();
        if (((Number) next.get("mtu")).intValue() == 1302) { throw error("TIMEOUT"); }
        return new LinkedHashMap<>(this.transaction);
    }
    @Override public synchronized Map<String, Object> getNetworkTransaction(String id) throws NetworkTransactionException {
        expire();
        if (this.transaction == null || !id.equals(this.transaction.get("id"))) { throw error("INVALID_ARGUMENT"); }
        return new LinkedHashMap<>(this.transaction);
    }
    @Override public synchronized Map<String, Object> confirmNetworkChange(String id, String token)
            throws NetworkTransactionException { return action(id, token, true); }
    @Override public synchronized Map<String, Object> rollbackNetworkChange(String id, String token)
            throws NetworkTransactionException { return action(id, token, false); }
    private Map<String, Object> action(String id, String token, boolean confirm) throws NetworkTransactionException {
        expire();
        if (this.transaction == null || !id.equals(this.transaction.get("id"))
                || !token.equals(this.transaction.get("confirmationToken"))) { throw error("FORBIDDEN"); }
        if (!"WAIT_CONFIRM".equals(this.transaction.get("state"))) { throw error("CONFLICT"); }
        if (confirm) {
            this.confirms++; this.confirmed = this.candidate;
            this.revision = this.revision.add(BigInteger.ONE); this.digest = "fixture-source-" + this.confirms;
        } else { this.rollbacks++; }
        this.transaction.put("state", confirm ? "COMMITTED" : "ROLLED_BACK");
        record();
        return new LinkedHashMap<>(this.transaction);
    }
    private void expire() {
        if (this.transaction != null && "WAIT_CONFIRM".equals(this.transaction.get("state"))
                && ((Number) this.transaction.get("deadlineUnixMs")).longValue() <= System.currentTimeMillis()) {
            this.transaction.put("state", "ROLLED_BACK"); record();
        }
    }
    private void record() {
        try {
            // Deliberately exclude receipts/tokens from this test evidence.
            List<String> lines = new ArrayList<>();
            lines.add("testOnly=true"); lines.add("systemNetworkWrites=0");
            lines.add("prepares=" + this.prepares); lines.add("confirms=" + this.confirms);
            lines.add("rollbacks=" + this.rollbacks); lines.add("revision=" + this.revision);
            lines.add("state=" + (this.transaction == null ? "NONE" : this.transaction.get("state")));
            lines.add("confirmed=" + this.confirmed); lines.add("candidate=" + this.candidate);
            Files.write(Path.of(System.getProperty("kura.network.gwt.fixture.output")), lines);
        } catch (Exception e) { throw new IllegalStateException("Cannot record test fixture evidence", e); }
    }
    private static NetworkTransactionException error(String code) { return new NetworkTransactionException(code, ""); }
}
