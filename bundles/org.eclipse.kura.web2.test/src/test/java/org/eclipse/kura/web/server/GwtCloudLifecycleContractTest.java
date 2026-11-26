package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.cloudconnection.publisher.CloudPublisher;
import org.eclipse.kura.cloudconnection.subscriber.CloudSubscriber;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.web.server.util.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.*;

class GwtCloudLifecycleContractTest {
    static final String PID="cloud.publisher", TOKEN="a".repeat(64);
    static class Fixture implements AutoCloseable {
        final MockedStatic<FrameworkUtil> framework=mockStatic(FrameworkUtil.class);
        final MockedStatic<ServiceLocator> statics;
        final MockedStatic<GwtServerUtil> util;
        final ConfigurationRevisionService revisions=mock(ConfigurationRevisionService.class);
        final ConfigurationService cs=mock(ConfigurationService.class);
        final GwtCloudConnectionServiceImpl service;
        Fixture()throws Exception {
            var bundle=mock(Bundle.class);when(bundle.getBundleContext()).thenReturn(mock(BundleContext.class));
            framework.when(()->FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            framework.when(()->FrameworkUtil.getBundle(GwtServerUtil.class)).thenReturn(bundle);
            var locator=mock(ServiceLocator.class);when(locator.getService(ConfigurationRevisionService.class)).thenReturn(revisions);
            when(locator.getService(ConfigurationService.class)).thenReturn(cs);
            statics=mockStatic(ServiceLocator.class);statics.when(ServiceLocator::getInstance).thenReturn(locator);
            statics.when(()->ServiceLocator.applyToServiceOptionally(eq(ConfigurationService.class),any())).thenAnswer(i->
                    ((ServiceLocator.ServiceFunction<ConfigurationService,?>)i.getArgument(1)).apply(cs));
            util=mockStatic(GwtServerUtil.class,CALLS_REAL_METHODS);
            util.when(()->GwtServerUtil.providesService(PID,CloudPublisher.class)).thenReturn(true);
            service=spy(new GwtCloudConnectionServiceImpl());doNothing().when(service).checkXSRFToken(any());
        }
        void delete(String pid,String revision)throws Throwable {
            try { GwtCloudConnectionServiceImpl.class.getMethod("deletePubSubInstanceIfUnchanged",GwtXSRFToken.class,String.class,String.class)
                    .invoke(service,new GwtXSRFToken(),pid,revision); }
            catch(InvocationTargetException e){throw e.getCause();}
        }
        void noLegacy()throws Exception {verify(cs,never()).deleteFactoryConfiguration(anyString(),anyBoolean());}
        public void close(){util.close();statics.close();framework.close();}
    }
    @Test void stackDeletionChecksXsrfBeforeFactoryDiscovery()throws Exception {
        try(var f=new Fixture()){
            var denied=new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);
            doThrow(denied).when(f.service).checkXSRFToken(any());
            assertSame(denied,assertThrows(GwtKuraException.class,()->f.service.deleteCloudServiceFromFactory(new GwtXSRFToken(),"factory","cloud")));
            verifyNoInteractions(f.cs,f.revisions);
        }
    }
    @Test void oldPidOnlyPubSubDeletionRejectsWithoutLegacyWrite()throws Exception {
        try(var f=new Fixture()){
            var error=assertThrows(GwtKuraException.class,()->f.service.deletePubSubInstance(new GwtXSRFToken(),PID));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,error.getCode());f.noLegacy();verifyNoInteractions(f.revisions);
        }
    }
    @Test void displayedRevisionReachesOneCoreDeletionPlan()throws Throwable {
        try(var f=new Fixture()){
            f.delete(PID,TOKEN);
            verify(f.revisions,times(1)).applyConfigurationPlanIfUnchanged(eq(List.of()),eq(List.of()),eq(Set.of(PID)),eq(Map.of(PID,TOKEN)));
            f.noLegacy();verify(f.service).checkXSRFToken(any());
        }
    }
    @Test void missingOrMalformedBaselineCannotReachCore()throws Throwable {
        for(String revision:new String[]{null,"old"})try(var f=new Fixture()){
            var error=assertThrows(GwtKuraException.class,()->f.delete(PID,revision));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT,error.getCode());verifyNoInteractions(f.revisions);f.noLegacy();
        }
    }
    @Test void nonPubSubPidCannotReachCore()throws Throwable {
        try(var f=new Fixture()){
            var error=assertThrows(GwtKuraException.class,()->f.delete("unrelated",TOKEN));
            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT,error.getCode());verifyNoInteractions(f.revisions);f.noLegacy();
        }
    }
    @Test void staleCoreRejectionRemainsConflictWithoutFallback()throws Throwable {
        try(var f=new Fixture()){
            doThrow(new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.CONFLICT)).when(f.revisions)
                    .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
            var error=assertThrows(GwtKuraException.class,()->f.delete(PID,TOKEN));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT,error.getCode());f.noLegacy();
        }
    }
    @Test void postDispatchFailureIsUnknownWithNoRetryAndNoProviderDetail()throws Throwable {
        try(var f=new Fixture()){
            doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE,"private-secret")).when(f.revisions)
                    .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
            var error=assertThrows(GwtKuraException.class,()->f.delete(PID,TOKEN));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,error.getCode());assertFalse(error.toString().contains("private-secret"));
            verify(f.revisions,times(1)).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());f.noLegacy();
        }
    }
    @Test void conditionalPubSubDeletionChecksXsrfBeforeAuthorizationAndDispatch()throws Throwable {
        try(var f=new Fixture()){
            var denied=new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);doThrow(denied).when(f.service).checkXSRFToken(any());
            assertSame(denied,assertThrows(GwtKuraException.class,()->f.delete(PID,TOKEN)));verifyNoInteractions(f.revisions);f.noLegacy();
        }
    }
}
