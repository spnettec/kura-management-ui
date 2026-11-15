/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui.firewall;
import org.eclipse.kura.web.client.messages.Messages;
import org.eclipse.kura.web.client.ui.Tab;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.shared.model.GwtFirewallChange;
import org.eclipse.kura.web.shared.model.GwtFirewallEdit;
import org.gwtbootstrap3.client.ui.Button;
import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.ui.*;

/** Explicit family defaults, using the same frozen edit and confirmation flow as rules. */
public final class FirewallPoliciesTabUi extends Composite implements Tab {
    private static final Messages MSGS = GWT.create(Messages.class);
    private final ListBox input4 = policy("IPv4 " + MSGS.firewallInputPolicy());
    private final ListBox forward4 = policy("IPv4 " + MSGS.firewallForwardPolicy());
    private final ListBox input6 = policy("IPv6 " + MSGS.firewallInputPolicy());
    private final ListBox forward6 = policy("IPv6 " + MSGS.firewallForwardPolicy());
    private final ListBox output4 = policy("IPv4 " + MSGS.firewallOutputPolicy());
    private final ListBox output6 = policy("IPv6 " + MSGS.firewallOutputPolicy());
    private final FlowPanel outputRow4 = output(this.output4);
    private final FlowPanel outputRow6 = output(this.output6);
    private boolean outputPolicyEditable;
    private final CheckBox icmp4 = new CheckBox("IPv4 " + MSGS.firewallAllowIcmp());
    private final CheckBox icmp6 = new CheckBox("IPv6 " + MSGS.firewallAllowIcmp());
    private final Button apply = new Button(MSGS.firewallApply());
    private final Button reset = new Button(MSGS.reset());
    private FirewallDraft draft;
    private boolean dirty;
    public FirewallPoliciesTabUi() {
        FlowPanel root = new FlowPanel();
        root.add(family("IPv4", this.input4, this.forward4, this.outputRow4, this.icmp4));
        root.add(family("IPv6", this.input6, this.forward6, this.outputRow6, this.icmp6));
        root.add(this.apply); root.add(this.reset); initWidget(root);
        this.apply.setEnabled(false); this.reset.addClickHandler(event -> refresh());
        for (ListBox box : new ListBox[] {this.input4, this.forward4, this.input6, this.forward6, this.output4, this.output6}) { box.addChangeHandler(event -> setDirty(true)); }
        this.icmp4.addValueChangeHandler(event -> setDirty(true)); this.icmp6.addValueChangeHandler(event -> setDirty(true));
        this.apply.addClickHandler(event -> {
            if (this.draft == null || !this.draft.canWrite()) { return; }
            GwtFirewallChange change = new GwtFirewallChange(); change.setCategory("policies");
            change.setInput4(selected(this.input4)); change.setForwardPolicy4(selected(this.forward4));
            change.setInput6(selected(this.input6)); change.setForwardPolicy6(selected(this.forward6));
            if (this.outputPolicyEditable) { change.setOutputPolicy4(selected(this.output4)); change.setOutputPolicy6(selected(this.output6)); }
            change.setIcmp4(Boolean.TRUE.equals(this.icmp4.getValue())); change.setIcmp6(Boolean.TRUE.equals(this.icmp6.getValue()));
            this.draft.prepare(change, () -> setDirty(false));
        });
    }
    private static ListBox policy(String label) {
        ListBox box = new ListBox(); box.addItem(MSGS.firewallPolicyDrop(), "drop"); box.addItem(MSGS.firewallPolicyAccept(), "accept");
        box.getElement().setAttribute("aria-label", label); return box;
    }
    private static FlowPanel output(ListBox policy) {
        FlowPanel row = new FlowPanel(); row.add(new Label(MSGS.firewallOutputPolicy())); row.add(policy); return row;
    }
    private static FlowPanel family(String name, ListBox input, ListBox forward, FlowPanel output, CheckBox icmp) {
        FlowPanel row = new FlowPanel(); row.add(new Label(name)); row.add(new Label(MSGS.firewallInputPolicy())); row.add(input);
        row.add(new Label(MSGS.firewallForwardPolicy())); row.add(forward); row.add(output); row.add(icmp); return row;
    }
    private static String selected(ListBox box) { return box.getValue(box.getSelectedIndex()); }
    private static void select(ListBox box, String value) { box.setSelectedIndex("accept".equals(value) ? 1 : 0); }
    public void setTransactions(FirewallTransactions owner) { this.draft = owner.draft(); this.draft.observe(this::render); render(); }
    @Override public void refresh() {
        if (this.draft == null) { return; }
        this.draft.read(new AsyncCallback<GwtFirewallEdit>() {
            @Override public void onFailure(Throwable failure) { render(); FailureHandler.handle(failure); }
            @Override public void onSuccess(GwtFirewallEdit value) {
                if (value != null && value.isProjectable()) {
                    outputPolicyEditable = value.getOutputPolicy4() != null && value.getOutputPolicy6() != null;
                    select(input4, value.getInput4()); select(forward4, value.getForwardPolicy4());
                    select(input6, value.getInput6()); select(forward6, value.getForwardPolicy6());
                    if (outputPolicyEditable) { select(output4, value.getOutputPolicy4()); select(output6, value.getOutputPolicy6()); }
                    icmp4.setValue(value.isIcmp4()); icmp6.setValue(value.isIcmp6());
                }
                setDirty(false); render();
            }
        });
    }
    private void render() {
        boolean writable = this.draft != null && this.draft.canWrite(); this.apply.setEnabled(writable && this.dirty);
        this.input4.setEnabled(writable); this.forward4.setEnabled(writable); this.input6.setEnabled(writable); this.forward6.setEnabled(writable);
        this.icmp4.setEnabled(writable); this.icmp6.setEnabled(writable);
        this.outputRow4.setVisible(this.outputPolicyEditable); this.outputRow6.setVisible(this.outputPolicyEditable);
        this.output4.setEnabled(writable && this.outputPolicyEditable); this.output6.setEnabled(writable && this.outputPolicyEditable);
    }
    @Override public void setDirty(boolean flag) { this.dirty = flag; render(); }
    @Override public boolean isDirty() { return this.dirty; }
    @Override public boolean isValid() { return true; }
    @Override public void clear() { setDirty(false); }
}
