/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CertificateStagingTest {
    @TempDir Path temporary;
    static KeyPair key() throws Exception {
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));return generator.generateKeyPair();
    }
    static X509Certificate certificate(String subject,PublicKey publicKey,String issuer,KeyPair issuerKey,
            boolean ca,KeyPurposeId purpose,boolean expired,boolean unknownCritical) throws Exception {
        long now=System.currentTimeMillis();
        var builder=new JcaX509v3CertificateBuilder(new X500Name(issuer),new BigInteger(120,new java.security.SecureRandom()),
                new Date(now-86400000L),new Date(now+(expired ? -10000L : 86400000L)),new X500Name(subject),publicKey);
        builder.addExtension(Extension.basicConstraints,true,new BasicConstraints(ca));
        builder.addExtension(Extension.keyUsage,true,new KeyUsage(ca ? KeyUsage.keyCertSign|KeyUsage.cRLSign : KeyUsage.digitalSignature));
        if (purpose!=null) { builder.addExtension(Extension.extendedKeyUsage,false,new ExtendedKeyUsage(purpose)); }
        if (unknownCritical) { builder.addExtension(new org.bouncycastle.asn1.ASN1ObjectIdentifier("1.2.3.4.5"),true,new org.bouncycastle.asn1.DERUTF8String("unknown")); }
        return new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKey.getPrivate())));
    }
    static String pem(X509Certificate cert) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(cert.getEncoded())+"\n-----END CERTIFICATE-----\n";
    }
    static Map<String,byte[]> snapshot(Path root) throws Exception {
        var values=new java.util.TreeMap<String,byte[]>();
        try (var paths=Files.walk(root)) { for (Path p:paths.filter(Files::isRegularFile).collect(java.util.stream.Collectors.toList())) { values.put(root.relativize(p).toString(),Files.readAllBytes(p)); } }
        return values;
    }
    static void same(Map<String,byte[]> before,Path root) throws Exception {
        var after=snapshot(root);assertEquals(before.keySet(),after.keySet());for(String key:before.keySet()) { assertArrayEquals(before.get(key),after.get(key),key); }
    }
    @Test void validatesIndependentTrustRootsAndStagesOnlyPublicMaterialIdempotently() throws Exception {
        Path root=temporary.resolve("enrollment");var store=new RemoteIdentityStore(root);String id=UUID.randomUUID().toString();
        var prepared=store.prepare(id,"gateway");byte[] privateKey=Files.readAllBytes(root.resolve(id).resolve("private.pk8"));
        PublicKey publicKey=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Files.readAllBytes(root.resolve(id).resolve("public.der"))));
        var issuer=key();var server=key();String ca=pem(certificate("CN=issuer",issuer.getPublic(),"CN=issuer",issuer,true,null,false,false));
        String trust=pem(certificate("CN=console-trust",server.getPublic(),"CN=console-trust",server,true,null,false,false));
        String leaf=pem(certificate("CN=gateway",publicKey,"CN=issuer",issuer,false,KeyPurposeId.id_kp_clientAuth,false,false));
        var staged=store.stageCertificates(id,"https://console.example.invalid:8443",leaf,ca,trust);
        assertEquals("CERTIFICATES_STAGED",staged.getStageState());assertEquals(prepared.getPublicKeySha256(),staged.getPublicKeySha256());
        assertNotEquals(staged.getProperties().get("issuerCaSha256"),staged.getProperties().get("consoleCaSha256"));
        assertNotNull(staged.getNotAfter());assertEquals(64,staged.getCertificateStageSha256().length());
        var before=snapshot(root);
        assertEquals(staged.getCertificateStageSha256(),store.stageCertificates(id,"https://console.example.invalid:8443","\n"+leaf,ca+"\n",trust).getCertificateStageSha256());
        assertEquals(staged.getCertificateStageSha256(),store.list().get(0).getCertificateStageSha256());same(before,root);
        assertArrayEquals(privateKey,Files.readAllBytes(root.resolve(id).resolve("private.pk8")));
        assertFalse(staged.getProperties().keySet().stream().anyMatch(k -> k.toLowerCase().contains("private")));
        Path stage=root.resolve(id).resolve("certificates");
        try(var files=Files.list(stage)) { for(Path p:files.collect(java.util.stream.Collectors.toList())) { assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(p)); } }
        assertEquals(PosixFilePermissions.fromString("rwx------"),Files.getPosixFilePermissions(stage));
    }
    @Test void rejectsWrongIdentityPurposeTimeTrustAndUnsafeInputsBeforePublishingAnything() throws Exception {
        Path root=temporary.resolve("enrollment");var store=new RemoteIdentityStore(root);String id=UUID.randomUUID().toString();store.prepare(id,"gateway");
        PublicKey pub=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Files.readAllBytes(root.resolve(id).resolve("public.der"))));
        var caKey=key();String ca=pem(certificate("CN=issuer",caKey.getPublic(),"CN=issuer",caKey,true,null,false,false));
        var foreign=key();String other=pem(certificate("CN=foreign",foreign.getPublic(),"CN=foreign",foreign,true,null,false,false));
        String good=pem(certificate("CN=gateway",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,false,false));
        var before=snapshot(root);
        for (String bad:java.util.List.of(
                pem(certificate("CN=gateway",key().getPublic(),"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,false,false)),
                pem(certificate("CN=other",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,false,false)),
                pem(certificate("CN=GATEWAY",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,false,false)),
                pem(certificate("CN=gateway",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_serverAuth,false,false)),
                pem(certificate("CN=gateway",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,true,false)),
                pem(certificate("CN=gateway",pub,"CN=issuer",caKey,false,KeyPurposeId.id_kp_clientAuth,false,true)),
                good+good,good+"junk",good+"-----BEGIN PRIVATE KEY-----\nnot-a-certificate\n-----END PRIVATE KEY-----\n","x".repeat(65537))) {
            assertThrows(Exception.class,()->store.stageCertificates(id,"https://console.invalid",bad,ca,ca));same(before,root);
        }
        assertThrows(Exception.class,()->store.stageCertificates(id,"https://console.invalid",good,other,ca));
        assertThrows(Exception.class,()->store.stageCertificates(id,"https://console.invalid",good,ca,good));
        for(String endpoint:java.util.List.of("http://console.invalid","https://user:secret@console.invalid","https://console.invalid/path","https://console.invalid?token=value","https://console.invalid:0")) {
            assertThrows(Exception.class,()->store.stageCertificates(id,endpoint,good,ca,ca));same(before,root);
        }
        assertFalse(Files.exists(root.resolve(id).resolve("certificates")));
    }
    @Test void intermediateChainsAreValidatedAndChangedOrPartialStagesAreNeverOverwritten() throws Exception {
        Path root=temporary.resolve("enrollment");var store=new RemoteIdentityStore(root);String id=UUID.randomUUID().toString();store.prepare(id,"gateway");
        var pub=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Files.readAllBytes(root.resolve(id).resolve("public.der"))));
        var rootKey=key();var intermediateKey=key();String ca=pem(certificate("CN=root",rootKey.getPublic(),"CN=root",rootKey,true,null,false,false));
        String intermediate=pem(certificate("CN=issuer",intermediateKey.getPublic(),"CN=root",rootKey,true,null,false,false));
        String leaf=pem(certificate("CN=gateway",pub,"CN=issuer",intermediateKey,false,KeyPurposeId.id_kp_clientAuth,false,false));
        store.stageCertificates(id,"https://console.invalid",leaf+intermediate+ca,ca,ca);var before=snapshot(root);
        String changed=pem(certificate("CN=gateway",pub,"CN=issuer",intermediateKey,false,KeyPurposeId.id_kp_clientAuth,false,false));
        assertThrows(Exception.class,()->store.stageCertificates(id,"https://console.invalid",changed+intermediate,ca,ca));same(before,root);
        String partial=UUID.randomUUID().toString();store.prepare(partial,"gateway");
        Files.createDirectory(root.resolve(partial).resolve("certificates"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var partialBefore=snapshot(root);assertThrows(Exception.class,()->store.stageCertificates(partial,"https://console.invalid",leaf+intermediate,ca,ca));same(partialBefore,root);
        var view=store.list().stream().filter(v -> partial.equals(v.getRequestId())).findFirst().orElseThrow();
        assertEquals("RECOVERY_REQUIRED",view.getStageState());assertNull(view.getCsrPem());
        String orphan=UUID.randomUUID().toString();Files.createDirectory(root.resolve(orphan),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        assertEquals(3,store.list().size());assertFalse(Files.exists(root.resolve(orphan).resolve("private.pk8")));
    }
    @Test void changedPrivateKeyOrCsrIsRetainedAndNeverAcceptedAsMatchingMaterial() throws Exception {
        Path root=temporary.resolve("enrollment");var store=new RemoteIdentityStore(root);String id=UUID.randomUUID().toString();
        var first=store.prepare(id,"gateway");var issuer=key();String ca=pem(certificate("CN=issuer",issuer.getPublic(),"CN=issuer",issuer,true,null,false,false));
        var pub=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Files.readAllBytes(root.resolve(id).resolve("public.der"))));
        String leaf=pem(certificate("CN=gateway",pub,"CN=issuer",issuer,false,KeyPurposeId.id_kp_clientAuth,false,false));
        Files.write(root.resolve(id).resolve("private.pk8"),key().getPrivate().getEncoded());var before=snapshot(root);
        assertThrows(Exception.class,()->store.stageCertificates(id,"https://console.invalid",leaf,ca,ca));same(before,root);
        String second=UUID.randomUUID().toString();store.prepare(second,"gateway");
        Files.writeString(root.resolve(second).resolve("request.pem"),first.getCsrPem());var changed=snapshot(root);
        assertThrows(Exception.class,()->store.prepare(second,"gateway"));same(changed,root);
        assertTrue(store.list().stream().allMatch(v -> "RECOVERY_REQUIRED".equals(v.getStageState())));
        assertFalse(Files.exists(root.resolve(id).resolve("certificates")));
    }
}
