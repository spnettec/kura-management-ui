/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.firewall;

import static org.eclipse.kura.management.local.internal.firewall.FirewallDraft.*;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonObject;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionException;
import org.eclipse.kura.net.firewall.transaction.FirewallTransactionService;

/** One outstanding change per authenticated session. No global credential or retry queue. */
final class FirewallOperation {
    private static final Set<String> STATES = Set.of("PREPARED", "APPLYING", "WAIT_CONFIRM", "CONFIRMING",
            "COMMITTED", "ROLLING_BACK", "ROLLED_BACK", "RECOVERY_REQUIRED");
    private static final Set<String> CLOSED = Set.of("COMMITTED", "ROLLED_BACK", "REJECTED");
    private static final SecureRandom RANDOM = new SecureRandom();
    final String user;
    private String edit;
    private long issued;
    private Map<String, Object> baseline;
    private String requestId;
    private Map<String, Object> change;
    private String id;
    private String confirmation;
    private boolean consumed;
    private String state;
    private long deadline;

    FirewallOperation(String user) { this.user = user; }

    record View(String revision, boolean projectable, String editId, Map<String, Object> candidate, Receipt transaction) {}
    record Receipt(String requestId, String id, String state, long remainingSeconds, boolean confirm, boolean rollback) {}

    private boolean pending() { return state != null && !CLOSED.contains(state); }

    synchronized View read(FirewallTransactionService service) throws FirewallTransactionException {
        Map<String, Object> view = service.getFirewallView();
        edit = null;
        baseline = null;
        var other = view.get("transaction") == null ? null : object(view.get("transaction"));
        boolean projectable = Boolean.TRUE.equals(view.get("projectable")) && view.get("candidate") instanceof Map;
        var candidate = projectable ? object(view.get("candidate")) : null;
        boolean idle = other == null || CLOSED.contains(other.get("state"));
        if (projectable && idle && !pending() && Boolean.TRUE.equals(view.get("writeEnabled"))
                && Set.of("3", "4").contains(String.valueOf(candidate.get("schemaVersion")))
                && view.get("revision") instanceof Number && view.get("sourceDigest") instanceof String digest
                && digest.matches("[a-f0-9]{64}")) {
            edit = UUID.randomUUID().toString();
            issued = System.nanoTime();
            baseline = view;
        }
        Receipt status = pending() || other == null ? receipt()
                : new Receipt(null, String.valueOf(other.get("id")), String.valueOf(other.get("state")), 0, false, false);
        return new View(String.valueOf(view.get("revision")), projectable, edit, candidate, status);
    }

    synchronized Receipt prepare(FirewallTransactionService service, JsonObject args) {
        String request = text(args, "requestId");
        if (!request.matches("[A-Za-z0-9_-]{1,64}")) { throw new IllegalArgumentException(); }
        if (pending() || request.equals(requestId) || !text(args, "editId").equals(edit)
                || System.nanoTime() - issued > TimeUnit.MINUTES.toNanos(10)) { throw new IllegalStateException(); }
        var body = new LinkedHashMap<String, Object>();
        body.put("confirmSeconds", number(args, "confirmSeconds", 30, 300));
        body.put("expectedRevision", baseline.get("revision"));
        body.put("sourceDigest", baseline.get("sourceDigest"));
        body.put("candidate", patch(object(baseline.get("candidate")), args));
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        body.put("ownerKey", HexFormat.of().formatHex(secret));

        // Retain the exact command for outcome queries before the first possible dispatch.
        requestId = request;
        change = body;
        edit = null;
        baseline = null;
        id = null;
        confirmation = null;
        consumed = false;
        state = "UNKNOWN";
        deadline = 0;
        try { return accept(service.prepareFirewallChange(requestId, body)); }
        catch (FirewallTransactionException e) {
            if ("INVALID_ARGUMENT".equals(e.getCode())) {
                state = "REJECTED";
                change = null;
            }
            return receipt();
        } catch (RuntimeException failure) { return unknown(); }
    }

    synchronized Receipt outcome(FirewallTransactionService service, String original) {
        if (!original.equals(requestId)) { throw new IllegalStateException(); }
        if (!pending()) { return receipt(); }
        try { return accept(service.getFirewallOutcome(requestId, change)); }
        catch (FirewallTransactionException | RuntimeException failure) { return unknown(); }
    }

    synchronized Receipt finish(FirewallTransactionService service, JsonObject args, boolean confirm) {
        exact(args, "requestId", "id");
        Receipt prior = receipt();
        if (!text(args, "requestId").equals(requestId) || !text(args, "id").equals(id)
                || !(confirm ? prior.confirm() : prior.rollback())) { throw new SecurityException(); }
        String token = confirmation;
        confirmation = null;
        consumed = true;
        state = "UNKNOWN";
        String owner = (String) change.get("ownerKey");
        try {
            return accept(confirm ? service.confirmFirewallChange(id, owner, token)
                    : service.rollbackFirewallChange(id, owner, token));
        } catch (FirewallTransactionException | RuntimeException failure) { return unknown(); }
    }

    private Receipt accept(Map<String, Object> result) {
        if (!requestId.equals(result.get("requestId")) || !(result.get("id") instanceof String transaction)
                || !transaction.matches("[a-zA-Z0-9_.:-]{1,128}") || id != null && !id.equals(transaction)
                || !(result.get("state") instanceof String value) || !STATES.contains(value)
                || consumed && Set.of("PREPARED", "APPLYING", "WAIT_CONFIRM").contains(value)) { return unknown(); }
        id = transaction;
        state = value;
        deadline = result.get("deadlineUnixMs") instanceof Number time ? time.longValue() : 0;
        if (!consumed && result.get("confirmationToken") instanceof String token && !token.isBlank()) {
            confirmation = token;
        }
        if (!pending()) { confirmation = null; change = null; }
        return receipt();
    }

    private Receipt unknown() { state = "UNKNOWN"; return receipt(); }

    private Receipt receipt() {
        if (state == null) { return null; }
        boolean wait = "WAIT_CONFIRM".equals(state);
        long left = wait ? Math.max(0L, (deadline - System.currentTimeMillis() + 999) / 1000) : 0;
        boolean canConfirm = !consumed && confirmation != null && wait && left > 0;
        return new Receipt(requestId, id, state, Math.min(left, 300), canConfirm,
                canConfirm || !consumed && confirmation != null && "PREPARED".equals(state));
    }
}
