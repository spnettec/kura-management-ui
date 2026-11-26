/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.firewall;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.kura.web.shared.model.GwtFirewallChange;
import org.eclipse.kura.web.shared.model.GwtFirewallEdit;
import com.google.gwt.user.client.rpc.AsyncCallback;

/** One rule tab's frozen edit, independent of reads by any other tab/window. */
final class FirewallDraft {
    private final FirewallTransactions owner;
    private final List<Runnable> listeners = new ArrayList<>();
    private GwtFirewallEdit baseline;
    private boolean legacy;
    private boolean used;
    FirewallDraft(FirewallTransactions owner) { this.owner = owner; this.owner.observe(this::changed); }
    boolean usesTransactions() { return !this.legacy; }
    boolean canWrite() { return this.legacy || (!this.used && this.baseline != null && this.baseline.isWritable() && this.owner.canWrite()); }
    void observe(Runnable listener) { this.listeners.add(listener); }
    private void changed() { this.listeners.forEach(Runnable::run); }
    void read(AsyncCallback<GwtFirewallEdit> callback) {
        this.owner.read(new AsyncCallback<GwtFirewallEdit>() {
            @Override public void onFailure(Throwable error) { baseline = null; legacy = false; changed(); callback.onFailure(error); }
            @Override public void onSuccess(GwtFirewallEdit value) {
                baseline = value; legacy = value == null; used = false; changed(); callback.onSuccess(value);
            }
        });
    }
    void prepare(GwtFirewallChange change, Runnable applied) {
        if (!canWrite() || this.legacy || this.baseline == null) { return; }
        change.setEditId(this.baseline.getEditId());
        this.owner.prepare(change, () -> { this.used = true; changed(); }, applied);
    }
}
