/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Stream;

import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;

/** Independent of agent, Kura keystores, ConfigAdmin and snapshot storage. */
public final class RemoteIdentityStore {
    // GWT and REST create separate stores for the same trusted Kura data directory.
    // Serialize in this bundle before opening the lock file. Overlapping JVM FileLocks
    // throw instead of queuing, even for two simultaneous list operations.
    private static final ConcurrentMap<Path, Object> LOCKS = new ConcurrentHashMap<>();
    private final Path root;
    private static final int LIMIT = 8;

    public RemoteIdentityStore(Path root) { this.root = root.toAbsolutePath().normalize(); }

    public PublicIdentity prepare(String requestId, String gatewayId) throws Exception {
        if (requestId == null || !UUID.fromString(requestId).toString().equals(requestId)
                || gatewayId == null || !gatewayId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("INVALID_ARGUMENT");
        }
        return locked(() -> prepareLocked(requestId,gatewayId));
    }

    private <T> T locked(Callable<T> action) throws Exception {
        synchronized (LOCKS.computeIfAbsent(this.root, ignored -> new Object())) {
            directory(this.root);
            Path lock = this.root.resolve(".enrollment.lock");
            try (FileChannel channel = FileChannel.open(lock, java.util.Set.of(StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    FileLock guard = channel.tryLock()) {
                if (guard == null) { throw new IOException("CONFLICT"); }
                privateFile(lock, 0);
                return action.call();
            }
        }
    }

    private PublicIdentity prepareLocked(String requestId, String gatewayId) throws Exception {
            Path slot = this.root.resolve(requestId);
            if (Files.exists(slot, LinkOption.NOFOLLOW_LINKS)) {
                PublicIdentity view=publicView(slot,requestId);
                if (!gatewayId.equals(view.getGatewayId())) { throw new IOException("CONFLICT"); }
                return view;
            }
            try (Stream<Path> paths = Files.list(this.root)) {
                if (paths.filter(p -> !p.getFileName().toString().equals(".enrollment.lock")).count() >= LIMIT) {
                    throw new IOException("RESOURCE_EXHAUSTED");
                }
            }
            // A partially generated request is retained and cannot regenerate a different key on retry.
            directory(slot);
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var pair = generator.generateKeyPair();
            var subject = new X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, gatewayId).build();
            byte[] csr = new JcaPKCS10CertificationRequestBuilder(subject, pair.getPublic())
                    .build(new JcaContentSignerBuilder("SHA256withECDSA").build(pair.getPrivate())).getEncoded();
            byte[] encoded = pair.getPrivate().getEncoded();
            try { write(slot.resolve("private.pk8"), encoded); }
            finally { java.util.Arrays.fill(encoded, (byte) 0); }
            write(slot.resolve("public.der"), pair.getPublic().getEncoded());
            write(slot.resolve("request.pem"), pem("CERTIFICATE REQUEST", csr).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            write(slot.resolve("gateway.id"), gatewayId.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            write(slot.resolve("complete"), "kura.remote.identity.v1\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return read(slot, requestId, gatewayId);
    }

    /** Recover public CSR material without generating a replacement key. */
    public List<PublicIdentity> list() throws Exception {
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { return List.of(); }
        return locked(() -> {
            List<Path> slots;
            try (Stream<Path> paths=Files.list(this.root)) {
                slots=paths.filter(p -> !p.getFileName().toString().equals(".enrollment.lock")).sorted().collect(java.util.stream.Collectors.toList());
            }
            if (slots.size()>LIMIT) { throw new IOException("RESOURCE_EXHAUSTED"); }
            List<PublicIdentity> result=new ArrayList<>();
            for (Path slot:slots) {
                String id=slot.getFileName().toString();validId(id);
                try { result.add(publicView(slot,id)); }
                catch (Exception error) {
                    PublicIdentity incomplete=new PublicIdentity();incomplete.set("requestId",id);
                    incomplete.set("stageState","RECOVERY_REQUIRED");result.add(incomplete);
                }
            }
            return result;
        });
    }

    public PublicIdentity stageCertificates(String id,String endpoint,String client,String issuer,String console) throws Exception {
        validId(id);
        if (!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("CONFLICT"); }
        return locked(() -> {
            Path slot=this.root.resolve(id);PublicIdentity view=publicView(slot,id);
            CertificateMaterial material=CertificateMaterial.validate(endpoint,client,issuer,console,
                    Files.readAllBytes(slot.resolve("public.der")),view.getGatewayId());
            com.google.gson.JsonObject manifest=new com.google.gson.JsonObject();
            manifest.addProperty("schema","yofc.kura.remote.certificates.v1");manifest.addProperty("requestId",id);
            manifest.addProperty("gatewayId",view.getGatewayId());manifest.addProperty("endpoint",material.endpoint);
            manifest.addProperty("publicKeySha256",view.getPublicKeySha256());manifest.addProperty("clientCertificateSha256",material.clientSha256);
            manifest.addProperty("issuerCaSha256",material.issuerSha256);manifest.addProperty("consoleCaSha256",material.consoleSha256);
            manifest.addProperty("notAfter",material.notAfter);
            byte[] record=manifest.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            var values=new java.util.LinkedHashMap<String,byte[]>();
            values.put("client-chain.pem",material.clientChain.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            values.put("issuer-ca.pem",material.issuerCa.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            values.put("console-ca.pem",material.consoleCa.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            values.put("manifest.json",record);
            values.put("complete",(CertificateMaterial.hash(record)+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            Path stage=slot.resolve("certificates");
            if (Files.exists(stage,LinkOption.NOFOLLOW_LINKS)) {
                directory(stage);exactFiles(stage,values.keySet());
                for (var entry:values.entrySet()) {
                    privateFile(stage.resolve(entry.getKey()),65536);
                    if (!MessageDigest.isEqual(entry.getValue(),Files.readAllBytes(stage.resolve(entry.getKey())))) { throw new IOException("CONFLICT"); }
                }
            } else {
                // Incomplete writes are retained; a retry must never overwrite partial public material.
                directory(stage);for (var entry:values.entrySet()) { write(stage.resolve(entry.getKey()),entry.getValue()); }
            }
            return publicView(slot,id);
        });
    }

    /** Read and revalidate this exact staged request; never create a new key or stage. */
    public PublicIdentity staged(String id,String expectedSha256) throws Exception {
        validId(id);
        if(expectedSha256==null || !expectedSha256.matches("[0-9a-f]{64}")) { throw new IllegalArgumentException("INVALID_ARGUMENT"); }
        if(!Files.exists(this.root,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("CONFLICT"); }
        return locked(() -> {
            PublicIdentity view=publicView(this.root.resolve(id),id);
            if(!"CERTIFICATES_STAGED".equals(view.getStageState()) || !expectedSha256.equals(view.getCertificateStageSha256())) {
                throw new IOException("CONFLICT");
            }
            return view;
        });
    }

    private PublicIdentity publicView(Path slot,String id) throws Exception {
        if (!Files.exists(slot,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("CONFLICT"); }
        directory(slot);privateFile(slot.resolve("gateway.id"),128);
        String gateway=Files.readString(slot.resolve("gateway.id"));
        if (!gateway.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) { throw new IOException("CONFLICT"); }
        PublicIdentity view=read(slot,id,gateway);verifyPair(slot,id,gateway);Path stage=slot.resolve("certificates");
        if (Files.exists(stage,LinkOption.NOFOLLOW_LINKS)) {
            directory(stage);exactFiles(stage,Set.of("client-chain.pem","issuer-ca.pem","console-ca.pem","manifest.json","complete"));
            for (String name:List.of("client-chain.pem","issuer-ca.pem","console-ca.pem","manifest.json","complete")) { privateFile(stage.resolve(name),65536); }
            byte[] bytes=Files.readAllBytes(stage.resolve("manifest.json"));String digest=CertificateMaterial.hash(bytes);
            if (!Files.readString(stage.resolve("complete")).equals(digest+"\n")) { throw new IOException("CONFLICT"); }
            var record=new com.google.gson.JsonParser().parse(new String(bytes,java.nio.charset.StandardCharsets.US_ASCII)).getAsJsonObject();
            if (!record.entrySet().stream().map(java.util.Map.Entry::getKey).collect(java.util.stream.Collectors.toSet())
                    .equals(Set.of("schema","requestId","gatewayId","endpoint","publicKeySha256","clientCertificateSha256","issuerCaSha256","consoleCaSha256","notAfter"))) {
                throw new IOException("CONFLICT");
            }
            CertificateMaterial material=CertificateMaterial.validate(record.get("endpoint").getAsString(),
                    Files.readString(stage.resolve("client-chain.pem")),Files.readString(stage.resolve("issuer-ca.pem")),
                    Files.readString(stage.resolve("console-ca.pem")),Files.readAllBytes(slot.resolve("public.der")),gateway);
            if (!"yofc.kura.remote.certificates.v1".equals(record.get("schema").getAsString())
                    || !id.equals(record.get("requestId").getAsString()) || !gateway.equals(record.get("gatewayId").getAsString())
                    || !view.getPublicKeySha256().equals(record.get("publicKeySha256").getAsString())
                    || !material.clientSha256.equals(record.get("clientCertificateSha256").getAsString())
                    || !material.issuerSha256.equals(record.get("issuerCaSha256").getAsString())
                    || !material.consoleSha256.equals(record.get("consoleCaSha256").getAsString())
                    || !material.notAfter.equals(record.get("notAfter").getAsString())) { throw new IOException("CONFLICT"); }
            view.set("stageState","CERTIFICATES_STAGED");view.set("certificateStageSha256",digest);
            for (String key:List.of("endpoint","clientCertificateSha256","consoleCaSha256","issuerCaSha256","notAfter")) { view.set(key,record.get(key).getAsString()); }
        }
        return view;
    }
    private void verifyPair(Path slot,String id,String gateway) throws Exception {
        byte[] publicBytes=Files.readAllBytes(slot.resolve("public.der"));
        String request=Files.readString(slot.resolve("request.pem"));
        String begin="-----BEGIN CERTIFICATE REQUEST-----\n",end="-----END CERTIFICATE REQUEST-----\n";
        if (!request.startsWith(begin) || !request.endsWith(end)) { throw new IOException("CONFLICT"); }
        byte[] csrBytes=Base64.getDecoder().decode(request.substring(begin.length(),request.length()-end.length()).replace("\n",""));
        var csr=new org.bouncycastle.pkcs.PKCS10CertificationRequest(csrBytes);
        var subject=new X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN,gateway).build();
        if (!MessageDigest.isEqual(publicBytes,csr.getSubjectPublicKeyInfo().getEncoded())
                || !MessageDigest.isEqual(subject.getEncoded(),csr.getSubject().getEncoded())
                || !csr.isSignatureValid(new org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder().build(csr.getSubjectPublicKeyInfo()))) {
            throw new IOException("CONFLICT");
        }
        byte[] encoded=Files.readAllBytes(slot.resolve("private.pk8"));
        java.security.PrivateKey key;
        try { key=java.security.KeyFactory.getInstance("EC").generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(encoded)); }
        finally { java.util.Arrays.fill(encoded,(byte)0); }
        var verifier=java.security.Signature.getInstance("SHA256withECDSA");verifier.initSign(key);
        byte[] challenge=("kura.remote.enrollment.keypair.v1\n"+id).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        verifier.update(challenge);byte[] signature=verifier.sign();
        verifier.initVerify(java.security.KeyFactory.getInstance("EC").generatePublic(new java.security.spec.X509EncodedKeySpec(publicBytes)));
        verifier.update(challenge);if (!verifier.verify(signature)) { throw new IOException("CONFLICT"); }
    }
    private static void validId(String id) {
        if (id==null || !UUID.fromString(id).toString().equals(id)) { throw new IllegalArgumentException("INVALID_ARGUMENT"); }
    }
    private static void exactFiles(Path directory,Set<String> expected) throws IOException {
        try (Stream<Path> entries=Files.list(directory)) {
            if (!entries.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()).equals(expected)) { throw new IOException("CONFLICT"); }
        }
    }

    private PublicIdentity read(Path slot, String id, String gateway) throws Exception {
        directory(slot);
        for (String name : List.of("private.pk8", "public.der", "request.pem", "gateway.id", "complete")) {
            privateFile(slot.resolve(name), 16384);
        }
        if (!Files.readString(slot.resolve("complete")).equals("kura.remote.identity.v1\n")
                || !Files.readString(slot.resolve("gateway.id")).equals(gateway)) {
            throw new IOException("CONFLICT");
        }
        PublicIdentity view = new PublicIdentity();
        view.set("requestId", id); view.set("gatewayId", gateway);
        view.set("csrPem", Files.readString(slot.resolve("request.pem")));
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(slot.resolve("public.der")));
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) { hex.append(String.format("%02x", b & 255)); }
        view.set("publicKeySha256", hex.toString());
        return view;
    }

    private void directory(Path path) throws IOException {
        // The deployment chooses an existing private data parent; never follow a caller-supplied path.
        if (Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent())) { throw new IOException("FORBIDDEN"); }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            sync(path.getParent());
        }
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isDirectory() || !info.permissions().equals(PosixFilePermissions.fromString("rwx------"))
                || !info.owner().equals(Files.getOwner(this.root.getParent()))) { throw new IOException("FORBIDDEN"); }
    }

    private void privateFile(Path path, long limit) throws IOException {
        PosixFileAttributes info = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isRegularFile() || !info.owner().equals(Files.getOwner(this.root))
                || !info.permissions().equals(PosixFilePermissions.fromString("rw-------")) || info.size() > limit
                || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) {
            throw new IOException("FORBIDDEN");
        }
    }

    private static void write(Path path, byte[] bytes) throws IOException {
        try (FileChannel out = FileChannel.open(path, java.util.Set.of(StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) { out.write(buffer); }
            out.force(true);
        }
        sync(path.getParent());
    }

    private static void sync(Path path) throws IOException {
        try (FileChannel directory = FileChannel.open(path, StandardOpenOption.READ)) { directory.force(true); }
    }

    private static String pem(String type, byte[] value) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(value)
                + "\n-----END " + type + "-----\n";
    }
}
