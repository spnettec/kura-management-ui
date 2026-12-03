package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.metatype.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.*;

class GwtComponentConditionalContractTest {
    static final String PID = "fixture.edit", TOKEN = "a".repeat(64);
    static class Fixture implements AutoCloseable {
        final MockedStatic<FrameworkUtil> framework = mockStatic(FrameworkUtil.class);
        final ConfigurationService cs = mock(ConfigurationService.class);
        final ConfigurationRevisionService revisions = mock(ConfigurationRevisionService.class);
        final ServiceLocator locator;
        final MockedStatic<ServiceLocator> statics;
        Fixture() throws Exception {
            var bundle = mock(Bundle.class); when(bundle.getBundleContext()).thenReturn(mock(BundleContext.class));
            framework.when(() -> FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            framework.when(() -> FrameworkUtil.getBundle(GwtComponentServiceInternal.class)).thenReturn(bundle);
            locator = mock(ServiceLocator.class); when(locator.getService(ConfigurationService.class)).thenReturn(cs);
            when(locator.getService(ConfigurationRevisionService.class)).thenReturn(revisions);
            statics = mockStatic(ServiceLocator.class); statics.when(ServiceLocator::getInstance).thenReturn(locator);
            var initial = current("remote-value");
            when(cs.getComponentConfiguration(PID)).thenReturn(initial);
        }
        ComponentConfiguration current(String value) {
            var config = mock(ComponentConfiguration.class); when(config.getPid()).thenReturn(PID);
            when(config.getConfigurationProperties()).thenReturn(Map.of("name", value));
            var ocd = mock(OCD.class); when(ocd.getName()).thenReturn("fixture"); var ad = mock(AD.class);
            when(ad.getId()).thenReturn("name"); when(ad.getType()).thenReturn(Scalar.STRING);
            when(ocd.getAD()).thenReturn(List.of(ad)); when(config.getDefinition()).thenReturn(ocd);
            when(config.getLocalizedDefinition(anyString())).thenReturn(ocd); return config;
        }
        @Override public void close() { statics.close(); framework.close(); }
    }
    static GwtConfigComponent form(String revision) {
        var field = new GwtConfigParameter(); field.setId("name"); field.setType(GwtConfigParameterType.STRING);
        field.setValue("stale-page-value"); var config = new GwtConfigComponent(); config.setComponentId(PID);
        config.setParameters(List.of(field)); config.setConfigurationRevision(revision); return config;
    }
    @Test void displayedRevisionSurvivesCopiesAndReachesCoreUnchanged() throws Exception {
        try (var f = new Fixture()) {
            var copy = new GwtConfigComponent(form(TOKEN)); assertEquals(TOKEN, copy.getConfigurationRevision());
            GwtComponentServiceInternal.updateComponentConfiguration(copy);
            verify(f.revisions).updateConfigurationsIfUnchanged(argThat(configs -> configs.size() == 1
                    && configs.get(0).getConfigurationProperties().get("name").equals("stale-page-value")), eq(Map.of(PID, TOKEN)));
            verify(f.cs, never()).updateConfiguration(anyString(), anyMap());
        }
    }
    @Test void staleOrUnsupportedCoreRejectionsNeverFallBack() throws Exception {
        for (var reason : List.of(ConfigurationRevisionService.Reason.CONFLICT, ConfigurationRevisionService.Reason.UNSUPPORTED)) {
            try (var f = new Fixture()) {
                doThrow(new ConfigurationRevisionService.Rejected(reason)).when(f.revisions)
                        .updateConfigurationsIfUnchanged(anyList(), anyMap());
                var error = assertThrows(GwtKuraException.class,
                        () -> GwtComponentServiceInternal.updateComponentConfiguration(form(TOKEN)));
                assertEquals(reason == ConfigurationRevisionService.Reason.CONFLICT ? GwtKuraErrorCode.CONFIGURATION_CONFLICT
                        : GwtKuraErrorCode.OPERATION_NOT_SUPPORTED, error.getCode());
                verify(f.cs, never()).updateConfigurations(anyList());
            }
        }
    }

    @Test
    void assetChannelRemovalSendsExplicitDeletesForOnlyTheRemovedChannel() throws Exception {
        try (var f = new Fixture()) {
            var stored = f.current("remote-value");
            when(stored.getConfigurationProperties()).thenReturn(Map.of("name", "remote-value",
                    "discard#+name", "discard", "discard#node.id", "old", "discard-more#node.id", "keep"));
            when(f.cs.getComponentConfiguration(PID)).thenReturn(stored);

            GwtComponentServiceInternal.updateAssetConfiguration(form(TOKEN), List.of("discard"));

            Map<String, Object> expected = new HashMap<>();
            expected.put("name", "stale-page-value");
            expected.put("discard#+name", null);
            expected.put("discard#node.id", null);
            verify(f.revisions).updateConfigurationsIfUnchanged(argThat(configs -> configs.size() == 1
                    && configs.get(0).getConfigurationProperties().equals(expected)), eq(Map.of(PID, TOKEN)));
        }
    }

