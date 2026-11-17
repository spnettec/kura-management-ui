package org.eclipse.kura.web.shared.model;

/** Public correlation metadata only. No CSR, key, certificate, token or credentials. */
public final class RemoteIdentityRequest {
    private final String context,id,gateway;
    private final boolean observed;
    public RemoteIdentityRequest(String context,String id,String gateway) { this(context,id,gateway,false); }
    private RemoteIdentityRequest(String context,String id,String gateway,boolean observed) {
        if (!uuid(context) || !uuid(id) || gateway==null || !gateway.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("Invalid retained request reference");
        }
        this.context=context;this.id=id;this.gateway=gateway;this.observed=observed;
    }
    public String context() { return this.context; }
    public String id() { return this.id; }
    public String gateway() { return this.gateway; }
    public boolean observed() { return this.observed; }
    public boolean sameContext(String value) { return this.context.equals(value); }
    public RemoteIdentityRequest observe(String context,String id,String gateway,String publicKeySha256,boolean validPublicCsr) {
        if (!sameContext(context) || !this.id.equals(id) || !this.gateway.equals(gateway) || !validPublicCsr
                || publicKeySha256==null || !publicKeySha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Original request observation mismatch");
        }
        return new RemoteIdentityRequest(this.context,this.id,this.gateway,true);
    }
    public String encode() {
        return "yofc-csr-reference-v1\n"+this.context+"\n"+this.id+"\n"+this.gateway+"\n"+(this.observed?"OBSERVED":"UNKNOWN")+"\n";
    }
    public static RemoteIdentityRequest decode(String value) {
        if (value==null || value.length()>512) { throw new IllegalArgumentException("Invalid retained request reference"); }
        String[] fields=value.split("\n",-1);
        if (fields.length!=6 || !"yofc-csr-reference-v1".equals(fields[0]) || !fields[5].isEmpty()
                || !("UNKNOWN".equals(fields[4]) || "OBSERVED".equals(fields[4]))) {
            throw new IllegalArgumentException("Invalid retained request reference");
        }
        RemoteIdentityRequest result=new RemoteIdentityRequest(fields[1],fields[2],fields[3],"OBSERVED".equals(fields[4]));
        if (!result.encode().equals(value)) { throw new IllegalArgumentException("Invalid retained request reference"); }
        return result;
    }
    private static boolean uuid(String value) {
        return value!=null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
}
