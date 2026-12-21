/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationOperationReceiptService;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationRevisionService.*;
import org.eclipse.kura.core.configuration.snapshot.SnapshotImportService;

import jakarta.ws.rs.core.Response;

/** Rebuilt from the request on confirm. No uploaded document, configuration or credential is cached in the session. */
final class ChangePlan {
    static final String FACTORY = "service.factoryPid";
    static final String DRIVER = "driver.pid";
    static final String GRAPH = "org.eclipse.kura.wire.graph.WireGraphService";
    static final String WIRE_ASSET = "org.eclipse.kura.wire.WireAsset";
    static final String ASSET = "org.eclipse.kura.asset";
    static final Set<String> INTERNAL = Set.of("service.pid", FACTORY, "service.bundleLocation",
            "component.id", "component.name", "kura.service.pid", "service.id", "objectClass");
    static final Set<String> REFERENCES = Set.of(DRIVER, "db.service.pid", "db.pid", "cloud.service.pid",
            "data.service.pid", "transport.service.pid", "asset.pid", "cloud.connection.pid", "publisher.pid");

    static final class Invalid extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;
        final String code;
        Invalid(int status, String code) { super(code); this.status = status; this.code = code; }
        Response response() { return error(status, code); }
    }

    static void check(boolean ok, String reason) {
        if (!ok) throw new Invalid(422, reason);
    }

    static String factory(ComponentConfiguration config) {
        Object value = config.getConfigurationProperties().get(FACTORY);
        return value instanceof String name ? name : "";
    }

    static long latest(org.eclipse.kura.configuration.ConfigurationService service) throws KuraException {
        return service.getSnapshots().stream().mapToLong(Long::longValue).max().orElse(0L);
    }

    final ConfigurationRevisionService revisions;
    final List<ComponentConfiguration> updates = new ArrayList<>();
    final List<Creation> creations = new ArrayList<>();
    final Map<String,String> deleting = new TreeMap<>();
    final Map<String,Set<String>> removed = new TreeMap<>();
    final Map<String,String> guards = new TreeMap<>();
    final Map<String,Object> summary = new LinkedHashMap<>();
    final List<Map<String,Object>> changes = new ArrayList<>();
    final List<String> excluded = new ArrayList<>();
    final long snapshot;
    int unchanged;
    int fields;

    ChangePlan(ConfigurationRevisionService revisions, long snapshot) {
        this.revisions = revisions;
        this.snapshot = snapshot;
    }

    Read read(String pid) throws KuraException {
        var read = revisions.readRevision(pid);
        var previous = guards.putIfAbsent(pid, read.revision());
        if (previous != null && !previous.equals(read.revision())) throw new Invalid(409, "CONFLICT");
        return read;
    }

    void update(String pid, Map<String,Object> patch, Set<String> drop) {
        if (patch.isEmpty() && drop.isEmpty()) { unchanged++; return; }
        updates.add(new SnapshotFiles.Part(pid, patch, null));
        if (!drop.isEmpty()) removed.put(pid, drop);
        describe(pid, "update", patch, drop);
    }

    void create(String factory, String pid, Map<String,Object> values) {
        creations.add(new Creation(factory, pid, values));
        describe(pid, "create", values, Set.of());
    }

    void delete(String pid, String factory) {
        deleting.put(pid, factory);
        describe(pid, "delete", Map.of(), Set.of());
    }

    private void describe(String pid, String action, Map<String,Object> patch, Set<String> drop) {
        fields += patch.size() + drop.size();
        changes.add(Map.of("pid", pid, "action", action, "fields", patch.size(), "removed", drop.size(),
                "keys", patch.keySet().stream().sorted().limit(6).toList()));
    }

    // Bind the preview to the original byte stream, the complete requested selection,
    // the caller, and every live revision involved in the plan. No retry on disconnect.
    private String fingerprint(String user, String id, String source) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String part : List.of("v1", user, id, source, Long.toString(snapshot))) feed(digest, part);
        for (var entry : guards.entrySet()) { feed(digest, entry.getKey()); feed(digest, entry.getValue()); }
        for (var entry : creations) { feed(digest, entry.pid()); feed(digest, entry.factoryPid()); }
        for (var entry : deleting.entrySet()) { feed(digest, entry.getKey()); feed(digest, entry.getValue()); }
        for (var entry : updates) {
            feed(digest, entry.getPid());
            for (String name : new TreeSet<>(entry.getConfigurationProperties().keySet())) feed(digest, "+" + name);
            for (String name : new TreeSet<>(removed.getOrDefault(entry.getPid(), Set.of()))) feed(digest, "-" + name);
        }
        for (String pid : excluded) feed(digest, pid);
        return HexFormat.of().formatHex(digest.digest());
    }

    static void feed(MessageDigest digest, String part) {
        byte[] b = part.getBytes(StandardCharsets.UTF_8);
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());
        digest.update(b);
    }

    static boolean validId(String id) {
        return id != null && id.matches("op-[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}");
    }

    Response finish(String user, String source, String id, String expected, SnapshotImportService importer,
            ConfigurationOperationReceiptService receipts) throws Exception {
        if (expected == null && id == null) {
            String operation = "op-" + UUID.randomUUID();
            summary.put("operationId", operation);
            summary.put("fingerprint", fingerprint(user, operation, source));
            summary.put("latest", Long.toString(snapshot));
            summary.put("creates", creations.size());
            summary.put("updates", updates.size());
            summary.put("deletes", deleting.size());
            summary.put("fields", fields);
            summary.put("unchanged", unchanged);
            summary.put("changes", changes);
            summary.put("excluded", excluded);
            audit(user, "components.preview." + operation, "preview");
            return json(200, summary);
        }
        if (!validId(id) || expected == null || !expected.matches("[a-f0-9]{64}")) return error(400, "INVALID_ARGUMENT");
        if (!expected.equals(fingerprint(user, id, source))) return error(409, "CONFLICT");
        if (changes.isEmpty()) return error(422, "NO_CHANGES");
        try {
            if (importer != null) {
                importer.applySnapshotImportIfUnchanged(id, snapshot, updates, creations, guards, removed);
            } else if (deleting.isEmpty()) {
                revisions.applyConfigurationPlanIfUnchanged(id, updates, creations, Set.of(), guards);
            } else {
                revisions.applyConfigurationPlanIfUnchanged(id, updates, creations, deleting.keySet(), guards,
                        new DeletionGuard(deleting, REFERENCES));
            }
        } catch (Exception submitted) {
            // Even a thrown exception may follow dispatch. Only the durable receipt is authoritative.
            audit(user, "components.submit." + id, "check-receipt");
        }
        return receipt(receipts, user, id);
    }

    static Response receipt(ConfigurationOperationReceiptService service, String user, String id) {
        if (!validId(id)) return error(400,"INVALID_ARGUMENT");
        try {
            var r = service.getOperationReceipt(id);
            audit(user, "components.receipt." + id, r.state().name());
            return json(200, Map.of("operationId", id, "state", r.state().name(),
                    "reason", Objects.toString(r.rejection(), ""), "creates", r.createdFactories().size(),
                    "updates", r.updatedPids().size(), "deletes", r.deletedPids().size()));
        } catch (Exception unavailable) { return error(503, "RECEIPT_UNAVAILABLE"); }
    }

    static Response failure(Exception ex) {
        if (ex instanceof SecurityException) return error(403, "FORBIDDEN");
        if (ex instanceof Invalid invalid) return invalid.response();
        if (ex instanceof Rejected r) return error(switch (r.getReason()) {
            case NOT_FOUND -> 404; case CONFLICT -> 409; case INVALID_ARGUMENT -> 400; default -> 422;
        }, r.getReason().name());
        if (ex instanceof KuraException) return error(503, "READ_FAILED");
        return error(400, "INVALID_ARGUMENT");
    }
}
