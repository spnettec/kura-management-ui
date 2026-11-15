/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.server.util;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.kura.watchdog.WatchdogService;
import org.eclipse.kura.watchdog.WatchdogStatus;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtSafeHtmlUtils;
import org.eclipse.kura.web.shared.model.GwtGroupedNVPair;

/** Isolates optional watchdog API linkage from the main RPC servlet. */
public final class WatchdogStatusRows {
    private static final String GROUP = "watchdogStatus";

    private WatchdogStatusRows() {
    }

    public static List<GwtGroupedNVPair> collect() throws GwtKuraException {
        return ServiceLocator.applyToServiceOptionally(WatchdogService.class, WatchdogStatusRows::fromProvider);
    }

    public static List<GwtGroupedNVPair> unavailable() {
        List<GwtGroupedNVPair> result = new ArrayList<>();
        result.add(new GwtGroupedNVPair(GROUP, "watchdogSupervisionState", "watchdogStateUnavailable"));
        return result;
    }

    static List<GwtGroupedNVPair> fromProvider(WatchdogService provider) {
        if (provider == null) {
            return new ArrayList<>();
        }
        final WatchdogStatus status;
        try {
            status = provider.getWatchdogStatus();
        } catch (UnsupportedOperationException e) {
            return unavailable();
        }
        if (status == null) {
            return unavailable();
        }
        List<GwtGroupedNVPair> result = new ArrayList<>();
        result.add(new GwtGroupedNVPair(GROUP, "watchdogSupervisionState", stateKey(status)));
        result.add(new GwtGroupedNVPair(GROUP, "watchdogDevice",
                status.getDevicePath().map(GwtSafeHtmlUtils::htmlEscape).orElse("N/A")));
        return result;
    }

    private static String stateKey(WatchdogStatus status) {
        switch (status.getState()) {
        case SUPERVISING: return "watchdogStateSupervising";
        case DEVICE_UNAVAILABLE: return "watchdogStateDeviceUnavailable";
        case REBOOT_REQUESTED: return "watchdogStateRebootRequested";
        case DISABLED: return "watchdogStateDisabled";
        default: return "watchdogStateUnavailable";
        }
    }
}
