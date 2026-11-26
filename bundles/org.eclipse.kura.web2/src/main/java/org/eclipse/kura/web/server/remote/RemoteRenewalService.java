/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.remote;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import com.google.gson.JsonObject;
import org.eclipse.kura.management.RemoteManagementService;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;

/** Server-side orchestration; the operator is supplied by the authenticated servlet. */
public final class RemoteRenewalService {
    private final RemoteIdentityStore identities;private final RemoteRenewalJournal journal;
    private final Callable<RemoteManagementService> lookup;private final String operator;
    public RemoteRenewalService(RemoteIdentityStore identities,RemoteRenewalJournal journal,Callable<RemoteManagementService> lookup,String operator) {
        RenewalProtocol.text(operator,128);this.identities=identities;this.journal=journal;this.lookup=lookup;this.operator=operator;
    }
    public Map<String,String> status(String operation) throws Exception {
        if(operation!=null) { return this.journal.original(operation,id->this.lookup.call().getIdentityRenewalStatus(id)); }
        Map<String,String> view=new HashMap<>(RenewalProtocol.eligibility(this.lookup.call().getIdentityRenewalStatus(null)));
        view.put("operator",this.operator);return Map.copyOf(view);
    }
    public List<Map<String,String>> list() throws Exception { return this.journal.list(); }
    public Map<String,String> review(String request,String stage,String receipt) throws Exception {
        GwtRemoteIdentity staged=this.identities.staged(request,stage);
        return RenewalProtocol.review(receipt,staged,this.lookup.call().getIdentityRenewalStatus(null),this.operator);
    }
    public Map<String,String> submit(String operation,String revision,String previousReceipt,String request,String stage,String receipt) throws Exception {
        JsonObject hashes=new JsonObject();hashes.addProperty("schema","yofc.kura.identity-renewal.submission.v1");
        String[] names={"revision","previousReceiptSha256","requestId","stageSha256","centerReceipt"};
        String[] values={revision,previousReceipt,request,stage,receipt};
        for(int i=0;i<names.length;i++) {
            String value=values[i];String bounded=value==null?"NULL":value.length()>32768?"OVERSIZE:"+value.length():"VALUE:"+value;
            hashes.addProperty(names[i],CertificateMaterial.hash(bounded.getBytes(StandardCharsets.UTF_8)));
        }
        String submission=CertificateMaterial.hash(hashes.toString().getBytes(StandardCharsets.UTF_8));
        return this.journal.submit(operation,submission,this.operator,()->{
            RenewalProtocol.id(revision);RenewalProtocol.hash(previousReceipt);
            GwtRemoteIdentity staged=this.identities.staged(request,stage);RemoteManagementService remote=this.lookup.call();
            Map<String,String> fields=RenewalProtocol.review(receipt,staged,remote.getIdentityRenewalStatus(null),this.operator);
            if(!revision.equals(fields.get("revision")) || !previousReceipt.equals(fields.get("previousReceiptSha256"))) { throw new java.io.IOException("CONFLICT"); }
            return new RemoteRenewalJournal.Prepared(fields,()->remote.renewIdentity(operation,revision,previousReceipt,request,stage,
                    fields.get("centerOperationId"),fields.get("previousCertificateSha256"),fields.get("certificateSha256"),
                    Long.parseLong(fields.get("previousBindingGeneration")),Long.parseLong(fields.get("bindingGeneration")),this.operator));
        },id->this.lookup.call().getIdentityRenewalStatus(id));
    }
}
