/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
/** Browser-safe frozen edit. Owner secrets, candidate maps and tokens stay on the server. */
public final class GwtFirewallEdit implements Serializable {
    private static final long serialVersionUID = 1L;
    private String editId;
    private String revision;
    private boolean writable;
    private boolean projectable;
    private GwtNetworkTransaction transaction;
    private List<GwtFirewallOpenPortEntry> open4 = new ArrayList<>();
    private List<GwtFirewallOpenPortEntry> open6 = new ArrayList<>();
    private List<GwtFirewallPortForwardEntry> forward4 = new ArrayList<>();
    private List<GwtFirewallPortForwardEntry> forward6 = new ArrayList<>();
    private List<GwtFirewallNatEntry> nat4 = new ArrayList<>();
    private List<GwtFirewallNatEntry> nat6 = new ArrayList<>();
    private String input4;
    private String forwardPolicy4;
    private String input6;
    private String forwardPolicy6;
    private String outputPolicy4;
    private String outputPolicy6;
    private boolean icmp4;
    private boolean icmp6;
    public String getEditId() { return this.editId; }
    public void setEditId(String value) { this.editId = value; }
    public String getRevision() { return this.revision; }
    public void setRevision(String value) { this.revision = value; }
    public boolean isWritable() { return this.writable; }
    public void setWritable(boolean value) { this.writable = value; }
    public boolean isProjectable() { return this.projectable; }
    public void setProjectable(boolean value) { this.projectable = value; }
    public GwtNetworkTransaction getTransaction() { return this.transaction; }
    public void setTransaction(GwtNetworkTransaction value) { this.transaction = value; }
    public List<GwtFirewallOpenPortEntry> getOpen4() { return this.open4; }
    public void setOpen4(List<GwtFirewallOpenPortEntry> value) { this.open4 = value; }
    public List<GwtFirewallOpenPortEntry> getOpen6() { return this.open6; }
    public void setOpen6(List<GwtFirewallOpenPortEntry> value) { this.open6 = value; }
    public List<GwtFirewallPortForwardEntry> getForward4() { return this.forward4; }
    public void setForward4(List<GwtFirewallPortForwardEntry> value) { this.forward4 = value; }
    public List<GwtFirewallPortForwardEntry> getForward6() { return this.forward6; }
    public void setForward6(List<GwtFirewallPortForwardEntry> value) { this.forward6 = value; }
    public List<GwtFirewallNatEntry> getNat4() { return this.nat4; }
    public void setNat4(List<GwtFirewallNatEntry> value) { this.nat4 = value; }
    public List<GwtFirewallNatEntry> getNat6() { return this.nat6; }
    public void setNat6(List<GwtFirewallNatEntry> value) { this.nat6 = value; }
    public String getInput4() { return this.input4; }
    public void setInput4(String value) { this.input4 = value; }
    public String getForwardPolicy4() { return this.forwardPolicy4; }
    public void setForwardPolicy4(String value) { this.forwardPolicy4 = value; }
    public String getInput6() { return this.input6; }
    public void setInput6(String value) { this.input6 = value; }
    public String getForwardPolicy6() { return this.forwardPolicy6; }
    public void setForwardPolicy6(String value) { this.forwardPolicy6 = value; }
    public boolean isIcmp4() { return this.icmp4; }
    public String getOutputPolicy4() { return this.outputPolicy4; }
    public void setOutputPolicy4(String value) { this.outputPolicy4 = value; }
    public String getOutputPolicy6() { return this.outputPolicy6; }
    public void setOutputPolicy6(String value) { this.outputPolicy6 = value; }
    public void setIcmp4(boolean value) { this.icmp4 = value; }
    public boolean isIcmp6() { return this.icmp6; }
    public void setIcmp6(boolean value) { this.icmp6 = value; }
}
