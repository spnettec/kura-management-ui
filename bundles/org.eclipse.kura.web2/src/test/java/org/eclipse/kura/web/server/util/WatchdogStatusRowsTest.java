/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.eclipse.kura.watchdog.WatchdogService;
import org.eclipse.kura.watchdog.WatchdogState;
import org.eclipse.kura.watchdog.WatchdogStatus;
import org.eclipse.kura.web.shared.model.GwtGroupedNVPair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class WatchdogStatusRowsTest {
    @ParameterizedTest
    @EnumSource(WatchdogState.class)
    void statusReadDoesNotTouchDeviceControlAndEscapesDevicePath(WatchdogState state) {
        WatchdogService service = mock(WatchdogService.class);
        when(service.getWatchdogStatus()).thenReturn(WatchdogStatus.builder().withState(state)
                .withDevicePath(Optional.of("<img src=x onerror='fixture()'>")).build());
        List<GwtGroupedNVPair> rows = WatchdogStatusRows.fromProvider(service);
        assertEquals(2, rows.size());
        Map<WatchdogState, String> labels = Map.of(
                WatchdogState.DISABLED, "watchdogStateDisabled",
                WatchdogState.DEVICE_UNAVAILABLE, "watchdogStateDeviceUnavailable",
                WatchdogState.SUPERVISING, "watchdogStateSupervising",
                WatchdogState.REBOOT_REQUESTED, "watchdogStateRebootRequested");
        assertEquals(labels.get(state), rows.get(0).getValue());
        assertEquals("watchdogSupervisionState", rows.get(0).getName());
        assertEquals("watchdogStatus", rows.get(0).getGroup());
        assertFalse(String.valueOf(rows.get(1).getValue()).contains("<img"));
        assertTrue(String.valueOf(rows.get(1).getValue()).contains("&lt;img"));
        verify(service).getWatchdogStatus();
        verifyNoMoreInteractions(service);
    }

    @Test
    void absentProviderDoesNotCreateAWatchdogSection() {
        assertTrue(WatchdogStatusRows.fromProvider(null).isEmpty());
    }

    @Test
    void legacyAndNullStatusAreUnavailableRatherThanDisabledOrSupervising() {
        WatchdogService service = mock(WatchdogService.class);
        when(service.getWatchdogStatus()).thenThrow(new UnsupportedOperationException("legacy fixture"));
        assertEquals("watchdogStateUnavailable", WatchdogStatusRows.fromProvider(service).get(0).getValue());
        reset(service);
        assertEquals("watchdogStateUnavailable", WatchdogStatusRows.fromProvider(service).get(0).getValue());
    }

    @Test
    void everyNewKeyHasEnglishAndChineseText() throws Exception {
        for (String suffix : new String[] { "", "_zh_CN" }) {
            Properties values = new Properties();
            String resource = "/org/eclipse/kura/web/client/messages/ValidationMessages" + suffix + ".properties";
            try (var input = getClass().getResourceAsStream(resource)) {
                assertNotNull(input);
                values.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            }
            for (String key : List.of("watchdogStatus", "watchdogSupervisionState", "watchdogDevice",
                    "watchdogStateDisabled", "watchdogStateSupervising", "watchdogStateDeviceUnavailable",
                    "watchdogStateRebootRequested", "watchdogStateUnavailable")) {
                assertNotNull(values.getProperty(key), suffix + " lacks " + key);
                assertFalse(values.getProperty(key).isEmpty());
            }
        }
    }
}
