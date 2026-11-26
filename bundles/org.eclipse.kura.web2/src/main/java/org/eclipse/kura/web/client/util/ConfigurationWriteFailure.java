/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.web.client.util;

import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import com.google.gwt.user.client.rpc.StatusCodeException;

/** A transport failure after submitting a write does not establish that nothing changed. */
final class ConfigurationWriteFailure {
    private ConfigurationWriteFailure() {
    }

    static Throwable normalize(Throwable failure) {
        if (failure instanceof GwtKuraException && ((GwtKuraException) failure).getCode() != null) {
            return failure;
        }
        if (failure instanceof StatusCodeException) {
            int code = ((StatusCodeException) failure).getStatusCode();
            if (code == 401 || code == 403) { return failure; }
        }
        return new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);
    }
    static boolean isOutcomeUnknown(Throwable failure) {
        Throwable normalized = normalize(failure);
        return normalized instanceof GwtKuraException
                && ((GwtKuraException) normalized).getCode() == GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN;
    }
}
