package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.*;
import org.eclipse.kura.cloudconnection.*;
import org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory;
import org.eclipse.kura.cloudconnection.publisher.CloudPublisher;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.metatype.*;
import org.eclipse.kura.web.server.util.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.*;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;

class GwtCloudStackContractTest {
    static final String ROOT="owned.cloud",DATA="owned.data",TRANSPORT="owned.transport",FACTORY="root.factory",TOKEN="a".repeat(64);
    static ConfigurationRevisionService.ReadView read(String pid,String factory,String value){
        var config=mock(ComponentConfiguration.class);when(config.getPid()).thenReturn(pid);
        when(config.getConfigurationProperties()).thenReturn(new HashMap<>(Map.of("service.factoryPid",factory,"name",value)));
        var definition=mock(OCD.class);when(definition.getName()).thenReturn(pid);var ad=mock(AD.class);
        when(ad.getId()).thenReturn("name");when(ad.getType()).thenReturn(Scalar.STRING);when(definition.getAD()).thenReturn(List.of(ad));
        when(config.getDefinition()).thenReturn(definition);when(config.getLocalizedDefinition(anyString())).thenReturn(definition);
        return new ConfigurationRevisionService.ReadView(){public ComponentConfiguration configuration(){return config;}public String revision(){return TOKEN;}};
    }
    static class Fixture implements AutoCloseable {
        final MockedStatic<FrameworkUtil> framework=mockStatic(FrameworkUtil.class);
        final MockedStatic<ServiceLocator> statics;
        final MockedStatic<GwtComponentServiceInternal> helper;
        final MockedStatic<GwtServerUtil> util;
        final BundleContext context=mock(BundleContext.class);
        final CloudConnectionFactory factory=mock(CloudConnectionFactory.class);
        final ConfigurationRevisionService revisions=mock(ConfigurationRevisionService.class);
        final ServiceComponentRuntime runtime=mock(ServiceComponentRuntime.class);
        final ServiceReference reference=mock(ServiceReference.class);
        final GwtCloudConnectionServiceImpl service;
        final Map<String,ConfigurationRevisionService.ReadView> views=Map.of(ROOT,read(ROOT,FACTORY,"paired-root"),
                DATA,read(DATA,"data.factory","paired-data"),TRANSPORT,read(TRANSPORT,"transport.factory","paired-transport"));
        Fixture()throws Exception {
            var bundle=mock(Bundle.class);when(bundle.getBundleContext()).thenReturn(context);
            framework.when(()->FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            framework.when(()->FrameworkUtil.getBundle(GwtCloudConnectionServiceImpl.class)).thenReturn(bundle);
            when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{reference});
            when(context.getService(reference)).thenReturn(factory);when(factory.getFactoryPid()).thenReturn(FACTORY);
            when(factory.readConfigurationForEditing(ROOT)).thenReturn(views);
            when(factory.createConfigurationIfAbsent(eq(ROOT),any(),any())).thenReturn(views.keySet());
            var locator=mock(ServiceLocator.class);when(locator.getService(ConfigurationRevisionService.class)).thenReturn(revisions);
            statics=mockStatic(ServiceLocator.class);statics.when(ServiceLocator::getInstance).thenReturn(locator);
            statics.when(()->ServiceLocator.applyToServiceOptionally(eq(ServiceComponentRuntime.class),any())).thenAnswer(i->
                    ((ServiceLocator.ServiceFunction<ServiceComponentRuntime,?>)i.getArgument(1)).apply(runtime));
            helper=mockStatic(GwtComponentServiceInternal.class,CALLS_REAL_METHODS);
            helper.when(()->GwtComponentServiceInternal.observeCreatedFactoryComponents(anySet())).thenAnswer(i->null);
            util=mockStatic(GwtServerUtil.class,CALLS_REAL_METHODS);
            util.when(()->GwtServerUtil.providesService(ROOT,CloudEndpoint.class)).thenReturn(true);
            when(revisions.readRevisionView(ROOT)).thenReturn(views.get(ROOT));
            service=spy(new GwtCloudConnectionServiceImpl());doNothing().when(service).checkXSRFToken(any());
        }
        Map<String,String> expected(){return Map.of(ROOT,TOKEN,DATA,TOKEN,TRANSPORT,TOKEN);}
        void noLegacy()throws Exception{verify(factory,never()).createConfiguration(anyString(),any(),any());verify(factory,never()).deleteConfiguration(anyString());}
        public void close(){util.close();helper.close();statics.close();framework.close();}
    }
    @Test void wholeStackViewPairsAllMembersTokensAndValuesWithoutASecondRead()throws Exception{
        try(var f=new Fixture()){var result=f.service.getCloudStackForEditing(FACTORY,ROOT);
            assertEquals(f.expected(),result.getRevisions());assertEquals(ROOT,result.getRootPid());assertEquals(FACTORY,result.getFactoryPid());
            assertEquals(3,result.getConfigurations().size());var data=result.getConfigurations().stream().filter(c->DATA.equals(c.getComponentId())).findFirst().orElseThrow();
            assertEquals("paired-data",data.getParameter("name").getValue());assertEquals(TOKEN,data.getConfigurationRevision());
            verifyNoInteractions(f.revisions);f.noLegacy();verify(f.context).ungetService(f.reference);}
    }
    @Test void creationCallsOneNativeConditionalOperationThenReadOnlyReadiness()throws Exception{
        try(var f=new Fixture()){f.service.createCloudServiceFromFactory(new GwtXSRFToken(),FACTORY,ROOT,"name","description");
            verify(f.factory,times(1)).createConfigurationIfAbsent(ROOT,"name","description");
            f.helper.verify(()->GwtComponentServiceInternal.observeCreatedFactoryComponents(f.views.keySet()));f.noLegacy();}
    }
    @Test void deletionCarriesTheDisplayedCompleteMapToOneNativeOperation()throws Exception{
        try(var f=new Fixture()){f.service.deleteCloudServiceFromFactoryIfUnchanged(new GwtXSRFToken(),FACTORY,ROOT,f.expected());
            verify(f.factory,times(1)).deleteConfigurationIfUnchanged(ROOT,f.expected());f.noLegacy();}
    }
    @Test void missingAndDuplicateFactoryServicesRejectBeforeAnyNativeWrite()throws Exception{
        for(boolean duplicate:new boolean[]{false,true})try(var f=new Fixture()){
            when(f.context.getAllServiceReferences(isNull(),anyString())).thenReturn(duplicate?
                    new ServiceReference[]{f.reference,mock(ServiceReference.class)}:null);
            if(duplicate){var refs=f.context.getAllServiceReferences(null,"filter");doReturn(f.factory).when(f.context).getService(refs[1]);}
            var error=assertThrows(GwtKuraException.class,()->f.service.createCloudServiceFromFactory(new GwtXSRFToken(),FACTORY,ROOT,"n","d"));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,error.getCode());verify(f.factory,never()).createConfigurationIfAbsent(anyString(),any(),any());f.noLegacy();}
    }
    @Test void typedPreAdmissionRejectionsNeverBecomeUnknownOrFallBack()throws Exception{
        for(var reason:List.of(ConfigurationRevisionService.Reason.CONFLICT,ConfigurationRevisionService.Reason.UNSUPPORTED))try(var f=new Fixture()){
            doThrow(new ConfigurationRevisionService.Rejected(reason)).when(f.factory).deleteConfigurationIfUnchanged(anyString(),anyMap());
            var error=assertThrows(GwtKuraException.class,()->f.service.deleteCloudServiceFromFactoryIfUnchanged(new GwtXSRFToken(),FACTORY,ROOT,f.expected()));
            assertEquals(reason==ConfigurationRevisionService.Reason.CONFLICT?GwtKuraErrorCode.CONFIGURATION_CONFLICT:GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,error.getCode());f.noLegacy();}
    }
    @Test void postDispatchFailureOrReadinessTimeoutIsUnknownAndNeverReplayed()throws Exception{
        for(boolean readiness:new boolean[]{false,true})try(var f=new Fixture()){
            if(readiness)f.helper.when(()->GwtComponentServiceInternal.observeCreatedFactoryComponents(anySet()))
                    .thenThrow(new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN));
            else doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE,"private-secret")).when(f.factory)
                    .createConfigurationIfAbsent(anyString(),any(),any());
            var error=assertThrows(GwtKuraException.class,()->f.service.createCloudServiceFromFactory(new GwtXSRFToken(),FACTORY,ROOT,"n","d"));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,error.getCode());assertFalse(error.toString().contains("private-secret"));
            verify(f.factory,times(1)).createConfigurationIfAbsent(ROOT,"n","d");f.noLegacy();}
    }
    @Test void pidOnlyStackDeleteAndUnguardedPubSubCreateRejectWithoutLegacyWrites()throws Exception{
        try(var f=new Fixture()){
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,assertThrows(GwtKuraException.class,
                    ()->f.service.deleteCloudServiceFromFactory(new GwtXSRFToken(),FACTORY,ROOT)).getCode());
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,assertThrows(GwtKuraException.class,
                    ()->f.service.createPubSubInstance(new GwtXSRFToken(),"pub","pub.factory",ROOT,"n","d")).getCode());f.noLegacy();verifyNoInteractions(f.revisions);}
    }
    @Test void tokenFailurePrecedesFactoryRegistryAndConditionalDispatch()throws Exception{
        try(var f=new Fixture()){var denied=new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);doThrow(denied).when(f.service).checkXSRFToken(any());
            assertSame(denied,assertThrows(GwtKuraException.class,()->f.service.deleteCloudServiceFromFactoryIfUnchanged(new GwtXSRFToken(),FACTORY,ROOT,f.expected())));
            verify(f.context,never()).getAllServiceReferences(any(),any());f.noLegacy();}
    }
    @Test void pubSubCreationBindsActualFactoryToDisplayedEndpointRevision()throws Exception{
        try(var f=new Fixture()){var descriptor=new ComponentDescriptionDTO();descriptor.serviceInterfaces=new String[]{CloudPublisher.class.getName()};
            descriptor.name="pub.component";descriptor.configurationPid=new String[]{"pub.factory"};
            descriptor.properties=Map.of("service.pid","pub.factory","cloud.connection.factory.pid",FACTORY);
            when(f.runtime.getComponentDescriptionDTOs()).thenReturn(List.of(descriptor));
            f.helper.when(()->GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(anyString(),anyString(),anyMap(),anyMap())).thenAnswer(i->null);
            f.service.createPubSubInstanceIfUnchanged(new GwtXSRFToken(),"pub","pub.factory",ROOT,"n","d",TOKEN);
            f.helper.verify(()->GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(eq("pub.factory"),eq("pub"),
                    argThat(values->ROOT.equals(values.get("cloud.endpoint.service.pid"))),eq(Map.of(ROOT,TOKEN))));f.noLegacy();}
    }
    @Test void staleEndpointOrUnrelatedFactoryCannotCreateAPubSub()throws Exception{
        for(boolean stale:new boolean[]{false,true})try(var f=new Fixture()){
            var descriptor=new ComponentDescriptionDTO();descriptor.serviceInterfaces=new String[]{CloudPublisher.class.getName()};
            descriptor.name="pub.component";descriptor.configurationPid=new String[]{"pub.factory"};
            descriptor.properties=Map.of("service.pid","pub.factory","cloud.connection.factory.pid","unrelated.factory");
            when(f.runtime.getComponentDescriptionDTOs()).thenReturn(List.of(descriptor));
            var error=assertThrows(GwtKuraException.class,()->f.service.createPubSubInstanceIfUnchanged(new GwtXSRFToken(),"pub","pub.factory",ROOT,"n","d",stale?"b".repeat(64):TOKEN));
            assertEquals(stale?GwtKuraErrorCode.CONFIGURATION_CONFLICT:GwtKuraErrorCode.ILLEGAL_ARGUMENT,error.getCode());
            f.helper.verify(()->GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(anyString(),anyString(),anyMap(),anyMap()),never());f.noLegacy();}
    }
    @Test void duplicatePubSubFactoryDescriptionsRejectBeforeConditionalCreation()throws Exception{
        try(var f=new Fixture()){
            var first=new ComponentDescriptionDTO();first.name="first.publisher";first.configurationPid=new String[]{"pub.factory"};
            first.serviceInterfaces=new String[]{CloudPublisher.class.getName()};
            first.properties=Map.of("cloud.connection.factory.pid",FACTORY);
            var second=new ComponentDescriptionDTO();second.name="second.publisher";second.configurationPid=new String[]{"pub.factory"};
            second.serviceInterfaces=new String[]{CloudPublisher.class.getName()};second.properties=first.properties;
            when(f.runtime.getComponentDescriptionDTOs()).thenReturn(List.of(first,second));
            var error=assertThrows(GwtKuraException.class,()->f.service.createPubSubInstanceIfUnchanged(new GwtXSRFToken(),"pub","pub.factory",ROOT,"n","d",TOKEN));
            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT,error.getCode());
            f.helper.verify(()->GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(anyString(),anyString(),anyMap(),anyMap()),never());f.noLegacy();
        }
    }
    @Test void servicePidAliasCannotRedirectAConditionalPubSubCreation()throws Exception{
        try(var f=new Fixture()){
            var descriptor=new ComponentDescriptionDTO();descriptor.name="pub.component";descriptor.configurationPid=new String[]{"actual.factory"};
            descriptor.serviceInterfaces=new String[]{CloudPublisher.class.getName()};
            descriptor.properties=Map.of("service.pid","pub.factory","cloud.connection.factory.pid",FACTORY);
            when(f.runtime.getComponentDescriptionDTOs()).thenReturn(List.of(descriptor));
            var error=assertThrows(GwtKuraException.class,()->f.service.createPubSubInstanceIfUnchanged(new GwtXSRFToken(),"pub","pub.factory",ROOT,"n","d",TOKEN));
            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT,error.getCode());
            f.helper.verify(()->GwtComponentServiceInternal.createFactoryComponentIfDependenciesUnchanged(anyString(),anyString(),anyMap(),anyMap()),never());f.noLegacy();
        }
    }
}