    @Test
    void assetChannelCannotBeEditedAndRemovedInTheSameWrite() throws Exception {
        try (var f = new Fixture()) {
            var config = form(TOKEN);
            config.getParameters().get(0).setId("discard#node.id");

            var error = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.updateAssetConfiguration(config, List.of("discard")));

            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT, error.getCode());
            verifyNoInteractions(f.revisions);
        }
    }

    @Test
    void removalOfAnAbsentAssetChannelIsAConflict() throws Exception {
        try (var f = new Fixture()) {
            var error = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.updateAssetConfiguration(form(TOKEN), List.of("missing")));

            assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT, error.getCode());
            verifyNoInteractions(f.revisions);
        }
    }
    @Test void oneMissingBatchBaselineStopsBeforeCoreSubmission() throws Exception {
        try (var f = new Fixture()) {
            var other = form(null); other.setComponentId("other");
            assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.updateComponentConfigurations(List.of(form(TOKEN), other)));
            verifyNoInteractions(f.revisions); verify(f.cs, never()).updateConfigurations(anyList());
        }
    }
    @Test void postSubmissionFailureIsUnknownWithoutProviderDetails() throws Exception {
        try (var f = new Fixture()) {
            doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE, "private-provider-secret"))
                    .when(f.revisions).updateConfigurationsIfUnchanged(anyList(), anyMap());
            var error = assertThrows(GwtKuraException.class,
                    () -> GwtComponentServiceInternal.updateComponentConfiguration(form(TOKEN)));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN, error.getCode());
            assertEquals("CONFIGURATION_OUTCOME_UNKNOWN", error.getDetailMessage());
            assertFalse(error.toString().contains("private-provider-secret"));
            verify(f.revisions, times(1)).updateConfigurationsIfUnchanged(anyList(), anyMap());
        }
    }
    @Test void filteredAndFullViewsBindValuesToTheSameCoreRead() throws Exception {
        for (boolean full : new boolean[] { false, true }) {
            try (var f = new Fixture()) {
                var displayed = f.current("fresh-value");
                when(f.revisions.readRevisionView(PID)).thenReturn(new ConfigurationRevisionService.ReadView() {
                    public ComponentConfiguration configuration() { return displayed; }
                    public String revision() { return TOKEN; }
                });
                var result = GwtComponentServiceInternal.createEditableGwtComponentConfiguration(f.current("stale-list-value"), full);
                assertEquals(TOKEN, result.getConfigurationRevision()); assertEquals("fresh-value", result.getParameter("name").getValue());
            }
        }
    }
    @Test void uncertainReadCannotMintAnEditableBaseline() throws Exception {
        try (var f = new Fixture()) {
            when(f.revisions.readRevisionView(PID)).thenThrow(new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT));
            var result = GwtComponentServiceInternal.createEditableGwtComponentConfiguration(f.current("retained-view"), false);
            assertNull(result.getConfigurationRevision()); assertEquals("retained-view", result.getParameter("name").getValue());
        }
    }
    @Test void osgiFilteredMainMenuAlsoCarriesThePairedBaseline() throws Exception {
        try (var f = new Fixture()) {
            var filter = mock(Filter.class);
            f.framework.when(() -> FrameworkUtil.createFilter("(fixture=true)")).thenReturn(filter);
            var stale = f.current("old-list-value"); var fresh = f.current("fresh-value");
            when(f.cs.getComponentConfigurations(filter)).thenReturn(List.of(stale));
            when(f.revisions.readRevisionView(PID)).thenReturn(new ConfigurationRevisionService.ReadView() {
                public ComponentConfiguration configuration() { return fresh; }
                public String revision() { return TOKEN; }
            });
            f.statics.when(() -> ServiceLocator.applyToServiceOptionally(eq(ConfigurationService.class), any()))
                    .thenAnswer(invocation -> ((ServiceLocator.ServiceFunction<ConfigurationService, ?>)
                            invocation.getArgument(1)).apply(f.cs));
            var result = GwtComponentServiceInternal.findComponentConfigurations("(fixture=true)").get(0);
            assertEquals(TOKEN, result.getConfigurationRevision());
            assertEquals("fresh-value", result.getParameter("name").getValue());
        }
    }
}
