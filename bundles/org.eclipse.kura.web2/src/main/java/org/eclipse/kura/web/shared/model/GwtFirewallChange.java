/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;
import java.io.Serializable;
import java.util.List;
/** Exactly one rule category or the default policies; no owner key or token. */
public final class GwtFirewallChange implements Serializable {
    private static final long serialVersionUID = 1L;
    private String editId;
    public String getEditId() { return this.editId; }
    public void setEditId(String value) { this.editId = value; }
    private String category;
    public String getCategory() { return this.category; }
    public void setCategory(String value) { this.category = value; }
    private List<GwtFirewallOpenPortEntry> open;
    public List<GwtFirewallOpenPortEntry> getOpen() { return this.open; }
    public void setOpen(List<GwtFirewallOpenPortEntry> value) { this.open = value; }
    private List<GwtFirewallPortForwardEntry> forward;
    public List<GwtFirewallPortForwardEntry> getForward() { return this.forward; }
    public void setForward(List<GwtFirewallPortForwardEntry> value) { this.forward = value; }
    private List<GwtFirewallNatEntry> nat;
    public List<GwtFirewallNatEntry> getNat() { return this.nat; }
    public void setNat(List<GwtFirewallNatEntry> value) { this.nat = value; }
    private String input4;
    private String outputPolicy4;
    private String outputPolicy6;
    public String getOutputPolicy4() { return this.outputPolicy4; }
    public void setOutputPolicy4(String value) { this.outputPolicy4 = value; }
    public String getOutputPolicy6() { return this.outputPolicy6; }
    public void setOutputPolicy6(String value) { this.outputPolicy6 = value; }
    public String getInput4() { return this.input4; }
    public void setInput4(String value) { this.input4 = value; }
    private String forwardPolicy4;
    public String getForwardPolicy4() { return this.forwardPolicy4; }
    public void setForwardPolicy4(String value) { this.forwardPolicy4 = value; }
    private String input6;
    public String getInput6() { return this.input6; }
    public void setInput6(String value) { this.input6 = value; }
    private String forwardPolicy6;
    public String getForwardPolicy6() { return this.forwardPolicy6; }
    public void setForwardPolicy6(String value) { this.forwardPolicy6 = value; }
    private boolean icmp4;
    public boolean isIcmp4() { return this.icmp4; }
    public void setIcmp4(boolean value) { this.icmp4 = value; }
    private boolean icmp6;
    public boolean isIcmp6() { return this.icmp6; }
    public void setIcmp6(boolean value) { this.icmp6 = value; }
    private int confirmSeconds = 120;
    public int getConfirmSeconds() { return this.confirmSeconds; }
    public void setConfirmSeconds(int value) { this.confirmSeconds = value; }
}
