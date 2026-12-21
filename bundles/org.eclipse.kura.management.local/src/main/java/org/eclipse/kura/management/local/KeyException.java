/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local;

/** Only public error categories may cross the UI boundary. */
public final class KeyException extends Exception {
    private static final long serialVersionUID = 1L;
    public enum Reason { ILLEGAL_ACCESS, ILLEGAL_ARGUMENT, CONNECTION_FAILURE, INTERNAL_ERROR }
    public final Reason reason;

    public KeyException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }
}
