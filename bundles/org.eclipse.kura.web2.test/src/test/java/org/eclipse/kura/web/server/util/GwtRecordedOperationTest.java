/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.*;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.ConfigurationRevisionService.*;
import org.eclipse.kura.configuration.ConfigurationOperationReceiptService.*;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;
import org.junit.jupiter.api.Test;
import org.osgi.framework.*;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.*;

class GwtRecordedOperationTest {
    String id="op-74e632af-1447-430a-9d78-fd513da24117";
    Receipt receipt(State state,boolean creation) {
        return new Receipt(id,state,creation?Map.of("new.pid","factory"):Map.of(),Set.of(),
                creation?Set.of():Set.of("new.pid"),Set.of("new.pid"),null);
    }
    @Test void recordedCreationAndDeletionCarryTheOriginalIdToOneCorePlanWithoutLegacyFallback() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            GwtComponentServiceInternal.createFactoryComponentRecorded(id,"factory","new.pid",Map.of("name","not-persisted-in-browser"));
            verify(f.plans).applyConfigurationPlanIfUnchanged(eq(id),eq(List.of()),argThat(c->c.size()==1&&c.get(0).pid().equals("new.pid")),eq(Set.of()),eq(Map.of()));
            GwtComponentServiceInternal.deleteFactoryConfigurationRecorded(id,"new.pid","a".repeat(64));
            verify(f.plans).applyConfigurationPlanIfUnchanged(id,List.of(),List.of(),Set.of("new.pid"),Map.of("new.pid","a".repeat(64)));
            verify(f.plans,never()).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());f.noLegacyWrites();
        }
    }
    @Test void recordedFailureIsUnknownAndNeverRetriesOrCompensates() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE,"private password payload")).when(f.plans)
                    .applyConfigurationPlanIfUnchanged(anyString(),anyList(),anyList(),anySet(),anyMap());
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,assertThrows(GwtKuraException.class,()->
                    GwtComponentServiceInternal.createFactoryComponentRecorded(id,"factory","new.pid",Map.of())).getCode());
            verify(f.plans,times(1)).applyConfigurationPlanIfUnchanged(anyString(),anyList(),anyList(),anySet(),anyMap());
            f.wait.verifyNoInteractions();f.noLegacyWrites();
        }
    }
    @Test void malformedIdOrMissingClientPidNeverGeneratesAServerPidOrEntersCore() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            assertThrows(GwtKuraException.class,()->GwtComponentServiceInternal.createFactoryComponentRecorded("bad","factory","new.pid",Map.of()));
            assertThrows(GwtKuraException.class,()->GwtComponentServiceInternal.createFactoryComponentRecorded(id,"factory","",Map.of()));
            verifyNoInteractions(f.plans);f.noLegacyWrites();
        }
    }
    @Test void queriesOfEveryReceiptStateNeedOnlyTheReceiptServiceAndNeverInspectOrCancel() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);var locator=ServiceLocator.getInstance();
            when(locator.getService(ConfigurationOperationReceiptService.class)).thenReturn(store);clearInvocations(locator);
            for(State state:State.values()) {
                when(store.getOperationReceipt(id)).thenReturn(receipt(state,true));
                var result=GwtConfigurationOperations.read(id);assertEquals(state.name(),result.getState().name());
                assertEquals("NOT_CHECKED",result.getCurrentObservation());assertEquals(id,result.getOperationId());
            }
            verify(locator,times(State.values().length)).getService(ConfigurationOperationReceiptService.class);
            verifyNoMoreInteractions(locator);verifyNoInteractions(f.plans,f.legacy);f.wait.verifyNoInteractions();
            verify(store,never()).cancelUnreservedOperation(anyString());
        }
    }
    @Test void mismatchedReplyIsUnknownAndCancellationConflictRequiresAnotherRead() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);
            when(ServiceLocator.getInstance().getService(ConfigurationOperationReceiptService.class)).thenReturn(store);
            when(store.getOperationReceipt(id)).thenReturn(new Receipt("op-00000000-0000-0000-0000-000000000000",State.CORE_COMMITTED,Map.of(),Set.of(),Set.of(),Set.of(),null));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,assertThrows(GwtKuraException.class,()->GwtConfigurationOperations.read(id)).getCode());
            when(store.cancelUnreservedOperation(id)).thenThrow(new Rejected(Reason.CONFLICT));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT,assertThrows(GwtKuraException.class,()->GwtConfigurationOperations.cancel(id)).getCode());
            verify(store,times(1)).cancelUnreservedOperation(id);verifyNoInteractions(f.plans,f.legacy);
        }
    }
    @Test void unresolvedReceiptsCannotTriggerProviderInspection() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);var locator=ServiceLocator.getInstance();
            when(locator.getService(ConfigurationOperationReceiptService.class)).thenReturn(store);clearInvocations(locator);
            for(State state:List.of(State.UNKNOWN,State.RESERVED,State.NOT_FOUND)) {
                when(store.getOperationReceipt(id)).thenReturn(receipt(state,true));
                assertEquals("NOT_CHECKED",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            }
            verify(locator,times(3)).getService(ConfigurationOperationReceiptService.class);verifyNoMoreInteractions(locator);
            verifyNoInteractions(f.plans,f.legacy);f.wait.verifyNoInteractions();
        }
    }
    @Test void currentCreationInspectionRequiresItsFactoryAndObservedInstanceWithoutObtainingBusinessService() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);
            when(ServiceLocator.getInstance().getService(ConfigurationOperationReceiptService.class)).thenReturn(store);
            when(store.getOperationReceipt(id)).thenReturn(receipt(State.CORE_COMMITTED,true));
            when(f.plans.readRevisionView("new.pid")).thenReturn(new Read(new ComponentConfigurationImpl("new.pid",null,Map.of("service.factoryPid","factory")),"a".repeat(64)));
            var bundle=mock(Bundle.class);var context=mock(BundleContext.class);when(bundle.getBundleContext()).thenReturn(context);
            f.framework.when(()->FrameworkUtil.getBundle(GwtConfigurationOperations.class)).thenReturn(bundle);
            assertEquals("CURRENT_INSTANCE_READY",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            when(f.plans.readRevisionView("new.pid")).thenReturn(new Read(new ComponentConfigurationImpl("new.pid",null,Map.of("service.factoryPid","other.factory")),"b".repeat(64)));
            assertEquals("UNAVAILABLE",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            verify(context,never()).getService(any());f.noLegacyWrites();
        }
    }
    @Test void deletedConfigurationCannotUnlockWhileRegistryOrScrStillContainsThePid() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);var locator=ServiceLocator.getInstance();
            when(locator.getService(ConfigurationOperationReceiptService.class)).thenReturn(store);
            when(store.getOperationReceipt(id)).thenReturn(receipt(State.CORE_COMMITTED,false));
            when(f.plans.readRevisionView("new.pid")).thenThrow(new Rejected(Reason.NOT_FOUND));
            var bundle=mock(Bundle.class);var context=mock(BundleContext.class);when(bundle.getBundleContext()).thenReturn(context);
            f.framework.when(()->FrameworkUtil.getBundle(GwtConfigurationOperations.class)).thenReturn(bundle);
            var runtime=locator.getService(ServiceComponentRuntime.class);
            assertEquals("CURRENT_INSTANCE_ABSENT",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            var reference=mock(ServiceReference.class);when(reference.getProperty("kura.service.pid")).thenReturn("new.pid");
            when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{reference});
            assertEquals("NOT_READY",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(null);
            var description=new ComponentDescriptionDTO();var component=new ComponentConfigurationDTO();component.properties=Map.of("kura.service.pid","new.pid");
            when(runtime.getComponentDescriptionDTOs()).thenReturn(List.of(description));when(runtime.getComponentConfigurationDTOs(description)).thenReturn(List.of(component));
            assertEquals("NOT_READY",GwtConfigurationOperations.inspect(id).getCurrentObservation());f.noLegacyWrites();
        }
    }
    @Test void explicitRecoveredInspectionPreservesRecoveredStateAndNeverClaimsOriginalCommitOrWrites() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture()) {
            var store=mock(ConfigurationOperationReceiptService.class);
            when(ServiceLocator.getInstance().getService(ConfigurationOperationReceiptService.class)).thenReturn(store);
            when(store.getOperationReceipt(id)).thenReturn(receipt(State.RECOVERED,true));
            when(f.plans.readRevisionView("new.pid")).thenReturn(new Read(new ComponentConfigurationImpl("new.pid",null,Map.of("service.factoryPid","factory")),"a".repeat(64)));
            var bundle=mock(Bundle.class);var context=mock(BundleContext.class);when(bundle.getBundleContext()).thenReturn(context);
            f.framework.when(()->FrameworkUtil.getBundle(GwtConfigurationOperations.class)).thenReturn(bundle);
            var current=GwtConfigurationOperations.inspect(id);
            assertEquals(GwtConfigurationOperationReceipt.State.RECOVERED,current.getState());
            assertEquals("CURRENT_INSTANCE_READY",current.getCurrentObservation());
            when(f.plans.readRevisionView("new.pid")).thenReturn(new Read(new ComponentConfigurationImpl("new.pid",null,Map.of("service.factoryPid","other.factory")),"b".repeat(64)));
            assertEquals("UNAVAILABLE",GwtConfigurationOperations.inspect(id).getCurrentObservation());
            verify(f.plans,never()).applyConfigurationPlanIfUnchanged(anyString(),anyList(),anyList(),anySet(),anyMap());
            verify(store,never()).cancelUnreservedOperation(anyString());verify(context,never()).getService(any());f.noLegacyWrites();
        }
    }

}
