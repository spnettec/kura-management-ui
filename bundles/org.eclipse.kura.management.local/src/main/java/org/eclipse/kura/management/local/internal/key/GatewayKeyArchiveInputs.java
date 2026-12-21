/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

public final class GatewayKeyArchiveInputs {
    private GatewayKeyArchiveInputs() { }
    public static boolean kind(String value) {
        return "LEGACY".equals(value) || "GENERATION".equals(value) || "HANDOFF".equals(value)
                || "ADMISSION".equals(value) || "NOT_DISPATCHED".equals(value);
    }
    public static boolean cursor(String value) {
        if (value == null || value.isEmpty()) { return true; }
        if (value.length() > 51) { return false; }
        int split = value.indexOf(':');
        return split > 0 && kind(value.substring(0, split)) && GatewayKeyInputs.id(value.substring(split + 1));
    }
}
