// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

/** Keep previews containing credentials bound to the exact request without exposing a public password digest. */
final class PrivatePreview {
    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKey key;

    PrivatePreview() {
        try { key = KeyGenerator.getInstance(ALGORITHM).generateKey(); }
        catch (GeneralSecurityException unavailable) { throw new IllegalStateException(unavailable); }
    }

    String bind(String input) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(ALGORITHM);
        mac.init(key);
        return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
    }
}
