package org.eclipse.kura.web.server.net2.configuration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.kura.net.transaction.NetworkTransactionException;
import org.eclipse.kura.net.transaction.NetworkTransactionService;
import org.eclipse.kura.web.shared.model.GwtNetIfType;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetworkTransaction;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NetplanNetworkEditTest {
    private Map<String, Object> config() {
        Map<String, Object> result = new HashMap<>();
        result.put("interface", "eth0"); result.put("dhcp4", false);
        result.put("addresses", new ArrayList<>(List.of("192.0.2.2/24", "192.0.2.3/24")));
        result.put("routes", new ArrayList<>(List.of(new HashMap<>(Map.of("to", "default", "via", "192.0.2.1", "metric", 73L)),
                new HashMap<>(Map.of("to", "198.51.100.0/24", "via", "192.0.2.8", "metric", 41L)))));
        result.put("nameservers", new ArrayList<>(List.of("192.0.2.53", "2001:db8::53", "192.0.2.54")));
        result.put("searchDomains", new ArrayList<>(List.of("example.test")));
        result.put("mtu", 1500L); result.put("optional", true); result.put("dhcpMetric", 117L);
        return result;
    }
    private Map<String, Object> view(Map<String, Object> config) {
        return new HashMap<>(Map.of("schemaVersion", 1L, "revision", new BigInteger("9007199254740993"),
                "sourceDigest", "edit-time-digest", "configurations", List.of(Map.of("config", config, "writable", true)),
                "interfaces", List.of()));
    }
    private NetplanNetworkEdit edit(Map<String, Object> config) {
        return new NetplanNetworkEdit(view(config), Map.of("config", config, "writable", true));
    }
    @SuppressWarnings("unchecked") private Map<String, Object> candidate(NetplanNetworkEdit edit, GwtNetInterfaceConfig model)
            throws Exception { return (Map<String, Object>) edit.change(model, 60).get("config"); }

    @Test void unchangedFormRetainsFullCanonicalConfigAndExactEditRevision() throws Exception {
        Map<String, Object> config = config(); NetplanNetworkEdit edit = edit(config);
        Map<String, Object> change = edit.change(edit.model(), 60);
        assertEquals(config, change.get("config"));
        assertEquals(new BigInteger("9007199254740993"), change.get("expectedRevision"));
        assertEquals("edit-time-digest", change.get("sourceDigest"));
        assertEquals(60, change.get("confirmSeconds"));
    }
    @Test void changingPrimaryAddressPreservesAdditionalAddressesAndAllOtherFields() throws Exception {
        Map<String, Object> config = config(); NetplanNetworkEdit edit = edit(config);
        GwtNetInterfaceConfig model = edit.model(); model.setIpAddress("192.0.2.7"); model.setSubnetMask("255.255.255.128");
        Map<String, Object> expected = new HashMap<>(config);
        expected.put("addresses", List.of("192.0.2.7/25", "192.0.2.3/24"));
        assertEquals(expected, candidate(edit, model));
        assertEquals(List.of("192.0.2.2/24", "192.0.2.3/24"), config.get("addresses"));
    }
    @Test void gatewayEditRetainsDefaultMetricAndEveryNonDefaultRoute() throws Exception {
        NetplanNetworkEdit edit = edit(config()); GwtNetInterfaceConfig model = edit.model();
        model.setGateway("192.0.2.9");
        assertEquals(List.of(Map.of("to", "default", "via", "192.0.2.9", "metric", 73L),
                Map.of("to", "198.51.100.0/24", "via", "192.0.2.8", "metric", 41L)), candidate(edit, model).get("routes"));
    }
    @Test void dnsEditPreservesIpv6ServersInTheirRelativePosition() throws Exception {
        NetplanNetworkEdit edit = edit(config()); GwtNetInterfaceConfig model = edit.model();
        model.setDnsServers("198.51.100.53\n198.51.100.54,198.51.100.55");
        assertEquals(List.of("198.51.100.53", "2001:db8::53", "198.51.100.54", "198.51.100.55"),
                candidate(edit, model).get("nameservers"));
    }
    @Test void emptyGatewayAndDnsRemoveOnlyTheDisplayedIpv4Values() throws Exception {
        NetplanNetworkEdit edit = edit(config()); GwtNetInterfaceConfig model = edit.model();
        model.setGateway(""); model.setDnsServers("");
        Map<String, Object> candidate = candidate(edit, model);
        assertEquals(List.of(Map.of("to", "198.51.100.0/24", "via", "192.0.2.8", "metric", 41L)), candidate.get("routes"));
        assertEquals(List.of("2001:db8::53"), candidate.get("nameservers"));
    }
    @Test void dhcpAndMtuChangesDoNotRewriteAddressesSearchOrMetrics() throws Exception {
        Map<String, Object> original = config(); NetplanNetworkEdit edit = edit(original);
        GwtNetInterfaceConfig model = edit.model(); model.setConfigMode("netIPv4ConfigModeDHCP"); model.setMtu(1450);
        Map<String, Object> expected = new HashMap<>(original); expected.put("dhcp4", true); expected.put("mtu", 1450L);
        assertEquals(expected, candidate(edit, model));
    }
    @Test void staticInterfaceWithoutGatewayOrDnsCanChangeOnlyMtu() throws Exception {
        Map<String, Object> original = config();
        original.put("routes", List.of());
        original.put("nameservers", List.of());
        NetplanNetworkEdit edit = edit(original);
        GwtNetInterfaceConfig model = edit.model();
        assertTrue(model.getGateway() == null || model.getGateway().isEmpty());
        assertTrue(model.getDnsServers() == null || model.getDnsServers().isEmpty());
        model.setMtu(1390);
        Map<String, Object> expected = new HashMap<>(original);
        expected.put("mtu", 1390L);
        assertEquals(expected, candidate(edit, model));
        assertEquals(1500L, original.get("mtu"));
    }
    @Test void baselineAndReturnedModelsAreDetachedFromCallerMutations() throws Exception {
        Map<String, Object> source = config(); NetplanNetworkEdit edit = edit(source);
        source.put("optional", false); GwtNetInterfaceConfig model = edit.model(); model.setGateway("192.0.2.9");
        assertTrue((Boolean) candidate(edit, edit.model()).get("optional"));
        assertEquals("192.0.2.1", edit.model().getGateway());
        candidate(edit, edit.model()).put("optional", false);
        assertTrue((Boolean) candidate(edit, edit.model()).get("optional"));
    }
    @Test void unsupportedLegacyChangesAreRejectedInsteadOfIgnored() throws Exception {
        NetplanNetworkEdit edit = edit(config());
        for (String key : List.of("ipv6.address", "promisc", "priority", "status", "netplan.sourceDigest", "unknown")) {
            GwtNetInterfaceConfig model = edit.model(); model.set(key, "changed");
            assertEquals("UNSUPPORTED", assertThrows(NetworkTransactionException.class, () -> edit.change(model, 60)).getCode());
        }
    }
    @Test void invalidMaskHostnamesAndAmbiguousDefaultRoutesAreRejected() throws Exception {
        NetplanNetworkEdit edit = edit(config()); GwtNetInterfaceConfig invalidMask = edit.model();
        invalidMask.setSubnetMask("255.0.255.0");
        assertEquals("INVALID_ARGUMENT", assertThrows(NetworkTransactionException.class, () -> edit.change(invalidMask, 60)).getCode());
        GwtNetInterfaceConfig hostname = edit.model(); hostname.setGateway("example.test");
        assertEquals("INVALID_ARGUMENT", assertThrows(NetworkTransactionException.class, () -> edit.change(hostname, 60)).getCode());
        Map<String, Object> config = config(); config.put("routes", List.of(Map.of("to", "default", "via", "192.0.2.1", "metric", 1L),
                Map.of("to", "0.0.0.0/0", "via", "192.0.2.8", "metric", 2L)));
        NetplanNetworkEdit ambiguous = edit(config); GwtNetInterfaceConfig changed = ambiguous.model(); changed.setGateway("192.0.2.9");
        assertEquals("UNSUPPORTED", assertThrows(NetworkTransactionException.class, () -> ambiguous.change(changed, 60)).getCode());
        assertEquals(config, candidate(ambiguous, ambiguous.model()));
    }
    @Test void undelegatedOrUnrepresentableSourcesNeverBecomeWritable() {
        Map<String, Object> config = config();
        for (Map<String, Object> entry : List.of(Map.of("config", config, "writable", false), Map.<String, Object>of("interface", "eth0", "writable", false))) {
            NetplanNetworkEdit edit = new NetplanNetworkEdit(view(config), entry);
            assertEquals(false, edit.model().get(NetplanNetworkEdit.WRITABLE));
            assertEquals("FORBIDDEN", assertThrows(NetworkTransactionException.class, () -> edit.change(edit.model(), 60)).getCode());
        }
    }
    @Test void configuredAndObservedWiredInterfacesExposeTheirHardwareType() throws Exception {
        NetworkTransactionService service = mock(NetworkTransactionService.class);
        Map<String, Object> view = view(config());
        view.put("interfaces", List.of(Map.of("name", "eth0", "wired", true),
                Map.of("name", "eth1", "wired", true), Map.of("name", "wlan0", "wired", false)));
        when(service.getNetworkView()).thenReturn(view);
        List<GwtNetInterfaceConfig> models = new NetplanNetworkSession().interfaces(service);
        assertEquals(2, models.size());
        assertEquals(List.of("eth0", "eth1"), List.of(models.get(0).getName(), models.get(1).getName()));
        for (GwtNetInterfaceConfig model : models) {
            assertEquals(GwtNetIfType.ETHERNET.name(), model.getHwType());
            assertEquals(GwtNetIfType.ETHERNET, model.getHwTypeEnum());
        }
        assertEquals(false, models.get(1).get(NetplanNetworkEdit.WRITABLE));
    }
    @Test void onlyWaitingTransactionsCountDownAndTerminalStatesDiscardControlTokens() throws Exception {
        NetworkTransactionService service = mock(NetworkTransactionService.class);
        Map<String, Object> view = view(config());
        when(service.getNetworkView()).thenReturn(view);
        for (String state : List.of("PREPARING", "APPLYING", "ROLLING_BACK", "COMMITTED", "ROLLED_BACK", "FAILED")) {
            Map<String, Object> receipt = new HashMap<>(Map.of("id", "tx-1", "state", "WAIT_CONFIRM",
                    "confirmationToken", "private-token", "deadlineUnixMs", System.currentTimeMillis() + 60000));
            when(service.prepareNetworkChange(anyString(), anyMap())).thenReturn(receipt);
            NetplanNetworkSession session = new NetplanNetworkSession();
            GwtNetInterfaceConfig model = session.interfaces(service).get(0);
            GwtNetworkTransaction waiting = session.prepare(service, "request-1", model, 60);
            assertTrue(waiting.getRemainingSeconds() > 0 && waiting.getRemainingSeconds() <= 60);
            receipt.put("state", state);
            view.put("transaction", receipt);
            GwtNetworkTransaction projected = session.current(service);
            assertEquals(0, projected.getRemainingSeconds(), state);
            assertFalse(projected.isControllable(), state);
            if (List.of("COMMITTED", "ROLLED_BACK", "FAILED").contains(state)) {
                assertEquals("FORBIDDEN", assertThrows(NetworkTransactionException.class,
                        () -> session.action(service, "tx-1", true)).getCode());
            }
        }
        verify(service, never()).confirmNetworkChange(anyString(), anyString());
    }
    @Test void facadeUsesCapturedBaselineMakesOneWriteAndKeepsTokenOnlyInCreatingSession() throws Exception {
        NetworkTransactionService service = mock(NetworkTransactionService.class);
        Map<String, Object> view = view(config()); when(service.getNetworkView()).thenReturn(view);
        Map<String, Object> receipt = Map.of("id", "tx-1", "state", "WAIT_CONFIRM", "confirmationToken", "private-token",
                "deadlineUnixMs", System.currentTimeMillis()+60000);
        when(service.prepareNetworkChange(anyString(), anyMap())).thenReturn(receipt);
        NetplanNetworkSession session = new NetplanNetworkSession(); GwtNetInterfaceConfig model = session.interfaces(service).get(0);
        view.put("revision", 99L); view.put("sourceDigest", "newer"); model.setMtu(1400);
        GwtNetworkTransaction projected = session.prepare(service, "request-1", model, 60);
        assertTrue(projected.isControllable()); assertFalse(projected.getProperties().containsValue("private-token"));
        assertTrue(projected.getRemainingSeconds() > 0 && projected.getRemainingSeconds() <= 60);
        ArgumentCaptor<Map<String, Object>> sent = ArgumentCaptor.forClass(Map.class);
        verify(service,times(1)).prepareNetworkChange(eq("request-1"),sent.capture());
        assertEquals(new BigInteger("9007199254740993"), sent.getValue().get("expectedRevision"));
        assertEquals("edit-time-digest", sent.getValue().get("sourceDigest"));
        NetplanNetworkSession other = new NetplanNetworkSession(); view.put("transaction", receipt);
        assertFalse(other.current(service).isControllable());
        assertEquals("FORBIDDEN", assertThrows(NetworkTransactionException.class, () -> other.action(service,"tx-1",true)).getCode());
        when(service.confirmNetworkChange("tx-1","private-token")).thenReturn(Map.of("id","tx-1","state","COMMITTED"));
        assertEquals("COMMITTED",session.action(service,"tx-1",true).getState());
        assertEquals("FORBIDDEN", assertThrows(NetworkTransactionException.class, () -> session.action(service,"tx-1",true)).getCode());
    }
    @Test void lostPrepareReplyIsNotRetriedAndOtherSessionCannotSubmitAnEditId() throws Exception {
        NetworkTransactionService service = mock(NetworkTransactionService.class); when(service.getNetworkView()).thenReturn(view(config()));
        NetplanNetworkSession first = new NetplanNetworkSession(); GwtNetInterfaceConfig model = first.interfaces(service).get(0);
        NetplanNetworkSession other = new NetplanNetworkSession();
        assertEquals("CONFLICT", assertThrows(NetworkTransactionException.class, () -> other.prepare(service,"r",model,60)).getCode());
        when(service.prepareNetworkChange(anyString(),anyMap())).thenThrow(new NetworkTransactionException("TIMEOUT","r"));
        assertEquals("TIMEOUT",assertThrows(NetworkTransactionException.class,()->first.prepare(service,"r",model,60)).getCode());
        verify(service,times(1)).prepareNetworkChange(eq("r"),anyMap());
    }
    @Test void internalStatusReadNeedsNoHttpSessionButTransactionControlDoes() throws Exception {
        NetworkTransactionService service = mock(NetworkTransactionService.class);
        when(service.getNetworkView()).thenReturn(view(config()));
        org.eclipse.kura.web.server.GwtNetworkServiceImpl servlet = new org.eclipse.kura.web.server.GwtNetworkServiceImpl() {
            @Override protected NetworkTransactionService networkTransactions() { return service; }
        };
        String previous = System.getProperty("kura.networking.provider");
        System.setProperty("kura.networking.provider", "netplan");
        try {
            assertEquals("eth0", servlet.findNetInterfaceConfigurations(false).get(0).getName());
            assertEquals("FORBIDDEN", assertThrows(org.eclipse.kura.web.shared.GwtKuraException.class,
                    servlet::findNetworkTransaction).getMessage());
            verify(service, times(1)).getNetworkView();
            verify(service, never()).prepareNetworkChange(anyString(), anyMap());
        } finally {
            if (previous == null) { System.clearProperty("kura.networking.provider"); }
            else { System.setProperty("kura.networking.provider", previous); }
        }
    }

}
