/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.ConfigurationOperationReceiptService.*;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.web.server.GwtDriverAndAssetServiceImpl;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtDriverAndAssetService;
import org.junit.jupiter.api.Test;

class DriverAssetRecordedContractTest {
    private final String id="op-74e632af-1447-430a-9d78-fd513da24117";
    static class Servlet extends GwtDriverAndAssetServiceImpl {
        int checks;boolean denied;
        Servlet(){super(null);}
        @Override public void checkXSRFToken(GwtXSRFToken token)throws GwtKuraException {
            checks++;if(denied)throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
    }
    @Test void everyEndpointChecksXsrfBeforeAnyLookupIncludingBothCreateOverloads() throws Exception {
        var s=new Servlet();s.denied=true;
        try(var operations=mockStatic(GwtConfigurationOperations.class);var components=mockStatic(GwtComponentServiceInternal.class);
                var providers=mockStatic(GwtServerUtil.class)) {
            assertThrows(GwtKuraException.class,()->s.createDriverOrAssetConfigurationRecorded(null,id,"factory","pid","name","description"));
            assertThrows(GwtKuraException.class,()->s.createDriverOrAssetConfigurationRecorded(null,id,"factory","pid",new GwtConfigComponent()));
            assertThrows(GwtKuraException.class,()->s.deleteDriverOrAssetConfigurationRecorded(null,id,"pid","revision"));
            assertThrows(GwtKuraException.class,()->s.getDriverAssetOperationReceipt(null,id));
            assertThrows(GwtKuraException.class,()->s.inspectDriverAssetOperation(null,id));
            assertThrows(GwtKuraException.class,()->s.cancelUnreservedDriverAssetOperation(null,id));
            assertEquals(6,s.checks);operations.verifyNoInteractions();components.verifyNoInteractions();providers.verifyNoInteractions();
        }
    }
    @Test void recordedMethodsKeepTheExistingWiresAdminPermissionWithoutOverrides() {
        assertArrayEquals(new String[]{KuraPermission.WIRES_ADMIN},GwtDriverAndAssetService.class.getAnnotation(RequiredPermissions.class).value());
        var names=Set.of("createDriverOrAssetConfigurationRecorded","deleteDriverOrAssetConfigurationRecorded",
                "getDriverAssetOperationReceipt","inspectDriverAssetOperation","cancelUnreservedDriverAssetOperation");
        int found=0;
        for(var m:GwtDriverAndAssetService.class.getMethods())if(names.contains(m.getName())) {
            assertNull(m.getAnnotation(RequiredPermissions.class));found++;
        }
        assertEquals(6,found);
    }
    @Test void typedCreationAndDeletionUseOneMappedIdentifiedCorePlanAndNoLegacyWrite() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture();var providers=mockStatic(GwtServerUtil.class,CALLS_REAL_METHODS)) {
            providers.when(()->GwtServerUtil.isFactoryOfAnyService("factory",Driver.class)).thenReturn(true);
            providers.when(()->GwtServerUtil.providesService("new.pid",Driver.class)).thenReturn(true);
            var s=new Servlet();String mapped=DriverAssetOperationIds.coreId(id);
            s.createDriverOrAssetConfigurationRecorded(null,id,"factory","new.pid",GwtDedicatedCreationTest.component());
            verify(f.plans).applyConfigurationPlanIfUnchanged(eq(mapped),eq(List.of()),argThat(c->c.size()==1
                    &&c.get(0).pid().equals("new.pid")&&c.get(0).factoryPid().equals("factory")
                    &&Integer.valueOf(2).equals(c.get(0).properties().get("count"))
                    &&!c.get(0).properties().containsKey("configurationRevision")),eq(Set.of()),eq(Map.of()));
            s.deleteDriverOrAssetConfigurationRecorded(null,id,"new.pid","a".repeat(64));
            verify(f.plans).applyConfigurationPlanIfUnchanged(mapped,List.of(),List.of(),Set.of("new.pid"),Map.of("new.pid","a".repeat(64)));
            verify(f.plans,never()).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());f.noLegacyWrites();
        }
    }
    @Test void nonDomainFactoriesAndPidsCannotDispatchAnyMutation() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture();var providers=mockStatic(GwtServerUtil.class)) {
            var s=new Servlet();
            assertThrows(GwtKuraException.class,()->s.createDriverOrAssetConfigurationRecorded(null,id,"other.factory","pid","name","description"));
            assertThrows(GwtKuraException.class,()->s.createDriverOrAssetConfigurationRecorded(null,id,"other.factory","pid",new GwtConfigComponent()));
            assertThrows(GwtKuraException.class,()->s.deleteDriverOrAssetConfigurationRecorded(null,id,"other.pid","a".repeat(64)));
            verifyNoInteractions(f.plans);f.noLegacyWrites();
        }
    }
    @Test void admittedFailureRemainsUnknownWithExactlyOneCoreCallAndNoCompensation() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture();var providers=mockStatic(GwtServerUtil.class,CALLS_REAL_METHODS)) {
            providers.when(()->GwtServerUtil.isFactoryOfAnyService("factory",Driver.class)).thenReturn(true);
            doThrow(new org.eclipse.kura.KuraException(org.eclipse.kura.KuraErrorCode.CONFIGURATION_UPDATE,"private payload"))
                    .when(f.plans).applyConfigurationPlanIfUnchanged(anyString(),anyList(),anyList(),anySet(),anyMap());
            var s=new Servlet();
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,assertThrows(GwtKuraException.class,()->
                    s.createDriverOrAssetConfigurationRecorded(null,id,"factory","new.pid","name","description")).getCode());
            verify(f.plans,times(1)).applyConfigurationPlanIfUnchanged(eq(DriverAssetOperationIds.coreId(id)),anyList(),
                    argThat(c->c.size()==1&&"name".equals(c.get(0).properties().get(ConfigurationService.KURA_SERVICE_NAME))
                            &&"description".equals(c.get(0).properties().get(ConfigurationService.KURA_SERVICE_DESC))),anySet(),anyMap());
            f.wait.verifyNoInteractions();f.noLegacyWrites();
        }
    }
    @Test void unresolvedInspectionUsesMappedIdAndDoesNotRequireTheDeletedDomainProvider() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture();var providers=mockStatic(GwtServerUtil.class)) {
            var store=mock(ConfigurationOperationReceiptService.class);var locator=ServiceLocator.getInstance();
            when(locator.getService(ConfigurationOperationReceiptService.class)).thenReturn(store);clearInvocations(locator);
            String mapped=DriverAssetOperationIds.coreId(id);var s=new Servlet();
            when(store.getOperationReceipt(mapped)).thenReturn(new Receipt(mapped,State.UNKNOWN,Map.of(),Set.of(),Set.of("new.pid"),Set.of("new.pid"),null));
            var result=s.inspectDriverAssetOperation(null,id);
            assertEquals(id,result.getOperationId());assertEquals("NOT_CHECKED",result.getCurrentObservation());
            verify(store).getOperationReceipt(mapped);verifyNoMoreInteractions(store);
            verify(locator).getService(ConfigurationOperationReceiptService.class);verifyNoMoreInteractions(locator);
            verifyNoInteractions(f.plans,f.legacy);providers.verifyNoInteractions();f.wait.verifyNoInteractions();
        }
    }
    @Test void allReceiptStatesAndCancellationUseOnlyTheMappedReceiptServiceWithoutLiveClassification() throws Exception {
        try(var f=new GwtDedicatedCreationTest.Fixture();var providers=mockStatic(GwtServerUtil.class)) {
            var store=mock(ConfigurationOperationReceiptService.class);var locator=ServiceLocator.getInstance();
            when(locator.getService(ConfigurationOperationReceiptService.class)).thenReturn(store);clearInvocations(locator);
            String mapped=DriverAssetOperationIds.coreId(id);var s=new Servlet();
            for(State state:State.values()) {
                when(store.getOperationReceipt(mapped)).thenReturn(new Receipt(mapped,state,Map.of(),Set.of(),Set.of(),Set.of(),null));
                var result=s.getDriverAssetOperationReceipt(null,id);
                assertEquals(id,result.getOperationId());assertEquals(state.name(),result.getState().name());
                assertEquals("NOT_CHECKED",result.getCurrentObservation());
            }
            when(store.cancelUnreservedOperation(mapped)).thenReturn(new Receipt(mapped,State.CANCELLED,Map.of(),Set.of(),Set.of(),Set.of(),null));
            assertEquals(id,s.cancelUnreservedDriverAssetOperation(null,id).getOperationId());
            verify(store,never()).getOperationReceipt(id);verify(store,never()).cancelUnreservedOperation(id);
            verify(store,times(1)).cancelUnreservedOperation(mapped);
            verify(locator,times(State.values().length+1)).getService(ConfigurationOperationReceiptService.class);
            verifyNoMoreInteractions(locator);verifyNoInteractions(f.plans,f.legacy);providers.verifyNoInteractions();f.wait.verifyNoInteractions();
        }
    }
}
