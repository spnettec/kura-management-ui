/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.io.Serializable;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.eclipse.kura.net.firewall.FirewallConfiguration;
import org.eclipse.kura.net.firewall.transaction.FirewallSnapshot;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionException;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionService;
import org.eclipse.kura.web.shared.model.*;

/** One authenticated HTTP session. Browser drafts never replace each other's baseline. */
public final class FirewallSession implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final int MAX_EDITS = 64;
    private static final int MAX_REQUESTS = 16;
    private static final long EDIT_TTL = 600000;
    private final String ownerKey = secret();
    private final Map<String, Edit> edits = new LinkedHashMap<>();
    private final Map<String, Pending> requests = new LinkedHashMap<>();
    private String latest;
    private static final class Edit implements Serializable {
        private static final long serialVersionUID = 1L;
        final long created = System.currentTimeMillis();
        final Map<String, Object> view;
        final boolean writable;
        Edit(Map<String, Object> view, boolean writable) { this.view = view; this.writable = writable; }
    }
    private static final class Pending implements Serializable {
        private static final long serialVersionUID = 1L;
        final String requestId;
        final Map<String, Object> change;
        String id;
        String token;
        boolean actionAvailable;
        String state = "UNKNOWN";
        String error;
        Pending(String requestId, Map<String, Object> change) { this.requestId = requestId; this.change = change; }
    }
    private static String secret() {
        byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
        StringBuilder value = new StringBuilder();
        for (byte b : bytes) { value.append(String.format("%02x", b & 255)); }
        return value.toString();
    }
    public synchronized GwtFirewallEdit read(FirewallTransactionService service) throws FirewallTransactionException {
        FirewallSnapshot snapshot = service.getFirewallSnapshot();
        Map<String, Object> view = copy(snapshot.getView());
        prune();
        boolean projectable = Boolean.TRUE.equals(view.get("projectable"));
        boolean writable = projectable && Boolean.TRUE.equals(view.get("writeEnabled"))
                && !activeTransaction(view.get("transaction")) && this.requests.values().stream().noneMatch(p -> active(p.state));
        String editId = UUID.randomUUID().toString(); this.edits.put(editId, new Edit(view, writable));
        while (this.edits.size() > MAX_EDITS) { this.edits.remove(this.edits.keySet().iterator().next()); }
        GwtFirewallEdit result = new GwtFirewallEdit(); result.setEditId(editId);
        result.setRevision(String.valueOf(view.get("revision"))); result.setWritable(writable); result.setProjectable(projectable);
        Object transaction = view.get("transaction");
        if (transaction != null) { result.setTransaction(project(map(transaction), null)); }
        if (projectable) {
            fill(result, snapshot.getIpv4(), false, map(view.get("candidate")));
            fill(result, snapshot.getIpv6(), true, map(view.get("candidate")));
        }
        return result;
    }
    private static void fill(GwtFirewallEdit result, FirewallConfiguration config, boolean v6, Map<String, Object> candidate) {
        List<GwtFirewallOpenPortEntry> open = new ArrayList<>();
        for (int i = 0; i < config.getOpenPortConfigs().size(); i++) {
            GwtFirewallOpenPortEntry row = GwtNetworkServiceImpl.convertToGwtFirewallOpenPortEntry(config.getOpenPortConfigs().get(i));
            row.setAgentRuleKey(String.valueOf(i)); open.add(row);
        }
        List<GwtFirewallPortForwardEntry> forward = new ArrayList<>();
        for (int i = 0; i < config.getPortForwardConfigs().size(); i++) {
            GwtFirewallPortForwardEntry row = GwtNetworkServiceImpl.convertToGwtFirewallPortForwardEntry(config.getPortForwardConfigs().get(i));
            row.setAgentRuleKey(String.valueOf(i)); forward.add(row);
        }
        List<GwtFirewallNatEntry> nat = new ArrayList<>();
        List<Map<String, Object>> originals = familyRows(candidate, "nat", v6, false);
        for (int i = 0; i < config.getNatConfigs().size(); i++) {
            GwtFirewallNatEntry row = GwtNetworkServiceImpl.convertToGwtFirewallNatEntry(config.getNatConfigs().get(i));
            row.setAgentRuleKey(String.valueOf(i)); nat.add(row);
        }
        if (nat.size() != originals.size()) { throw new IllegalArgumentException("PROTOCOL_MISMATCH"); }
        Map<String, Object> policy = map(candidate.get(v6 ? "ipv6" : "ipv4"));
        if (v6) {
            result.setOpen6(open); result.setForward6(forward); result.setNat6(nat);
            result.setInput6((String) policy.get("inputPolicy")); result.setForwardPolicy6((String) policy.get("forwardPolicy"));
            result.setOutputPolicy6((String) policy.get("outputPolicy"));
            result.setIcmp6(Boolean.TRUE.equals(policy.get("allowIcmp")));
        } else {
            result.setOpen4(open); result.setForward4(forward); result.setNat4(nat);
            result.setInput4((String) policy.get("inputPolicy")); result.setForwardPolicy4((String) policy.get("forwardPolicy"));
            result.setOutputPolicy4((String) policy.get("outputPolicy"));
            result.setIcmp4(Boolean.TRUE.equals(policy.get("allowIcmp")));
        }
    }
    public synchronized GwtNetworkTransaction prepare(FirewallTransactionService service, String requestId, GwtFirewallChange edited) {
        Map<String, Object> change;
        try {
            if (requestId == null || !requestId.matches("[A-Za-z0-9_.:-]{1,64}") || edited == null) { throw error("INVALID_ARGUMENT"); }
            if (this.requests.containsKey(requestId) || this.requests.values().stream().anyMatch(p -> active(p.state))) { throw error("CONFLICT"); }
            prune(); Edit baseline = this.edits.get(edited.getEditId());
            if (baseline == null) { throw error("CONFLICT"); }
            if (!baseline.writable) { throw error("FORBIDDEN"); }
            change = change(baseline.view, edited);
        } catch (FirewallTransactionException e) { return rejected(requestId, e.getCode()); }
        catch (RuntimeException e) { return rejected(requestId, "INVALID_ARGUMENT"); }
        change.put("ownerKey", this.ownerKey);
        // Consume every older edit, including another browser panel's edit. A
        // delayed old request cannot apply after a later transaction rolled back.
        this.edits.clear();
        Pending pending = new Pending(requestId, change); this.requests.put(requestId, pending); this.latest = requestId;
        trimRequests();
        try { return accept(service.prepareFirewallChange(requestId, copy(change)), pending); }
        catch (FirewallTransactionException e) {
            pending.error = e.getCode();
            // The prepare contract emits INVALID_ARGUMENT only before durable
            // preparation. Other errors can follow a partially applied write.
            if ("INVALID_ARGUMENT".equals(e.getCode())) { pending.state = "REJECTED"; return rejected(requestId, e.getCode()); }
            return unknown(pending);
        }
        catch (RuntimeException e) { pending.error = "PROTOCOL_MISMATCH"; return unknown(pending); }
    }
    public synchronized GwtNetworkTransaction current(FirewallTransactionService service, String originalRequestId)
            throws FirewallTransactionException {
        String requestId = originalRequestId == null ? this.latest : originalRequestId;
        if (requestId != null) {
            Pending pending = this.requests.get(requestId);
            if (pending == null) { return rejectedUnknown(requestId); }
            if ("REJECTED".equals(pending.state)) { return rejected(pending.requestId, pending.error); }
            try { return accept(service.getFirewallOutcome(pending.requestId, copy(pending.change)), pending); }
            catch (FirewallTransactionException e) { pending.error = e.getCode(); return unknown(pending); }
            catch (RuntimeException e) { pending.error = "PROTOCOL_MISMATCH"; return unknown(pending); }
        }
        Object transaction = service.getFirewallView().get("transaction");
        return transaction == null ? null : project(map(transaction), null);
    }
    public synchronized GwtNetworkTransaction action(FirewallTransactionService service, String id, boolean confirm)
            throws FirewallTransactionException {
        Pending pending = this.latest == null ? null : this.requests.get(this.latest);
        if (pending == null || id == null || !id.equals(pending.id) || pending.token == null || !pending.actionAvailable
                || !Set.of("WAIT_CONFIRM", "PREPARED").contains(pending.state)
                || (confirm && !"WAIT_CONFIRM".equals(pending.state))) { throw error("FORBIDDEN"); }
        String token = pending.token;
        pending.token = null;
        pending.actionAvailable = false;
        pending.state = "UNKNOWN"; // Includes a lost confirmation/rollback reply.
        try {
            Map<String, Object> result = confirm ? service.confirmFirewallChange(id, this.ownerKey, token)
                    : service.rollbackFirewallChange(id, this.ownerKey, token);
            return accept(result, pending);
        } catch (FirewallTransactionException e) { pending.error = e.getCode(); return unknown(pending); }
        catch (RuntimeException e) { pending.error = "PROTOCOL_MISMATCH"; return unknown(pending); }
    }
    private static GwtNetworkTransaction accept(Map<String, Object> value, Pending pending) throws FirewallTransactionException {
        if (!pending.requestId.equals(value.get("requestId")) || !(value.get("id") instanceof String)
                || !(value.get("state") instanceof String)) { throw error("PROTOCOL_MISMATCH"); }
        String id = (String) value.get("id");
        if (pending.id != null && !pending.id.equals(id)) { throw error("PROTOCOL_MISMATCH"); }
        String state = (String) value.get("state");
        if (!Set.of("PREPARED", "APPLYING", "WAIT_CONFIRM", "CONFIRMING", "COMMITTED", "ROLLING_BACK", "ROLLED_BACK", "RECOVERY_REQUIRED").contains(state)) {
            throw error("PROTOCOL_MISMATCH");
        }
        if (pending.id == null) {
            // Only the first associated receipt can grant the right to send an action.
            pending.actionAvailable = true;
        } else if (!pending.actionAvailable && ("WAIT_CONFIRM".equals(state) || "PREPARED".equals(state))) {
            // A pre-action receipt cannot resolve an already dispatched confirmation or rollback.
            return unknown(pending);
        }
        pending.id = id; pending.state = state; pending.error = null;
        if (pending.actionAvailable && value.get("confirmationToken") instanceof String) { pending.token = (String) value.get("confirmationToken"); }
        if (!active(state)) { pending.token = null; pending.actionAvailable = false; }
        return project(value, pending);
    }
    private static GwtNetworkTransaction project(Map<String, Object> value, Pending pending) throws FirewallTransactionException {
        if (!(value.get("id") instanceof String) || !(value.get("state") instanceof String)) { throw error("PROTOCOL_MISMATCH"); }
        String state = (String) value.get("state"); GwtNetworkTransaction result = new GwtNetworkTransaction();
        result.set("id", (String) value.get("id")); result.set("state", state);
        result.set("requestId", pending == null ? null : pending.requestId);
        Object deadline = value.get("deadlineUnixMs");
        long seconds = "WAIT_CONFIRM".equals(state) && deadline instanceof Number
                ? Math.max(0, (((Number) deadline).longValue() - System.currentTimeMillis() + 999) / 1000) : 0;
        result.set("remainingSeconds", (int) Math.min(300, seconds));
        boolean owned = pending != null && pending.token != null;
        result.set("controllable", owned && "WAIT_CONFIRM".equals(state) && seconds > 0);
        result.set("canRollback", owned && Set.of("PREPARED", "WAIT_CONFIRM").contains(state));
        return result;
    }
    private static GwtNetworkTransaction rejected(String id, String code) {
        GwtNetworkTransaction result = rejectedUnknown(id); result.set("state", "REJECTED"); result.set("errorCode", code); return result;
    }
    private static GwtNetworkTransaction rejectedUnknown(String id) {
        GwtNetworkTransaction result = new GwtNetworkTransaction(); result.set("id", id == null ? "unknown" : id);
        result.set("requestId", id); result.set("state", "UNKNOWN"); result.set("controllable", false); result.set("canRollback", false); return result;
    }
    private static GwtNetworkTransaction unknown(Pending pending) {
        pending.state = "UNKNOWN"; GwtNetworkTransaction result = rejectedUnknown(pending.requestId);
        result.set("id", pending.id == null ? pending.requestId : pending.id); result.set("errorCode", pending.error); return result;
    }
    private static Map<String, Object> change(Map<String, Object> view, GwtFirewallChange edited) throws FirewallTransactionException {
        if (edited.getConfirmSeconds() < 30 || edited.getConfirmSeconds() > 300) { throw error("INVALID_ARGUMENT"); }
        String category = edited.getCategory();
        if (!Set.of("open4", "open6", "forward4", "forward6", "nat4", "nat6", "policies").contains(category)) { throw error("INVALID_ARGUMENT"); }
        Map<String, Object> candidate = copy(map(view.get("candidate")));
        boolean policy = "policies".equals(category); boolean v6 = category.endsWith("6");
        if (policy) {
            if (edited.getOpen() != null || edited.getForward() != null || edited.getNat() != null) { throw error("INVALID_ARGUMENT"); }
            String version = String.valueOf(candidate.get("schemaVersion"));
            if (!Set.of("3", "4").contains(version)) { throw error("INVALID_ARGUMENT"); }
            candidate.put("ipv4", policy(edited.getInput4(), edited.getForwardPolicy4(), edited.getOutputPolicy4(), edited.isIcmp4(), "4".equals(version)));
            candidate.put("ipv6", policy(edited.getInput6(), edited.getForwardPolicy6(), edited.getOutputPolicy6(), edited.isIcmp6(), "4".equals(version)));
        } else {
            if (edited.getInput4() != null || edited.getForwardPolicy4() != null || edited.getInput6() != null
                    || edited.getForwardPolicy6() != null || edited.getOutputPolicy4() != null || edited.getOutputPolicy6() != null
                    || edited.isIcmp4() || edited.isIcmp6()) { throw error("INVALID_ARGUMENT"); }
            String key = category.startsWith("open") ? "input" : category.startsWith("forward") ? "portForward" : "nat";
            List<Map<String, Object>> replacement = new ArrayList<>(); List<String> keys = new ArrayList<>();
            if ("input".equals(key)) {
                if (edited.getOpen() == null || edited.getForward() != null || edited.getNat() != null) { throw error("INVALID_ARGUMENT"); }
                if (edited.getOpen().size() > 256) { throw error("RESOURCE_EXHAUSTED"); }
                for (GwtFirewallOpenPortEntry row : edited.getOpen()) { replacement.add(open(row, v6)); keys.add(row.getAgentRuleKey()); }
            } else if ("portForward".equals(key)) {
                if (edited.getForward() == null || edited.getOpen() != null || edited.getNat() != null) { throw error("INVALID_ARGUMENT"); }
                if (edited.getForward().size() > 256) { throw error("RESOURCE_EXHAUSTED"); }
                for (GwtFirewallPortForwardEntry row : edited.getForward()) { replacement.add(forward(row, v6)); keys.add(row.getAgentRuleKey()); }
            } else {
                if (edited.getNat() == null || edited.getOpen() != null || edited.getForward() != null) { throw error("INVALID_ARGUMENT"); }
                List<Map<String, Object>> originals = familyRows(candidate, "nat", v6, false);
                if (edited.getNat().size() > 256) { throw error("RESOURCE_EXHAUSTED"); }
                for (GwtFirewallNatEntry row : edited.getNat()) { replacement.add(nat(row, v6, originals)); keys.add(row.getAgentRuleKey()); }
            }
            candidate.put(key, replace(candidate, key, v6, replacement, keys));
        }
        int size = list(candidate.get("input")).size() + list(candidate.get("portForward")).size() + list(candidate.get("nat")).size();
        if (size > 256) { throw error("RESOURCE_EXHAUSTED"); }
        Map<String, Object> change = new LinkedHashMap<>(); change.put("expectedRevision", view.get("revision"));
        change.put("sourceDigest", view.get("sourceDigest")); change.put("confirmSeconds", edited.getConfirmSeconds()); change.put("candidate", candidate); return change;
    }
    private static List<Object> replace(Map<String, Object> candidate, String key, boolean v6,
            List<Map<String, Object>> replacement, List<String> keys) {
        int originalCount = 0;
        for (Object value : list(candidate.get(key))) {
            Map<String, Object> row = map(value);
            if (family(v6).equals(row.get("family")) && !("nat".equals(key) && Boolean.TRUE.equals(row.get("automatic")))) { originalCount++; }
        }
        Map<Integer, Map<String, Object>> retained = new LinkedHashMap<>(); List<Map<String, Object>> fresh = new ArrayList<>();
        for (int i = 0; i < replacement.size(); i++) {
            String id = keys.get(i);
            if (id == null) { fresh.add(replacement.get(i)); }
            else {
                int index = Integer.parseInt(id);
                if (index < 0 || index >= originalCount || retained.put(index, replacement.get(i)) != null) { throw new IllegalArgumentException(); }
            }
        }
        List<Object> result = new ArrayList<>(); int index = 0; boolean inserted = false;
        for (Object value : list(candidate.get(key))) {
            Map<String, Object> row = map(value); boolean target = family(v6).equals(row.get("family"));
            boolean automatic = "nat".equals(key) && Boolean.TRUE.equals(row.get("automatic"));
            if (target && automatic && !inserted) { result.addAll(fresh); inserted = true; }
            if (target && !automatic) {
                if (retained.containsKey(index)) { result.add(retained.get(index)); }
                index++;
                if (index == originalCount && !inserted) { result.addAll(fresh); inserted = true; }
            } else { result.add(row); }
        }
        if (!inserted) { result.addAll(fresh); }
        return result;
    }
    private static Map<String, Object> policy(String input, String forward, String output, boolean icmp, boolean exact) throws FirewallTransactionException {
        if (!Set.of("accept", "drop").contains(input) || !Set.of("accept", "drop").contains(forward)) { throw error("INVALID_ARGUMENT"); }
        if (exact ? output == null || !Set.of("accept", "drop").contains(output) : output != null) { throw error("INVALID_ARGUMENT"); }
        Map<String, Object> result = new LinkedHashMap<>(Map.of("inputPolicy", input, "forwardPolicy", forward, "allowIcmp", icmp));
        if (exact) { result.put("outputPolicy", output); }
        return result;
    }
    private static Map<String, Object> open(GwtFirewallOpenPortEntry entry, boolean v6) {
        Map<String, Object> row = row(v6); row.put("protocol", entry.getProtocol()); row.put("ports", ports(entry.getPortRange()));
        optional(row, "source", entry.getPermittedNetwork()); optional(row, "inputInterface", entry.getPermittedInterfaceName());
        optional(row, "excludedInterface", entry.getUnpermittedInterfaceName()); optional(row, "sourceMac", entry.getPermittedMAC());
        optionalPorts(row, entry.getSourcePortRange()); return row;
    }
    private static Map<String, Object> forward(GwtFirewallPortForwardEntry entry, boolean v6) {
        Map<String, Object> row = row(v6); row.put("protocol", entry.getProtocol());
        row.put("inputInterface", entry.getInboundInterface()); row.put("outputInterface", entry.getOutboundInterface());
        row.put("address", entry.getAddress()); row.put("inPort", entry.getInPort()); row.put("outPort", entry.getOutPort());
        row.put("masquerade", yes(entry.getMasquerade())); optional(row, "source", entry.getPermittedNetwork());
        optional(row, "sourceMac", entry.getPermittedMAC()); optionalPorts(row, entry.getSourcePortRange()); return row;
    }
    private static Map<String, Object> nat(GwtFirewallNatEntry entry, boolean v6, List<Map<String, Object>> originals) {
        Map<String, Object> row = row(v6); row.put("inputInterface", entry.getInInterface()); row.put("outputInterface", entry.getOutInterface());
        String protocol = entry.getProtocol(); row.put("protocol", protocol == null || protocol.isEmpty() ? null
                : protocol.matches("[0-9]{1,3}") ? Integer.valueOf(protocol) : protocol);
        row.put("masquerade", yes(entry.getMasquerade())); row.put("automatic", false);
        Object type = null;
        if (entry.getAgentRuleKey() != null) { type = originals.get(Integer.parseInt(entry.getAgentRuleKey())).get("ruleType"); }
        row.put("ruleType", type); optional(row, "source", entry.getSourceNetwork()); optional(row, "destination", entry.getDestinationNetwork()); return row;
    }
    private static boolean yes(String value) { if (!"yes".equals(value) && !"no".equals(value)) { throw new IllegalArgumentException(); } return "yes".equals(value); }
    private static Map<String, Object> ports(String value) {
        if (value == null || !value.matches("[0-9]{1,5}(:[0-9]{1,5})?")) { throw new IllegalArgumentException(); }
        String[] parts = value.split(":"); int first = Integer.parseInt(parts[0]); int last = Integer.parseInt(parts[parts.length - 1]);
        if (first < 1 || last < first || last > 65535) { throw new IllegalArgumentException(); }
        return new LinkedHashMap<>(Map.of("first", first, "last", last));
    }
    private static void optionalPorts(Map<String, Object> row, String value) { if (value != null && !value.isEmpty()) { row.put("sourcePorts", ports(value)); } }
    private static void optional(Map<String, Object> row, String key, String value) { if (value != null && !value.isEmpty()) { row.put(key, value); } }
    private static String family(boolean v6) { return v6 ? "ipv6" : "ipv4"; }
    private static Map<String, Object> row(boolean v6) { Map<String, Object> row = new LinkedHashMap<>(); row.put("family", family(v6)); return row; }
    private static List<Map<String, Object>> familyRows(Map<String, Object> candidate, String key, boolean v6, boolean automatic) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object value : list(candidate.get(key))) { Map<String, Object> row = map(value);
            if (family(v6).equals(row.get("family")) && Boolean.valueOf(automatic).equals(row.get("automatic"))) { result.add(row); }
        } return result;
    }
    private void prune() { long cutoff = System.currentTimeMillis() - EDIT_TTL; this.edits.values().removeIf(e -> e.created < cutoff); }
    private void trimRequests() {
        while (this.requests.size() > MAX_REQUESTS) { String first = this.requests.keySet().iterator().next();
            if (active(this.requests.get(first).state)) { break; } this.requests.remove(first);
        }
    }
    private static boolean active(String state) { return !"COMMITTED".equals(state) && !"ROLLED_BACK".equals(state) && !"REJECTED".equals(state); }
    private static boolean activeTransaction(Object value) { return value != null && active((String) map(value).get("state")); }
    private static FirewallTransactionException error(String code) { return new FirewallTransactionException(code, ""); }
    @SuppressWarnings("unchecked") private static Map<String, Object> map(Object value) { return (Map<String, Object>) value; }
    private static List<?> list(Object value) { return (List<?>) value; }
    @SuppressWarnings("unchecked") private static Map<String, Object> copy(Map<String, Object> value) { return (Map<String, Object>) copyValue(value, 0, new int[] {16384}); }
    private static Object copyValue(Object value, int depth, int[] budget) {
        if (depth > 24 || --budget[0] < 0) { throw new IllegalArgumentException(); }
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value instanceof java.math.BigInteger) { return value; }
        if (value instanceof Map) { Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) { result.put((String) entry.getKey(), copyValue(entry.getValue(), depth + 1, budget)); } return result; }
        if (value instanceof List) { List<Object> result = new ArrayList<>(); for (Object item : (List<?>) value) { result.add(copyValue(item, depth + 1, budget)); } return result; }
        throw new IllegalArgumentException();
    }
}
