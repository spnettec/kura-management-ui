package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Hashtable;
import java.util.Map;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.web.server.util.GwtComponentConditionalContractTest.Fixture;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.wire.WireHelperService;
import org.junit.jupiter.api.Test;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

class GwtConditionalDeletionTest {
    @Test void legacyPidOnlyDeletionCannotDispatchAnyWriter() throws Exception {
        try (var f = new Fixture()) {
            var e = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.deleteFactoryConfiguration("fixture.edit", true));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED, e.getCode());
            verifyNoInteractions(f.cs, f.revisions);
        }
    }
    @Test void rawPropertiesCannotBypassRevisionAdmissionOrSnapshot() throws Exception {
        try (var f = new Fixture()) {
            var cm = mock(ConfigurationAdmin.class); var conf = mock(Configuration.class);
            var helper = mock(WireHelperService.class);
            when(f.locator.getService(ConfigurationAdmin.class)).thenReturn(cm);
            when(f.locator.getService(WireHelperService.class)).thenReturn(helper);
            when(helper.getServicePid("fixture.edit")).thenReturn("cm.fixture");
            when(cm.getConfiguration("cm.fixture")).thenReturn(conf);
            when(conf.getProperties()).thenReturn(new Hashtable<>());
            var e = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.updateProperties("fixture.edit", Map.of("name", "blind-write")));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED, e.getCode());
            verifyNoInteractions(cm, conf, helper, f.cs, f.revisions);
        }
    }

    @Test void displayedRevisionAndLiteralPidReachOneCorePlan() throws Exception {
        try (var f = new Fixture()) {
            String pid = "literal*(pid)", revision = "a".repeat(64);
            GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged(pid, revision);
            verify(f.revisions).applyConfigurationPlanIfUnchanged(java.util.List.of(), java.util.List.of(),
                    java.util.Set.of(pid), Map.of(pid, revision));
            verifyNoInteractions(f.cs);
        }
    }
    @Test void missingOrMalformedBaselineCannotDispatch() throws Exception {
        for (String revision : new String[] { null, "", "latest", "A".repeat(64), "b".repeat(63) }) {
            try (var f = new Fixture()) {
                var e = assertThrows(GwtKuraException.class,
                        () -> GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged("fixture.edit", revision));
                assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT, e.getCode());
                verifyNoInteractions(f.cs, f.revisions);
            }
        }
    }
    @Test void invalidPidCannotDispatch() throws Exception {
        for (String pid : new String[] { null, "", "  " }) {
            try (var f = new Fixture()) {
                assertThrows(GwtKuraException.class,
                        () -> GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged(pid, "a".repeat(64)));
                verifyNoInteractions(f.cs, f.revisions);
            }
        }
    }
    @Test void coreAdmissionRejectionsStayTypedAndNeverFallBack() throws Exception {
        for (var reason : org.eclipse.kura.configuration.ConfigurationRevisionService.Reason.values()) {
            try (var f = new Fixture()) {
                doThrow(new org.eclipse.kura.configuration.ConfigurationRevisionService.Rejected(reason))
                        .when(f.revisions).applyConfigurationPlanIfUnchanged(anyList(), anyList(), anySet(), anyMap());
                var e = assertThrows(GwtKuraException.class,
                        () -> GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged("fixture.edit", "a".repeat(64)));
                assertEquals(reason == org.eclipse.kura.configuration.ConfigurationRevisionService.Reason.CONFLICT
                        ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                        : reason == org.eclipse.kura.configuration.ConfigurationRevisionService.Reason.UNSUPPORTED
                                ? GwtKuraErrorCode.OPERATION_NOT_SUPPORTED : GwtKuraErrorCode.ILLEGAL_ARGUMENT, e.getCode());
                verify(f.revisions).applyConfigurationPlanIfUnchanged(anyList(), anyList(), anySet(), anyMap());
                verifyNoInteractions(f.cs);
            }
        }
    }
    @Test void postDispatchFailureIsUnknownWithNoRetryOrCompensation() throws Exception {
        try (var f = new Fixture()) {
            doThrow(new org.eclipse.kura.KuraException(org.eclipse.kura.KuraErrorCode.CONFIGURATION_UPDATE, "private-detail"))
                    .when(f.revisions).applyConfigurationPlanIfUnchanged(anyList(), anyList(), anySet(), anyMap());
            var e = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged("fixture.edit", "a".repeat(64)));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN, e.getCode());
            assertFalse(e.toString().contains("private-detail"));
            verify(f.revisions).applyConfigurationPlanIfUnchanged(anyList(), anyList(), anySet(), anyMap());
            verifyNoInteractions(f.cs);
        }
    }
    @Test void unavailableRevisionProviderCannotFallBackToLegacyDeletion() throws Exception {
        try (var f = new Fixture()) {
            when(f.locator.getService(org.eclipse.kura.configuration.ConfigurationRevisionService.class))
                    .thenThrow(new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED));
            var e = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.deleteFactoryConfigurationIfUnchanged("fixture.edit", "a".repeat(64)));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED, e.getCode());
            verifyNoInteractions(f.cs, f.revisions);
        }
    }
}
