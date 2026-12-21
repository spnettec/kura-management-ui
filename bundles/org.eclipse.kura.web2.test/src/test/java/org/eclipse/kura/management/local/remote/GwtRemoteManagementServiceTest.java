/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.Map;
import java.util.UUID;
import org.eclipse.kura.management.RemoteManagementService;
import org.eclipse.kura.web.server.GwtRemoteManagementServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.Test;

class GwtRemoteManagementServiceTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temporary;
    static class Servlet extends GwtRemoteManagementServiceImpl {
        private static final long serialVersionUID=1L;
        final RemoteManagementService service; boolean installed=true;boolean tokenAccepted=true;int checks;
        java.nio.file.Path root;int identityLookups;
        Servlet(RemoteManagementService service) { this.service=service; }
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            checks++;if (!tokenAccepted) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        void request(jakarta.servlet.http.HttpServletRequest request) { this.perThreadRequest=new ThreadLocal<>();this.perThreadRequest.set(request); }
        @Override protected boolean agentInstalled() { return installed; }
        @Override protected RemoteManagementService remoteService() { return service; }
        @Override protected RemoteIdentityStore identityStore() { identityLookups++;return new RemoteIdentityStore(root); }
    }
    static Map<String,String> status(String revision) { return Map.of("enabled","false","bound","false","canControl","true","recoveryRequired","false","revision",revision,"connectionState","UNBOUND","activeRequests","0"); }
    @Test void absentPackageAndRejectedTokenNeverCallAnAgentServiceOrGenerateMaterial() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);servlet.installed=false;
        assertThrows(GwtKuraException.class,()->servlet.getRemoteStatus(null));
        assertThrows(GwtKuraException.class,()->servlet.setRemoteEnabled(null,UUID.randomUUID().toString(),true));
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentity(null,UUID.randomUUID().toString(),"gateway"));
        assertThrows(GwtKuraException.class,()->servlet.listIdentityRequests(null));
        assertThrows(GwtKuraException.class,()->servlet.stageCertificates(null,UUID.randomUUID().toString(),"https://console.invalid","public-only","public-only","public-only"));
        assertThrows(GwtKuraException.class,()->servlet.getEnrollmentStatus(null));
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,UUID.randomUUID().toString(),UUID.randomUUID().toString(),"a".repeat(64)));
        assertEquals(7,servlet.checks);assertEquals(0,servlet.identityLookups);verifyNoInteractions(service);
        servlet.installed=true;servlet.tokenAccepted=false;
        assertThrows(GwtKuraException.class,()->servlet.getRemoteStatus(null));
        assertThrows(GwtKuraException.class,()->servlet.setRemoteEnabled(null,UUID.randomUUID().toString(),true));verifyNoInteractions(service);
        assertThrows(GwtKuraException.class,()->servlet.listIdentityRequests(null));
        assertThrows(GwtKuraException.class,()->servlet.stageCertificates(null,UUID.randomUUID().toString(),"https://console.invalid","public-only","public-only","public-only"));
        assertThrows(GwtKuraException.class,()->servlet.getEnrollmentStatus(null));
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,UUID.randomUUID().toString(),UUID.randomUUID().toString(),"a".repeat(64)));
        assertEquals(0,servlet.identityLookups);
    }
    @Test void csrAndPublicRequestRecoveryDoNotRequireAnAgentServiceAndValidationDoesNotPublishBadInputs() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);servlet.root=temporary.resolve("enrollment");
        assertTrue(servlet.listIdentityRequests(null).isEmpty());assertFalse(java.nio.file.Files.exists(servlet.root));
        String id=UUID.randomUUID().toString();var prepared=servlet.prepareIdentity(null,id,"gateway");
        var recovered=servlet.listIdentityRequests(null);assertEquals(1,recovered.size());assertEquals(prepared.getCsrPem(),recovered.get(0).getCsrPem());
        assertThrows(GwtKuraException.class,()->servlet.stageCertificates(null,id,"http://console.invalid","invalid","invalid","invalid"));
        assertFalse(java.nio.file.Files.exists(servlet.root.resolve(id).resolve("certificates")));
        var issuer=CertificateStagingTest.key();
        String ca=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=issuer",issuer.getPublic(),"CN=issuer",issuer,true,null,false,false));
        var publicKey=java.security.KeyFactory.getInstance("EC").generatePublic(new java.security.spec.X509EncodedKeySpec(
                java.nio.file.Files.readAllBytes(servlet.root.resolve(id).resolve("public.der"))));
        String leaf=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=gateway",publicKey,"CN=issuer",issuer,false,
                org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_clientAuth,false,false));
        var staged=servlet.stageCertificates(null,id,"https://console.invalid",leaf,ca,ca);
        assertEquals("CERTIFICATES_STAGED",staged.getStageState());
        assertEquals(staged.getCertificateStageSha256(),servlet.listIdentityRequests(null).get(0).getCertificateStageSha256());
        verifyNoInteractions(service);
    }
    @Test void publicStatusAndUncertainMutationUseOneServiceCallWithoutRetry() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);String revision=UUID.randomUUID().toString();
        when(service.getStatus()).thenReturn(status(revision));var result=servlet.getRemoteStatus(null);
        assertFalse(result.isEnabled());assertTrue(result.canControl());assertEquals("UNBOUND",result.getConnectionState());
        assertEquals(revision,result.getRevision());assertFalse(result.getProperties().containsKey("privateKey"));
        when(service.setEnabled(revision,true)).thenThrow(new RemoteManagementService.Failure(RemoteManagementService.Reason.UNKNOWN));
        assertThrows(GwtKuraException.class,()->servlet.setRemoteEnabled(null,revision,true));
        verify(service,times(1)).getStatus();verify(service,times(1)).setEnabled(revision,true);verifyNoMoreInteractions(service);
    }
    private static org.eclipse.kura.web.shared.model.GwtRemoteIdentity staged(Servlet servlet) throws Exception {
        String id=UUID.randomUUID().toString();servlet.prepareIdentity(null,id,"gateway");
        var issuer=CertificateStagingTest.key();
        String ca=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=issuer",issuer.getPublic(),"CN=issuer",issuer,true,null,false,false));
        var pub=java.security.KeyFactory.getInstance("EC").generatePublic(new java.security.spec.X509EncodedKeySpec(java.nio.file.Files.readAllBytes(servlet.root.resolve(id).resolve("public.der"))));
        String leaf=CertificateStagingTest.pem(CertificateStagingTest.certificate("CN=gateway",pub,"CN=issuer",issuer,false,org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_clientAuth,false,false));
        return servlet.stageCertificates(null,id,"https://console.invalid",leaf,ca,ca);
    }
    private static Map<String,String> receipt(org.eclipse.kura.web.shared.model.GwtRemoteIdentity staged) {
        return Map.of("bound","true","legacyIdentity","false","recoveryRequired","false","canEnroll","false",
                "acceptedRequestId",staged.getRequestId(),"acceptedStageSha256",staged.getCertificateStageSha256(),"clientCertificateSha256",staged.getClientCertificateSha256());
    }
    private static void login(Servlet servlet,String user) {
        var request=mock(jakarta.servlet.http.HttpServletRequest.class);var session=mock(jakarta.servlet.http.HttpSession.class);
        when(request.getSession(false)).thenReturn(session);
        when(session.getAttribute(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue())).thenReturn(user);servlet.request(request);
    }
    @Test void bindRequiresActualServerSessionAndValidStagedRequestBeforeAgentLookup() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);String revision=UUID.randomUUID().toString(),id=UUID.randomUUID().toString();
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,id,"a".repeat(64)));assertEquals(0,servlet.identityLookups);verifyNoInteractions(service);
        login(servlet,"session-admin");servlet.root=temporary.resolve("stage");
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,"../bad","a".repeat(64)));
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,id,"a".repeat(64)));verifyNoInteractions(service);
        assertFalse(java.nio.file.Files.exists(servlet.root));
        var permissions=org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class.getAnnotation(org.eclipse.kura.web.server.RequiredPermissions.class);
        assertTrue(java.util.Arrays.asList(permissions.value()).contains(org.eclipse.kura.web.shared.KuraPermission.ADMIN));
    }
    @Test void bindSendsAuthenticatedUserAndExactDigestOnlyOnceAndRequiresMatchingReceipt() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);servlet.root=temporary.resolve("stage");login(servlet,"actual-session-admin");
        var staged=staged(servlet);String revision=UUID.randomUUID().toString();
        byte[] key=java.nio.file.Files.readAllBytes(servlet.root.resolve(staged.getRequestId()).resolve("private.pk8"));
        when(service.bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"actual-session-admin")).thenReturn(receipt(staged));
        var result=servlet.bindIdentity(null,revision,staged.getRequestId(),staged.getCertificateStageSha256());
        assertTrue(result.isBound());assertFalse(result.canEnroll());assertEquals(staged.getCertificateStageSha256(),result.getAcceptedStageSha256());
        assertFalse(result.getProperties().containsKey("privateKey"));assertArrayEquals(key,java.nio.file.Files.readAllBytes(servlet.root.resolve(staged.getRequestId()).resolve("private.pk8")));
        verify(service,times(1)).bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"actual-session-admin");verifyNoMoreInteractions(service);
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,staged.getRequestId(),"a".repeat(64)));verifyNoMoreInteractions(service);
    }
    @Test void mismatchedOrUncertainBindNeedsSeparateReceiptReadWithoutAutomaticRetry() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);servlet.root=temporary.resolve("stage");login(servlet,"admin");var staged=staged(servlet);
        var wrong=new java.util.HashMap<>(receipt(staged));wrong.put("acceptedRequestId",UUID.randomUUID().toString());String revision=UUID.randomUUID().toString();
        when(service.bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"admin")).thenReturn(wrong);
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,staged.getRequestId(),staged.getCertificateStageSha256()));
        verify(service,times(1)).bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"admin");verifyNoMoreInteractions(service);
        when(service.getEnrollmentStatus()).thenReturn(receipt(staged));assertEquals(staged.getRequestId(),servlet.getEnrollmentStatus(null).getAcceptedRequestId());
        when(service.bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"admin")).thenThrow(new RemoteManagementService.Failure(RemoteManagementService.Reason.UNKNOWN));
        assertThrows(GwtKuraException.class,()->servlet.bindIdentity(null,revision,staged.getRequestId(),staged.getCertificateStageSha256()));
        verify(service,times(2)).bindIdentity(revision,staged.getRequestId(),staged.getCertificateStageSha256(),"admin");verify(service,times(1)).getEnrollmentStatus();verifyNoMoreInteractions(service);
    }

    @Test void emptyAndPopulatedRequestsSerializeWithTheProductionGwtPolicy() throws Exception {
        var service=mock(RemoteManagementService.class);var servlet=new Servlet(service);servlet.root=temporary.resolve("requests");
        var empty=servlet.listIdentityRequests(null);assertTrue(empty.isEmpty());
        servlet.prepareIdentity(null,UUID.randomUUID().toString(),"gateway");var populated=servlet.listIdentityRequests(null);assertEquals(1,populated.size());
        var method=org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class.getMethod("listIdentityRequests",GwtXSRFToken.class);
        var location=org.eclipse.kura.web.shared.service.GwtRemoteManagementService.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        int policies=0;
        try(var jar=new java.util.jar.JarFile(java.nio.file.Path.of(location).toFile())) {
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement();if(!entry.getName().endsWith(".gwt.rpc")) {continue;}
                byte[] bytes;try(var in=jar.getInputStream(entry)) {bytes=in.readAllBytes();}
                String definition=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
                if(!definition.contains("org.eclipse.kura.web.shared.model.GwtRemoteIdentity")
                        || !definition.contains("org.eclipse.kura.web.shared.model.GwtRemoteEnrollment")) {continue;}
                var policy=com.google.gwt.user.server.rpc.SerializationPolicyLoader.loadFromStream(new java.io.ByteArrayInputStream(bytes),null);
                for(var values:java.util.List.of(empty,populated)) {
                    String encoded=com.google.gwt.user.server.rpc.jakarta.RPC.encodeResponseForSuccess(method,values,policy);
                    assertTrue(encoded.startsWith("//OK"));assertFalse(encoded.contains("PRIVATE KEY"));
                }
                policies++;
            }
        }
        assertTrue(policies>0,"The built GWT enrollment policy must be exercised, not a permissive test stub");verifyNoInteractions(service);
    }

}
