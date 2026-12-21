/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.CertPathValidator;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Offline public material validation; no key export, URL access, CRL or OCSP fetch. */
final class CertificateMaterial {
    private static final Pattern PEM = Pattern.compile("-----BEGIN CERTIFICATE-----\\r?\\n([A-Za-z0-9+/=\\r\\n]+)-----END CERTIFICATE-----");
    final String endpoint, clientChain, issuerCa, consoleCa, clientSha256, issuerSha256, consoleSha256, notAfter;

    private CertificateMaterial(String endpoint, List<X509Certificate> chain,
            List<X509Certificate> issuer, List<X509Certificate> console) throws Exception {
        this.endpoint=endpoint;this.clientChain=pem(chain);this.issuerCa=pem(issuer);this.consoleCa=pem(console);
        if (this.clientChain.length()>65536 || this.issuerCa.length()>65536 || this.consoleCa.length()>65536) { throw invalid(); }
        this.clientSha256=hash(chain.get(0).getEncoded());
        this.issuerSha256=hash(this.issuerCa.getBytes(StandardCharsets.US_ASCII));
        this.consoleSha256=hash(this.consoleCa.getBytes(StandardCharsets.US_ASCII));
        this.notAfter=chain.get(0).getNotAfter().toInstant().toString();
    }

    static CertificateMaterial validate(String endpoint, String client, String issuer, String console,
            byte[] expectedPublic, String gateway) throws Exception {
        if (endpoint==null || endpoint.length()>512) { throw invalid(); }
        URI uri=URI.create(endpoint);
        if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null
                || uri.getQuery()!=null || uri.getFragment()!=null || uri.getPort()==0 || uri.getPort()>65535
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) { throw invalid(); }
        List<X509Certificate> chain=parse(client), issuerRoots=anchors(issuer), consoleRoots=anchors(console);
        X509Certificate leaf=chain.get(0);
        var subject=org.bouncycastle.asn1.x500.X500Name.getInstance(leaf.getSubjectX500Principal().getEncoded());
        var commonNames=subject.getRDNs(org.bouncycastle.asn1.x500.style.BCStyle.CN);
        if (leaf.getBasicConstraints()>=0 || !MessageDigest.isEqual(expectedPublic,leaf.getPublicKey().getEncoded())
                || subject.getRDNs().length!=1 || commonNames.length!=1 || commonNames[0].size()!=1
                || !gateway.equals(org.bouncycastle.asn1.x500.style.IETFUtils.valueToString(commonNames[0].getFirst().getValue()))
                || leaf.getExtendedKeyUsage()==null || !leaf.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.2")
                || (leaf.getKeyUsage()!=null && !leaf.getKeyUsage()[0])) { throw invalid(); }
        Set<TrustAnchor> trust=new HashSet<>();for (X509Certificate ca:issuerRoots) { trust.add(new TrustAnchor(ca,null)); }
        List<X509Certificate> path=new ArrayList<>(chain);
        if (issuerRoots.contains(path.get(path.size()-1))) { path.remove(path.size()-1); }
        PKIXParameters parameters=new PKIXParameters(trust);parameters.setRevocationEnabled(false);
        CertPathValidator.getInstance("PKIX").validate(CertificateFactory.getInstance("X.509").generateCertPath(path),parameters);
        return new CertificateMaterial(uri.toASCIIString(),chain,issuerRoots,consoleRoots);
    }

    private static List<X509Certificate> anchors(String input) throws Exception {
        List<X509Certificate> roots=parse(input);
        for (X509Certificate ca:roots) {
            if (ca.getBasicConstraints()<0 || ca.hasUnsupportedCriticalExtension()
                    || (ca.getKeyUsage()!=null && (ca.getKeyUsage().length<=5 || !ca.getKeyUsage()[5]))) { throw invalid(); }
        }
        // Trust anchor order is not significant, but repeat submissions must have stable bytes.
        roots.sort(Comparator.comparing(c -> {
            try { return hash(c.getEncoded()); } catch (Exception e) { throw invalid(); }
        }));
        return roots;
    }

    private static List<X509Certificate> parse(String input) throws Exception {
        if (input==null || input.isBlank() || input.length()>65536 || input.chars().anyMatch(c -> c>127)) { throw invalid(); }
        var matcher=PEM.matcher(input);List<X509Certificate> result=new ArrayList<>();Set<String> hashes=new HashSet<>();int end=0;
        while (matcher.find()) {
            if (!input.substring(end,matcher.start()).isBlank() || result.size()==8) { throw invalid(); }
            byte[] der=Base64.getDecoder().decode(matcher.group(1).replace("\r", "").replace("\n", ""));
            var source=new ByteArrayInputStream(der);
            X509Certificate cert=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(source);
            if (source.available()!=0 || !Arrays.equals(der,cert.getEncoded()) || !hashes.add(hash(der))) { throw invalid(); }
            cert.checkValidity();
            var key=cert.getPublicKey();
            if (!((key instanceof RSAPublicKey && ((RSAPublicKey)key).getModulus().bitLength()>=2048)
                    || (key instanceof ECPublicKey && ((ECPublicKey)key).getParams().getCurve().getField().getFieldSize()>=256))) { throw invalid(); }
            result.add(cert);end=matcher.end();
        }
        if (result.isEmpty() || !input.substring(end).isBlank()) { throw invalid(); }
        return result;
    }

    private static String pem(List<X509Certificate> certificates) throws Exception {
        StringBuilder out=new StringBuilder();
        for (X509Certificate cert:certificates) { out.append("-----BEGIN CERTIFICATE-----\n")
                .append(Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(cert.getEncoded())).append("\n-----END CERTIFICATE-----\n"); }
        return out.toString();
    }
    static String hash(byte[] bytes) throws Exception {
        StringBuilder hex=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes)) { hex.append(String.format("%02x",b&255)); }return hex.toString();
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_ARGUMENT"); }
}
