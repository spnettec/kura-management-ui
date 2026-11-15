package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.eclipse.kura.*;
import org.eclipse.kura.configuration.*;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.*;

class GwtDedicatedCreationTest {
    static class Fixture implements AutoCloseable {
        final ConfigurationService legacy=mock(ConfigurationService.class);
        final ConfigurationRevisionService plans=mock(ConfigurationRevisionService.class);
        final MockedStatic<FrameworkUtil> framework=mockStatic(FrameworkUtil.class,CALLS_REAL_METHODS);
        final MockedStatic<ServiceLocator> locator;
        final MockedStatic<FactoryActivationObserver> wait;
        Fixture() throws Exception {
            var bundle=mock(Bundle.class);var context=mock(BundleContext.class);when(bundle.getBundleContext()).thenReturn(context);
            framework.when(()->FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            framework.when(()->FrameworkUtil.getBundle(GwtComponentServiceInternal.class)).thenReturn(bundle);
            locator=mockStatic(ServiceLocator.class);wait=mockStatic(FactoryActivationObserver.class);
            var serviceLocator=mock(ServiceLocator.class);
            locator.when(ServiceLocator::getInstance).thenReturn(serviceLocator);
            when(serviceLocator.getService(ConfigurationService.class)).thenReturn(legacy);
            when(serviceLocator.getService(ServiceComponentRuntime.class)).thenReturn(mock(ServiceComponentRuntime.class));
            when(serviceLocator.getService(ConfigurationRevisionService.class)).thenReturn(plans);
            wait.when(()->FactoryActivationObserver.await(any(),any(),anyString(),anyLong()))
                .thenReturn(true);
        }
        void create() throws Exception {GwtComponentServiceInternal.createFactoryComponent("factory","new.pid",Map.of("count",2));}
        void noLegacyWrites() throws Exception {
            verify(legacy,never()).createFactoryConfiguration(anyString(),anyString(),any(),anyBoolean());
            verify(legacy,never()).deleteFactoryConfiguration(anyString(),anyBoolean());
            verify(legacy,never()).snapshot();
        }
        public void close(){wait.close();locator.close();framework.close();}
    }
    @Test void creationIsOneTypedAbsenceCheckedCorePlan() throws Exception {
        try(var f=new Fixture()) {
            f.create();
            verify(f.plans).applyConfigurationPlanIfUnchanged(eq(List.of()),argThat(c->c.size()==1
                    &&c.get(0).pid().equals("new.pid")&&c.get(0).factoryPid().equals("factory")
                    &&c.get(0).properties().equals(Map.of("count",2))),eq(Set.of()),eq(Map.of()));
            f.noLegacyWrites();
        }
    }
    @Test void activationTimeoutNeverDeletesOrSnapshotsAnAdmittedCreation() throws Exception {
        try(var f=new Fixture()) {
            f.wait.when(()->FactoryActivationObserver.await(any(),any(),anyString(),anyLong())).thenReturn(false);
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,assertThrows(GwtKuraException.class,f::create).getCode());
            verify(f.plans,times(1)).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());f.noLegacyWrites();
        }
    }
    @Test void interruptedObservationPreservesInterruptAndNeverCompensates() throws Exception {
        try(var f=new Fixture()) {
            f.wait.when(()->FactoryActivationObserver.await(any(),any(),anyString(),anyLong())).thenThrow(new InterruptedException());
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,assertThrows(GwtKuraException.class,f::create).getCode());
            assertTrue(Thread.currentThread().isInterrupted());f.noLegacyWrites();
        } finally {Thread.interrupted();}
    }
    @Test void planFailureIsUnknownAndNeverReplayedOrReportedAsDuplicateName() throws Exception {
        try(var f=new Fixture()) {
            doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE,"private detail")).when(f.plans)
                    .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
            var error=assertThrows(GwtKuraException.class,f::create);assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,error.getCode());
            assertFalse(error.toString().contains("private detail"));verify(f.plans,times(1))
                    .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());f.noLegacyWrites();
            f.wait.verifyNoInteractions();
        }
    }
    @Test void rejectedPlanNeverFallsBackOrWaitsForAnUnrelatedService() throws Exception {
        for(var reason:List.of(ConfigurationRevisionService.Reason.CONFLICT,ConfigurationRevisionService.Reason.UNSUPPORTED)) {
            try(var f=new Fixture()) {
                doThrow(new ConfigurationRevisionService.Rejected(reason)).when(f.plans)
                    .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
                assertEquals(reason==ConfigurationRevisionService.Reason.CONFLICT?GwtKuraErrorCode.CONFIGURATION_CONFLICT:
                    GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,assertThrows(GwtKuraException.class,f::create).getCode());
                f.noLegacyWrites();f.wait.verifyNoInteractions();
            }
        }
    }
    @Test void waitFilterMatchesTheLiteralPidOnly() throws Exception {
        try(var f=new Fixture()) {
            String pid="literal*(a)\\b";
            GwtComponentServiceInternal.createFactoryComponent("factory",pid);
            f.wait.verify(()->FactoryActivationObserver.await(any(),any(),eq(pid),eq(60000L)));
            f.noLegacyWrites();
        }
    }
    @Test void observationFailureAfterAdmissionIsUnknown() throws Exception {
        try(var f=new Fixture()) {
            f.wait.when(()->FactoryActivationObserver.await(any(),any(),anyString(),anyLong()))
                    .thenThrow(new InvalidSyntaxException("private filter detail","private"));
            var error=assertThrows(GwtKuraException.class,f::create);
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,error.getCode());
            assertFalse(error.toString().contains("private filter detail"));f.noLegacyWrites();
            verify(f.plans,times(1)).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
        }
    }
    @Test void invalidFactoryIsRejectedBeforeDispatch() throws Exception {
        try(var f=new Fixture()) {
            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT,assertThrows(GwtKuraException.class,()->
                GwtComponentServiceInternal.createFactoryComponent(null,"pid")).getCode());
            verifyNoInteractions(f.plans);f.noLegacyWrites();f.wait.verifyNoInteractions();
        }
    }
    static GwtConfigComponent component() {
        var c=new GwtConfigComponent();c.setComponentId("new.pid");c.setFactoryPid("factory");c.setConfigurationRevision("old-token");
        c.setIsWireComponent(true);c.setComponentName("Display name");c.setComponentDescription("Description");
        var count=new GwtConfigParameter();count.setId("count");count.setType(GwtConfigParameterType.INTEGER);count.setValue("2");
        c.setParameters(List.of(count));return c;
    }
    @Test void sharedNewConfigurationConversionNeverCopiesUiMetadata() {
        var c=component();var expected=Set.of("count","service.factoryPid",ConfigurationService.KURA_SERVICE_NAME,ConfigurationService.KURA_SERVICE_DESC);
        assertEquals(expected,GwtServerUtil.fillPropertiesFromConfiguration(c,null).keySet());
        assertEquals(expected,GwtServerUtil.fromGwtConfigComponent(c,null).getConfigurationProperties().keySet());
        assertEquals(Integer.valueOf(2),GwtServerUtil.fillPropertiesFromConfiguration(c,null).get("count"));
    }
    @Test void gwtFactoryOverloadUsesTypedProperties() throws Exception {
        try(var f=new Fixture()) {
            GwtComponentServiceInternal.createFactoryComponent("factory","new.pid",component());
            verify(f.plans).applyConfigurationPlanIfUnchanged(anyList(),argThat(c->c.get(0).properties().keySet().equals(
                Set.of("count","service.factoryPid",ConfigurationService.KURA_SERVICE_NAME,ConfigurationService.KURA_SERVICE_DESC))),anySet(),anyMap());
            f.noLegacyWrites();
        }
    }
    @Test void pidAuthorizationCannotUseWildcardsAndSupportsLiteralFilterCharacters() throws Exception {
        try(var framework=mockStatic(FrameworkUtil.class,CALLS_REAL_METHODS)) {
            var bundle=mock(Bundle.class);var context=mock(BundleContext.class);when(bundle.getBundleContext()).thenReturn(context);
            framework.when(()->FrameworkUtil.getBundle(GwtServerUtil.class)).thenReturn(bundle);
            var ref=mock(ServiceReference.class);var properties=new HashMap<String,Object>();
            properties.put("kura.service.pid","real.driver");properties.put("objectClass",new String[]{Runnable.class.getName()});
            when(ref.getProperty(anyString())).thenAnswer(i->properties.get(i.getArgument(0)));
            when(context.getAllServiceReferences(isNull(),nullable(String.class))).thenAnswer(i->{
                String expression=i.getArgument(1);return expression==null||FrameworkUtil.createFilter(expression).matches(properties)
                    ?new ServiceReference[]{ref}:null;
            });
            assertFalse(GwtServerUtil.providesService("*",Runnable.class));
            assertTrue(GwtServerUtil.providesService("real.driver",Runnable.class));
            assertFalse(GwtServerUtil.providesService("real.driver",Comparable.class));
            String literal="literal*(a)\\b";properties.put("kura.service.pid",literal);
            assertTrue(GwtServerUtil.providesService(literal,Runnable.class));
            assertFalse(GwtServerUtil.providesService(null,Runnable.class));
        }
    }
}
