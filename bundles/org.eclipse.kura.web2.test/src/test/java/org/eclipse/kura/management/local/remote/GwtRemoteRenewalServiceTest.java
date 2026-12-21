/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.util.*;
import org.eclipse.kura.management.RemoteManagementService;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtRemoteIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.CleanupMode;

class GwtRemoteRenewalServiceTest {
    @TempDir(cleanup=CleanupMode.NEVER) Path temporary;
    static class Servlet extends GwtRemoteManagementServiceTest.Servlet {
        private static final long serialVersionUID=1L;int journals;
        Servlet(RemoteManagementService service) {super(service);}
        @Override protected RemoteRenewalJournal renewalJournal() { journals++;return new RemoteRenewalJournal(root.resolveSibling("renewals")); }
    }
    private Servlet servlet(RemoteManagementService service) {
        Servlet servlet=new Servlet(service);servlet.root=temporary.resolve("enrollment");return servlet;
    }
    private static void login(Servlet servlet,String username) {
        var request=mock(jakarta.servlet.http.HttpServletRequest.class);var session=mock(jakarta.servlet.http.HttpSession.class);
        when(request.getSession(false)).thenReturn(session);when(session.getAttribute(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue())).thenReturn(username);servlet.request(request);
    }
    private GwtRemoteIdentity staged(Servlet servlet) throws Exception {
        String id=UUID.randomUUID().toString();servlet.prepareIdentity(null,id,"gateway-review");var issuer=CertificateStagingTest.key();
        String ca=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=issuer",issuer.getPublic(),"CN=issuer",issuer,true,null,false,false));
        var key=java.security.KeyFactory.getInstance("EC").generatePublic(new java.security.spec.X509EncodedKeySpec(Files.readAllBytes(servlet.root.resolve(id).resolve("public.der"))));
        String leaf=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=gateway-review",key,"CN=issuer",issuer,false,org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_clientAuth,false,false));
        return servlet.stageCertificates(null,id,"https://center.invalid:28444",leaf,ca,ca);
    }
    private static PublicIdentity publicView(GwtRemoteIdentity view) {
        var identity = new PublicIdentity();
        view.getProperties().forEach((name, value) -> identity.set(name, (String)value));
        return identity;
    }
    private static String receipt(GwtRemoteIdentity identity) {
        var value = RenewalProtocolTest.receipt();
        value.addProperty("certificateSha256", identity.getClientCertificateSha256());
        value.remove("schema");
        value.add("rejectionCode", com.google.gson.JsonNull.INSTANCE);
        return value.toString();
    }
    @Test void missingSessionRejectedXsrfAndAbsentAgentCannotReachJournalOrIdentityMaterial() throws Exception {
        var remote=mock(RemoteManagementService.class);Servlet servlet=servlet(remote);String operation=UUID.randomUUID().toString();
        assertThrows(GwtKuraException.class,()->servlet.renewIdentity(null,operation,RenewalProtocolTest.REVISION,RenewalProtocolTest.hash('a'),RenewalProtocolTest.REQUEST,RenewalProtocolTest.hash('c'),"{}"));
        assertThrows(GwtKuraException.class,()->servlet.getIdentityRenewalStatus(null,operation));assertThrows(GwtKuraException.class,()->servlet.listIdentityRenewals(null));
        assertEquals(0,servlet.identityLookups);assertEquals(0,servlet.journals);assertFalse(Files.exists(servlet.root));
        login(servlet,"admin");servlet.tokenAccepted=false;
        assertThrows(GwtKuraException.class,()->servlet.getIdentityRenewalStatus(null,null));assertThrows(GwtKuraException.class,()->servlet.reviewIdentityRenewal(null,RenewalProtocolTest.REQUEST,RenewalProtocolTest.hash('c'),"{}"));
        servlet.tokenAccepted=true;servlet.installed=false;
        assertThrows(GwtKuraException.class,()->servlet.renewIdentity(null,operation,RenewalProtocolTest.REVISION,RenewalProtocolTest.hash('a'),RenewalProtocolTest.REQUEST,RenewalProtocolTest.hash('c'),"{}"));
        assertEquals(0,servlet.identityLookups);assertEquals(0,servlet.journals);verifyNoInteractions(remote);
        var permissions=org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class.getAnnotation(org.eclipse.kura.web.server.RequiredPermissions.class);
        assertTrue(Arrays.asList(permissions.value()).contains(org.eclipse.kura.web.shared.KuraPermission.ADMIN));
    }
    @Test void currentReviewAndOneMutationUseTheActualSessionAndCachedOriginalNeedsNoSourceOrAgent() throws Exception {
        var remote=mock(RemoteManagementService.class);Servlet servlet=servlet(remote);login(servlet,"actual-session-admin");var staged=staged(servlet);
        byte[] key=Files.readAllBytes(servlet.root.resolve(staged.getRequestId()).resolve("private.pk8"));String raw=receipt(staged),operation=UUID.randomUUID().toString();Map<String,String> status=RenewalProtocolTest.status();
        when(remote.getIdentityRenewalStatus(null)).thenReturn(status);
        var reviewed=servlet.reviewIdentityRenewal(null,staged.getRequestId(),staged.getCertificateStageSha256(),raw);assertEquals("actual-session-admin",reviewed.getOperator());
        assertFalse(Files.exists(temporary.resolve("renewals")));Map<String,String> expected=RenewalProtocol.review(raw,publicView(staged),status,"actual-session-admin");
        when(remote.renewIdentity(operation,reviewed.getRevision(),reviewed.getPreviousReceiptSha256(),staged.getRequestId(),staged.getCertificateStageSha256(),
                expected.get("centerOperationId"),expected.get("previousCertificateSha256"),expected.get("certificateSha256"),4,5,"actual-session-admin"))
                .thenReturn(RenewalProtocolTest.applied(operation,expected));
        var result=servlet.renewIdentity(null,operation,reviewed.getRevision(),reviewed.getPreviousReceiptSha256(),staged.getRequestId(),staged.getCertificateStageSha256(),raw);
        assertEquals("APPLIED",result.getState());assertEquals("AGENT_ORIGINAL",result.getResultSource());assertEquals("false",result.getField("remoteEnabledAtCommit"));
        assertArrayEquals(key,Files.readAllBytes(servlet.root.resolve(staged.getRequestId()).resolve("private.pk8")));
        Files.move(servlet.root,temporary.resolve("retained-source-after-acceptance"));servlet.installed=false;
        assertEquals("APPLIED",servlet.getIdentityRenewalStatus(null,operation).getState());
        assertEquals(1,servlet.listIdentityRenewals(null).size());
        verify(remote,times(2)).getIdentityRenewalStatus(null);
        verify(remote,times(1)).renewIdentity(operation,reviewed.getRevision(),reviewed.getPreviousReceiptSha256(),staged.getRequestId(),staged.getCertificateStageSha256(),
                expected.get("centerOperationId"),expected.get("previousCertificateSha256"),expected.get("certificateSha256"),4,5,"actual-session-admin");verifyNoMoreInteractions(remote);
    }
    @Test void stalePreflightHasADurableKnownRefusalAndNeverCallsTheMutation() throws Exception {
        var remote=mock(RemoteManagementService.class);Servlet servlet=servlet(remote);login(servlet,"admin");var staged=staged(servlet);Map<String,String> current=RenewalProtocolTest.status();
        current.put("revision",UUID.randomUUID().toString());when(remote.getIdentityRenewalStatus(null)).thenReturn(current);String operation=UUID.randomUUID().toString();
        var refused=servlet.renewIdentity(null,operation,RenewalProtocolTest.REVISION,RenewalProtocolTest.hash('a'),staged.getRequestId(),staged.getCertificateStageSha256(),receipt(staged));
        assertEquals("REJECTED",refused.getState());assertEquals("SERVER_PREFLIGHT",refused.getResultSource());assertEquals("CONFLICT",refused.getField("rejectionCode"));
        assertEquals("REJECTED",servlet.getIdentityRenewalStatus(null,operation).getState());verify(remote,times(1)).getIdentityRenewalStatus(null);verifyNoMoreInteractions(remote);
    }
    @Test void uncertainWriteDoesNotReadCurrentOrRepeatAndExplicitOriginalQueryCanResolveIt() throws Exception {
        var remote=mock(RemoteManagementService.class);Servlet servlet=servlet(remote);login(servlet,"admin");var staged=staged(servlet);Map<String,String> status=RenewalProtocolTest.status();String operation=UUID.randomUUID().toString(),raw=receipt(staged);
        when(remote.getIdentityRenewalStatus(null)).thenReturn(status);Map<String,String> expected=RenewalProtocol.review(raw,publicView(staged),status,"admin");
        when(remote.renewIdentity(eq(operation),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyLong(),eq("admin")))
                .thenThrow(new RemoteManagementService.Failure(RemoteManagementService.Reason.UNKNOWN));
        assertEquals("UNKNOWN",servlet.renewIdentity(null,operation,RenewalProtocolTest.REVISION,RenewalProtocolTest.hash('a'),staged.getRequestId(),staged.getCertificateStageSha256(),raw).getState());
        verify(remote,times(1)).getIdentityRenewalStatus(null);verify(remote,times(1)).renewIdentity(eq(operation),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyLong(),eq("admin"));verifyNoMoreInteractions(remote);
        when(remote.getIdentityRenewalStatus(operation)).thenReturn(RenewalProtocolTest.applied(operation,expected));
        assertEquals("APPLIED",servlet.getIdentityRenewalStatus(null,operation).getState());verify(remote,times(1)).getIdentityRenewalStatus(operation);
        assertFalse(Files.exists(temporary.resolve("renewals").resolve(operation).resolve("result.json")));
    }
    @Test void currentUnknownAndRejectedViewsAndHistoryUseTheBuiltProductionRpcPolicy() throws Exception {
        var remote=mock(RemoteManagementService.class);Servlet servlet=servlet(remote);login(servlet,"admin");when(remote.getIdentityRenewalStatus(null)).thenReturn(RenewalProtocolTest.status());
        var current=servlet.getIdentityRenewalStatus(null,null);var unknown=servlet.getIdentityRenewalStatus(null,UUID.randomUUID().toString());
        var rejected=servlet.renewIdentity(null,UUID.randomUUID().toString(),RenewalProtocolTest.REVISION,RenewalProtocolTest.hash('a'),RenewalProtocolTest.REQUEST,RenewalProtocolTest.hash('c'),"{}");
        assertEquals("REJECTED",rejected.getState());var history=servlet.listIdentityRenewals(null);
        var service=org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class;
        var method=service.getMethod("getIdentityRenewalStatus",org.eclipse.kura.web.shared.model.GwtXSRFToken.class,String.class);
        var listMethod=service.getMethod("listIdentityRenewals",org.eclipse.kura.web.shared.model.GwtXSRFToken.class);
        var location=service.getProtectionDomain().getCodeSource().getLocation().toURI();int policies=0;
        try(var jar=new java.util.jar.JarFile(Path.of(location).toFile())) {
            var entries=jar.entries();while(entries.hasMoreElements()) {
                var entry=entries.nextElement();if(!entry.getName().endsWith(".gwt.rpc")){continue;}byte[] bytes;
                try(var in=jar.getInputStream(entry)){bytes=in.readAllBytes();}
                if(!new String(bytes,java.nio.charset.StandardCharsets.UTF_8).contains("org.eclipse.kura.web.shared.model.GwtRemoteRenewal")){continue;}
                var policy=com.google.gwt.user.server.rpc.SerializationPolicyLoader.loadFromStream(new java.io.ByteArrayInputStream(bytes),null);
                for(var value:List.of(current,unknown,rejected)) {
                    String encoded=com.google.gwt.user.server.rpc.jakarta.RPC.encodeResponseForSuccess(method,value,policy);assertTrue(encoded.startsWith("//OK"));assertFalse(encoded.contains("PRIVATE KEY"));
                }
                assertTrue(com.google.gwt.user.server.rpc.jakarta.RPC.encodeResponseForSuccess(listMethod,history,policy).startsWith("//OK"));policies++;
            }
        }
        assertTrue(policies>0,"A current built policy must support the new renewal DTO and ArrayList; no permissive policy stub");
    }
}
