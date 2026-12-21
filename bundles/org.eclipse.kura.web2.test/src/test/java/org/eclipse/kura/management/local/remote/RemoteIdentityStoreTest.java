/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.UUID;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteIdentityStoreTest {
    @TempDir Path temporary;
    @Test void realCsrIsSignedByTheGeneratedPrivateKeyAndReplayKeepsItsIdentity() throws Exception {
        Path root = temporary.resolve("enrollment");
        String id = UUID.randomUUID().toString();
        var first = new RemoteIdentityStore(root).prepare(id, "gateway-001");
        var second = new RemoteIdentityStore(root).prepare(id, "gateway-001");
        assertEquals(first.getCsrPem(), second.getCsrPem());
        assertEquals(first.getPublicKeySha256(), second.getPublicKeySha256());
        var csr = new PKCS10CertificationRequest(Base64.getMimeDecoder().decode(first.getCsrPem()
                .replace("-----BEGIN CERTIFICATE REQUEST-----", "").replace("-----END CERTIFICATE REQUEST-----", "")));
        assertTrue(csr.isSignatureValid(new JcaContentVerifierProviderBuilder().build(csr.getSubjectPublicKeyInfo())));
        assertEquals("CN=gateway-001", csr.getSubject().toString());
        Path key = root.resolve(id).resolve("private.pk8");
        var privateKey = java.security.KeyFactory.getInstance("EC").generatePrivate(
                new java.security.spec.PKCS8EncodedKeySpec(Files.readAllBytes(key)));
        var publicKey = java.security.KeyFactory.getInstance("EC").generatePublic(
                new java.security.spec.X509EncodedKeySpec(csr.getSubjectPublicKeyInfo().getEncoded()));
        var signer = java.security.Signature.getInstance("SHA256withECDSA"); signer.initSign(privateKey);
        signer.update(new byte[] { 1, 2, 3 }); byte[] signature = signer.sign();
        signer.initVerify(publicKey); signer.update(new byte[] { 1, 2, 3 }); assertTrue(signer.verify(signature));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(key));
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(key.getParent()));
        assertEquals(java.util.Set.of("requestId", "gatewayId", "csrPem", "publicKeySha256"), first.getProperties().keySet());
    }

    @Test void changedTargetPartialRequestsAndPublicPrivateKeyAreRefusedWithoutRegeneration() throws Exception {
        Path root = temporary.resolve("enrollment"); var store = new RemoteIdentityStore(root);
        String id = UUID.randomUUID().toString(); store.prepare(id, "gateway");
        byte[] original = Files.readAllBytes(root.resolve(id).resolve("private.pk8"));
        assertThrows(Exception.class, () -> store.prepare(id, "other"));
        Files.setPosixFilePermissions(root.resolve(id).resolve("private.pk8"), PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(Exception.class, () -> store.prepare(id, "gateway"));
        assertArrayEquals(original, Files.readAllBytes(root.resolve(id).resolve("private.pk8")));
        String partial = UUID.randomUUID().toString();
        Files.createDirectory(root.resolve(partial), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        assertThrows(Exception.class, () -> store.prepare(partial, "gateway"));
        assertFalse(Files.exists(root.resolve(partial).resolve("private.pk8")));
    }

    @Test void rejectsUnsafeTargetsSymlinksAndExcessRequests() throws Exception {
        Path root = temporary.resolve("enrollment"); var store = new RemoteIdentityStore(root);
        assertThrows(Exception.class, () -> store.prepare("../escape", "gateway"));
        assertThrows(Exception.class, () -> store.prepare(UUID.randomUUID().toString(), "gateway,CN=other"));
        assertFalse(Files.exists(root));
        for (int i = 0; i < 8; i++) { store.prepare(UUID.randomUUID().toString(), "gateway"); }
        assertThrows(Exception.class, () -> store.prepare(UUID.randomUUID().toString(), "gateway"));
        Path link = temporary.resolve("link"); Files.createSymbolicLink(link, root);
        assertThrows(Exception.class, () -> new RemoteIdentityStore(link).prepare(UUID.randomUUID().toString(), "gateway"));
    }
}
