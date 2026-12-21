package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.eclipse.kura.web.server.GwtRemoteManagementServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.Test;

class GwtRemoteIdentityRequestContextTest {
    @org.junit.jupiter.api.io.TempDir Path data;
    class Servlet extends GwtRemoteManagementServiceImpl {
        boolean installed=true,accepted=true;int contextLookups,identityLookups;
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            if (!accepted) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected boolean agentInstalled() { return installed; }
        @Override protected RemoteIdentityRequestContext identityRequestContext() { contextLookups++;return new RemoteIdentityRequestContext(data); }
        @Override protected RemoteIdentityStore identityStore() { identityLookups++;return new RemoteIdentityStore(data.resolve("management-enrollment")); }
        @Override protected org.eclipse.kura.management.RemoteManagementService remoteService() { fail("CSR correlation must not depend on an agent service");return null; }
    }
    @Test void tokenAndInstallationGatesPrecedeContextAndIdentityAccess() throws Exception {
        var servlet=new Servlet();String id=UUID.randomUUID().toString();servlet.installed=false;
        assertThrows(GwtKuraException.class,()->servlet.getIdentityRequestContext(null));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,id,id,"gateway"));
        assertThrows(GwtKuraException.class,()->servlet.listIdentityRequestsInContext(null,id));
        servlet.installed=true;servlet.accepted=false;
        assertThrows(GwtKuraException.class,()->servlet.getIdentityRequestContext(null));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,id,id,"gateway"));
        assertThrows(GwtKuraException.class,()->servlet.listIdentityRequestsInContext(null,id));
        assertEquals(0,servlet.contextLookups);assertEquals(0,servlet.identityLookups);
    }
    @Test void contextAndOriginalRequestSurviveIndependentReadWithoutKeyRegeneration() throws Exception {
        var servlet=new Servlet();assertNull(servlet.getIdentityRequestContext(null));
        assertFalse(Files.exists(data.resolve("management-enrollment-context-v1")));
        String context=UUID.randomUUID().toString(),request=UUID.randomUUID().toString();
        var prepared=servlet.prepareIdentityInContext(null,context,request,"gateway");assertEquals(context,prepared.get("requestContext"));
        Path key=data.resolve("management-enrollment").resolve(request).resolve("private.pk8");byte[] before=Files.readAllBytes(key);
        assertEquals(context,new Servlet().getIdentityRequestContext(null));
        var recovered=new Servlet().listIdentityRequestsInContext(null,context);assertEquals(1,recovered.size());
        assertEquals(request,recovered.get(0).getRequestId());assertEquals(context,recovered.get(0).get("requestContext"));
        assertEquals(prepared.getCsrPem(),recovered.get(0).getCsrPem());assertArrayEquals(before,Files.readAllBytes(key));
    }
    @Test void differentRuntimeContextNeverQueriesAnOldRequestOrGeneratesAReplacement() throws Exception {
        String context=UUID.randomUUID().toString();new RemoteIdentityRequestContext(data).requireOrCreate(context);
        var servlet=new Servlet();String wrong=UUID.randomUUID().toString();
        assertThrows(GwtKuraException.class,()->servlet.listIdentityRequestsInContext(null,wrong));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,wrong,UUID.randomUUID().toString(),"replacement"));
        assertEquals(0,servlet.identityLookups);assertEquals(context,servlet.getIdentityRequestContext(null));
        assertFalse(Files.exists(data.resolve("management-enrollment")));
    }
    @Test void invalidInputsDoNotPublishEvenCorrelationMetadata() throws Exception {
        var servlet=new Servlet();String id=UUID.randomUUID().toString();
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,"../bad",id,"gateway"));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,id,"../bad","gateway"));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentityInContext(null,id,id,"bad/gateway"));
        assertEquals(0,servlet.contextLookups);assertEquals(0,servlet.identityLookups);
        assertFalse(Files.exists(data.resolve("management-enrollment-context-v1")));
    }
}
