/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.eclipse.kura.management.local.KeyException;
import org.eclipse.kura.system.SystemService;

abstract class KeyAccess {
    protected IdentityService identities;
    protected SystemService system;

    // A UI adapter supplies the principal from its authenticated session. Check
    // current business permissions on every call, including receipt lookups.
    protected void authorize(String principal) throws KeyException {
        if (principal == null || principal.isBlank() || principal.getBytes(StandardCharsets.UTF_8).length > 128
                || principal.chars().anyMatch(Character::isISOControl)) {
            throw new KeyException(KeyException.Reason.ILLEGAL_ACCESS);
        }
        try {
            identities.checkPermission(principal, new Permission("kura.admin"));
        } catch (Exception denied) {
            throw new KeyException(KeyException.Reason.ILLEGAL_ACCESS);
        }
    }

    protected Path dataDirectory() throws Exception {
        String path = system.getKuraDataDirectory();
        if (path == null || !Path.of(path).isAbsolute()) { throw new IllegalStateException(); }
        return Path.of(path).toRealPath();
    }
}
