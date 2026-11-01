/*******************************************************************************
 * Copyright (c) 2026 YOFC and/or its affiliates and others
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.server.net2.configuration;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.net.transaction.NetworkTransactionException;
import org.eclipse.kura.net.transaction.NetworkTransactionService;
import org.eclipse.kura.web.shared.model.GwtNetInterfaceConfig;
import org.eclipse.kura.web.shared.model.GwtNetworkTransaction;

/** Bounded per-authenticated-session baselines and receipts; no shared browser token pool. */
public final class NetplanNetworkSession implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final long EDIT_TTL = 600000;
    private static final int MAX_EDITS = 64;
    private static final int MAX_TOKENS = 16;
    private final Map<String, NetplanNetworkEdit> edits = new LinkedHashMap<>();
    private final Map<String, String> tokens = new LinkedHashMap<>();

    public synchronized List<GwtNetInterfaceConfig> interfaces(NetworkTransactionService service)
            throws NetworkTransactionException {
        Map<String, Object> view = service.getNetworkView();
        prune();
        List<GwtNetInterfaceConfig> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Object value : list(view.get("configurations"))) {
            NetplanNetworkEdit edit = new NetplanNetworkEdit(view, map(value));
            remember(edit); result.add(edit.model()); names.add(edit.getName());
        }
        for (Object value : list(view.get("interfaces"))) {
            Map<String, Object> observed = map(value);
            String name = (String) observed.get("name");
            if (Boolean.TRUE.equals(observed.get("wired")) && !names.contains(name)) {
                NetplanNetworkEdit edit = new NetplanNetworkEdit(view, Map.of("interface", name, "writable", false));
                remember(edit); result.add(edit.model());
            }
        }
        return result;
    }

    public synchronized GwtNetworkTransaction prepare(NetworkTransactionService service, String requestId,
            GwtNetInterfaceConfig edited, int confirmSeconds) throws NetworkTransactionException {
        if (requestId == null || !requestId.matches("[A-Za-z0-9_.:-]{1,64}") || edited == null) {
            throw error("INVALID_ARGUMENT");
        }
        prune();
        NetplanNetworkEdit baseline = this.edits.get(edited.get(NetplanNetworkEdit.EDIT_ID));
        if (baseline == null) { throw error("CONFLICT"); }
        Map<String, Object> change = baseline.change(edited, confirmSeconds);
        // Exactly one write call. A lost reply never triggers a new request or refreshed baseline.
        Map<String, Object> result = service.prepareNetworkChange(requestId, change);
        Object id = result.get("id");
        Object token = result.get("confirmationToken");
        if (id instanceof String && token instanceof String && !((String) token).isBlank()) {
            this.tokens.put((String) id, (String) token);
            while (this.tokens.size() > MAX_TOKENS) { this.tokens.remove(this.tokens.keySet().iterator().next()); }
        }
        return projection(result);
    }

    public synchronized GwtNetworkTransaction current(NetworkTransactionService service) throws NetworkTransactionException {
        Object value = service.getNetworkView().get("transaction");
        return value == null ? null : projection(map(value));
    }

    public synchronized GwtNetworkTransaction action(NetworkTransactionService service, String id, boolean confirm)
            throws NetworkTransactionException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) { throw error("INVALID_ARGUMENT"); }
        String token = this.tokens.get(id);
        if (token == null) { throw error("FORBIDDEN"); }
        Map<String, Object> result = confirm ? service.confirmNetworkChange(id, token)
                : service.rollbackNetworkChange(id, token);
        return projection(result);
    }

    private GwtNetworkTransaction projection(Map<String, Object> value) throws NetworkTransactionException {
        if (!(value.get("id") instanceof String) || !(value.get("state") instanceof String)) {
            throw error("PROTOCOL_MISMATCH");
        }
        String id = (String) value.get("id");
        String state = (String) value.get("state");
        if (Set.of("COMMITTED", "ROLLED_BACK", "FAILED").contains(state)) { this.tokens.remove(id); }
        GwtNetworkTransaction result = new GwtNetworkTransaction();
        result.set("id", id);
        result.set("state", state);
        Object deadline = value.get("deadlineUnixMs");
        long seconds = "WAIT_CONFIRM".equals(state) && deadline instanceof Number
                ? Math.max(0, (((Number) deadline).longValue() - System.currentTimeMillis() + 999) / 1000) : 0;
        result.set("remainingSeconds", (int) Math.min(300, seconds));
        result.set("controllable", "WAIT_CONFIRM".equals(state) && this.tokens.containsKey(id));
        return result;
    }

    private void remember(NetplanNetworkEdit edit) {
        this.edits.put(edit.getId(), edit);
        while (this.edits.size() > MAX_EDITS) { this.edits.remove(this.edits.keySet().iterator().next()); }
    }
    private void prune() {
        long cutoff = System.currentTimeMillis() - EDIT_TTL;
        this.edits.values().removeIf(edit -> edit.getCreated() < cutoff);
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }
    private static List<?> list(Object value) { return (List<?>) value; }
    private static NetworkTransactionException error(String code) { return new NetworkTransactionException(code, ""); }
}
