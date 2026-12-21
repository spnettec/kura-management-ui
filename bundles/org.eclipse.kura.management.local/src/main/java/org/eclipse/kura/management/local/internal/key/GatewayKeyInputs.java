/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

/** Identical browser/server input limits, without storing or hashing passphrases. */
public final class GatewayKeyInputs {
    private GatewayKeyInputs() {
    }

    public static boolean id(String value) {
        return value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }

    public static boolean digest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    public static boolean originalAdmissionClosed(String state,String source,String error) {
        return "NOT_ADMITTED".equals(state) && "ROOT_ADMISSION_CLOSED".equals(source) && "ORIGINAL_ADMISSION_CLOSED".equals(error);
    }

    public static boolean password(String value) {
        if (value == null || value.length() > 512 || value.indexOf('\0') >= 0) {
            return false;
        }
        int characters = 0;
        int bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= 0xd800 && ch <= 0xdbff) {
                if (++i >= value.length() || value.charAt(i) < 0xdc00 || value.charAt(i) > 0xdfff) {
                    return false;
                }
                bytes += 4;
            } else if (ch >= 0xdc00 && ch <= 0xdfff) {
                return false;
            } else {
                bytes += ch < 0x80 ? 1 : ch < 0x800 ? 2 : 3;
            }
            characters++;
        }
        return characters >= 12 && characters <= 256 && bytes <= 1024;
    }
}
