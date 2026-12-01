/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.metatype.*;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.web.server.util.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.eclipse.kura.wire.*;
import org.eclipse.kura.wire.graph.*;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.*;

class GwtWireConditionalContractTest {
    static final String GRAPH="org.eclipse.kura.wire.graph.WireGraphService", TOKEN="a".repeat(64),FRESH="b".repeat(64);
    static ComponentConfiguration configuration(String pid,String factory,String value) {
        var component=mock(ComponentConfiguration.class);when(component.getPid()).thenReturn(pid);
        when(component.getConfigurationProperties()).thenReturn(new HashMap<>(Map.of("service.factoryPid",factory,"name",value)));
        var metadata=mock(OCD.class);var attribute=mock(AD.class);when(attribute.getId()).thenReturn("name");
        when(attribute.getName()).thenReturn("Name");when(attribute.getType()).thenReturn(Scalar.STRING);
        when(metadata.getName()).thenReturn("Component");when(metadata.getAD()).thenReturn(List.of(attribute));
        when(component.getDefinition()).thenReturn(metadata);when(component.getLocalizedDefinition(anyString())).thenReturn(metadata);return component;
    }
    static ConfigurationRevisionService.ReadView read(ComponentConfiguration component) {
        return new ConfigurationRevisionService.ReadView() {
            public ComponentConfiguration configuration(){return component;}
            public String revision(){return FRESH;}
        };
    }
    static GwtConfigComponent form(String pid,String factory) {
        var component=new GwtConfigComponent();component.setComponentId(pid);component.setFactoryPid(factory);
        var name=new GwtConfigParameter();name.setId("name");name.setType(GwtConfigParameterType.STRING);name.setValue("local-edit");
        component.setParameters(List.of(name));component.setConfigurationRevision(TOKEN);return component;
    }
    static GwtWireGraphConfiguration graph() {
        var result=new GwtWireGraphConfiguration();var component=new GwtWireComponentConfiguration();
        component.setConfiguration(form("node","component.factory"));component.setInputPortCount(1);component.setOutputPortCount(1);
        result.setWireComponentConfigurations(List.of(component));result.setWires(List.of());
        result.setConfigurationRevisions(Map.of(GRAPH,TOKEN,"node",TOKEN,"driver",TOKEN));return result;
    }
    static class Fixture implements AutoCloseable {
        final MockedStatic<FrameworkUtil> framework=mockStatic(FrameworkUtil.class,CALLS_REAL_METHODS);
        final BundleContext context = mock(BundleContext.class);
        final ConfigurationService cs=mock(ConfigurationService.class);
        final WireGraphService wires=mock(WireGraphService.class);
        final MockedStatic<ServiceLocator> statics;
        final MockedStatic<GwtServerUtil> util;
        final GwtWireGraphServiceImpl service;
        final WireGraphService.EditingView view;
        Fixture()throws Exception {
            var bundle=mock(Bundle.class);when(bundle.getBundleContext()).thenReturn(context);
            framework.when(()->FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            framework.when(()->FrameworkUtil.getBundle(GwtDriverAndAssetServiceImpl.class)).thenReturn(bundle);
            framework.when(() -> FrameworkUtil.getBundle(GwtFeatureUtil.class)).thenReturn(bundle);
            when(context.getServiceReference(WireComponentDefinitionService.class)).thenReturn(mock(ServiceReference.class));
            when(context.getServiceReference(WireGraphService.class)).thenReturn(mock(ServiceReference.class));
            var reference=mock(ServiceReference.class);when(reference.getProperty(ConfigurationService.KURA_SERVICE_PID)).thenReturn("driver");
            when(reference.getProperty(org.osgi.framework.Constants.OBJECTCLASS)).thenReturn(new String[]{Driver.class.getName()});
            var nodeReference=mock(ServiceReference.class);when(nodeReference.getProperty(ConfigurationService.KURA_SERVICE_PID)).thenReturn("node");
            when(nodeReference.getProperty(org.osgi.framework.Constants.OBJECTCLASS)).thenReturn(new String[]{WireComponent.class.getName()});
            when(context.getAllServiceReferences(null,null)).thenReturn(new ServiceReference[]{reference,nodeReference});
            var locator=mock(ServiceLocator.class);when(locator.getService(WireGraphService.class)).thenReturn(wires);
            statics=mockStatic(ServiceLocator.class);statics.when(ServiceLocator::getInstance).thenReturn(locator);
            statics.when(()->ServiceLocator.applyToServiceOptionally(eq(ConfigurationService.class),any())).thenAnswer(i->
                    ((ServiceLocator.ServiceFunction<ConfigurationService,?>)i.getArgument(1)).apply(cs));
            util=mockStatic(GwtServerUtil.class,CALLS_REAL_METHODS);
            util.when(()->GwtServerUtil.isFactoryOfAnyService("component.factory",WireComponent.class,WireEmitter.class,WireReceiver.class)).thenReturn(true);
            util.when(()->GwtServerUtil.isFactoryOfAnyService("driver.factory",Driver.class)).thenReturn(true);
            var node=configuration("node","component.factory","paired-node");
            var driver=configuration("driver","driver.factory","paired-driver");
            var stale=configuration("driver","driver.factory","stale-candidate");
            var graphConfig=configuration(GRAPH,"graph.factory","unused");
            when(cs.getComponentConfigurations(any(Filter.class))).thenReturn(List.of(stale));
            view=new WireGraphService.EditingView(new WireGraphConfiguration(List.of(new WireComponentConfiguration(node,
                    Map.of("inputPortCount",1,"outputPortCount",1,"position.x",0f,"position.y",0f))),List.of()),
                    Map.of(GRAPH,read(graphConfig),"node",read(node),"driver",read(driver)));
            when(wires.getForEditing(anySet())).thenReturn(view);
            service=spy(new GwtWireGraphServiceImpl());doNothing().when(service).checkXSRFToken(any());
        }
        void noLegacy()throws Exception {
            verify(wires,never()).update(any());verify(cs,never()).updateConfigurations(anyList());
            verify(cs,never()).updateConfigurations(anyList(),anyBoolean());
        }
        public void close(){util.close();statics.close();framework.close();}
    }
    @Test void graphAndAdditionalPropertiesComeFromThePairedViewWithOneCompleteBaselineMap()throws Exception {
        try(var f=new Fixture()) {
            var result=f.service.getWiresConfiguration(new GwtXSRFToken());
            assertEquals(Map.of(GRAPH,FRESH,"node",FRESH,"driver",FRESH),result.getConfigurationRevisions());
            assertEquals("paired-node",result.getWireComponentConfigurations().get(0).getConfiguration().getParameter("name").getValue());
            assertEquals("paired-driver",result.getAdditionalConfigurations().get(0).getParameter("name").getValue());
            assertEquals(FRESH,result.getAdditionalConfigurations().get(0).getConfigurationRevision());
            verify(f.wires,never()).get();f.noLegacy();
        }
    }
    @Test
    void theSameWiresServletObservesProviderRegistrationAndRemoval() throws Exception {
        try (var fixture = new Fixture()) {
            var servlet = fixture.service;
            var token = new GwtXSRFToken();
            when(fixture.context.getServiceReference(WireGraphService.class)).thenReturn(null);

            assertEquals(GwtKuraErrorCode.SERVICE_NOT_ENABLED, assertThrows(GwtKuraException.class,
                    () -> servlet.getWiresConfiguration(token)).getCode());
            verify(servlet).checkXSRFToken(token);
            verifyNoInteractions(fixture.wires, fixture.cs);

            when(fixture.context.getServiceReference(WireGraphService.class)).thenReturn(mock(ServiceReference.class));
            assertEquals(FRESH, servlet.getWiresConfiguration(token).getConfigurationRevisions().get("node"));

            when(fixture.context.getServiceReference(WireComponentDefinitionService.class)).thenReturn(null);
            assertEquals(GwtKuraErrorCode.SERVICE_NOT_ENABLED, assertThrows(GwtKuraException.class,
                    () -> servlet.getWiresConfiguration(token)).getCode());
            verify(fixture.wires, times(1)).getForEditing(anySet());
        }
    }

    @Test void originalDisplayedBaselinesAndDriverChangesReachOnlyTheConditionalWirePlan()throws Exception {
        try(var f=new Fixture()) {
            f.service.updateWireConfiguration(new GwtXSRFToken(),graph(),List.of(form("driver","driver.factory")));
            verify(f.wires).updateIfUnchanged(argThat(g->g.getWireComponentConfigurations().get(0).getConfiguration()
                    .getConfigurationProperties().get("name").equals("local-edit")),
                    argThat(configs->configs.size()==1&&configs.get(0).getConfigurationProperties().get("name").equals("local-edit")),
                    eq(Map.of(GRAPH,TOKEN,"node",TOKEN,"driver",TOKEN)));f.noLegacy();
        }
    }
    @Test
    void additionalDriverMustDeclareTheFactoryOfItsPairedConfiguration() throws Exception {
        for (String receivedFactory : new String[] { "another.driver.factory", null }) {
            try (var fixture = new Fixture()) {
                var driver = fixture.view.views().get("driver").configuration();
                var error = assertThrows(GwtKuraException.class, () -> fixture.service.updateWireConfiguration(
                        new GwtXSRFToken(), graph(), List.of(form("driver", receivedFactory))));

                assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT, error.getCode());
                assertEquals("driver.factory", driver.getConfigurationProperties().get("service.factoryPid"));
                assertEquals("paired-driver", driver.getConfigurationProperties().get("name"));
                verify(fixture.wires, never()).updateIfUnchanged(any(), anyList(), anyMap());
                fixture.noLegacy();
            }
        }
    }

    @Test void aMissingBaselineCannotReachAnyReadOrLegacyWrite()throws Exception {
        try(var f=new Fixture()) {
            var graph=graph();graph.setConfigurationRevisions(Map.of());
            assertEquals(GwtKuraErrorCode.CONFIGURATION_CONFLICT,assertThrows(GwtKuraException.class,()->
                    f.service.updateWireConfiguration(new GwtXSRFToken(),graph,List.of())).getCode());
            verifyNoInteractions(f.wires);f.noLegacy();
        }
    }
    @Test void coreRejectionsAreTypedAndNeverTriggerALegacyFallback()throws Exception {
        for(var reason:List.of(ConfigurationRevisionService.Reason.CONFLICT,ConfigurationRevisionService.Reason.UNSUPPORTED)) {
            try(var f=new Fixture()) {
                doThrow(new ConfigurationRevisionService.Rejected(reason)).when(f.wires).updateIfUnchanged(any(),anyList(),anyMap());
                var error=assertThrows(GwtKuraException.class,()->f.service.updateWireConfiguration(new GwtXSRFToken(),graph(),List.of()));
                assertEquals(reason==ConfigurationRevisionService.Reason.CONFLICT?GwtKuraErrorCode.CONFIGURATION_CONFLICT:
                        GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,error.getCode());f.noLegacy();
            }
        }
    }
    @Test void dispatchedFailureIsUnknownWithoutProviderDetailsOrReplay()throws Exception {
        try(var f=new Fixture()) {
            doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE,"private-provider-detail"))
                    .when(f.wires).updateIfUnchanged(any(),anyList(),anyMap());
            var error=assertThrows(GwtKuraException.class,()->f.service.updateWireConfiguration(new GwtXSRFToken(),graph(),List.of()));
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,error.getCode());
            assertFalse(error.toString().contains("private-provider-detail"));verify(f.wires,times(1)).updateIfUnchanged(any(),anyList(),anyMap());f.noLegacy();
        }
    }
    @Test void emptyGraphRetainsRemovedComponentBaselines()throws Exception {
        try(var f=new Fixture()) {
            var graph=graph();graph.setWireComponentConfigurations(List.of());
            f.service.updateWireConfiguration(new GwtXSRFToken(),graph,List.of());
            verify(f.wires).updateIfUnchanged(argThat(g->g.getWireComponentConfigurations().isEmpty()),eq(List.of()),eq(graph.getConfigurationRevisions()));f.noLegacy();
        }
    }
    @Test void unsupportedPairedReadDoesNotFallBackToLegacyGet()throws Exception {
        try(var f=new Fixture()) {
            when(f.wires.getForEditing(anySet())).thenThrow(new ConfigurationRevisionService.Rejected(ConfigurationRevisionService.Reason.UNSUPPORTED));
            assertEquals(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,assertThrows(GwtKuraException.class,()->
                    f.service.getWiresConfiguration(new GwtXSRFToken())).getCode());verify(f.wires,never()).get();
        }
    }
    @Test void changingFactoryDoesNotCopyOldFactorySecretsOrUnrelatedProperties() throws Exception {
        try(var f=new Fixture()) {
            var original=f.view.views().get("node").configuration();
            when(original.getConfigurationProperties()).thenReturn(new HashMap<>(Map.of("service.factoryPid","component.factory","name","old",
                    "legacy.only","old-private-field","shared.password",new Password("old-secret"))));
            f.util.when(()->GwtServerUtil.isFactoryOfAnyService("next.factory",WireComponent.class,WireEmitter.class,WireReceiver.class)).thenReturn(true);
            var graph=graph();var replacement=graph.getWireComponentConfigurations().get(0).getConfiguration();replacement.setFactoryPid("next.factory");
            var password=new GwtConfigParameter();password.setId("shared.password");password.setType(GwtConfigParameterType.PASSWORD);
            password.setValue(GwtServerUtil.PASSWORD_PLACEHOLDER);
            var parameters=new ArrayList<>(replacement.getParameters());parameters.add(password);replacement.setParameters(parameters);
            f.service.updateWireConfiguration(new GwtXSRFToken(),graph,List.of());
            verify(f.wires).updateIfUnchanged(argThat(g->{
                var properties=g.getWireComponentConfigurations().get(0).getConfiguration().getConfigurationProperties();
                return "next.factory".equals(properties.get("service.factoryPid"))&&!properties.containsKey("legacy.only")
                        &&!properties.containsKey("shared.password");
            }),anyList(),eq(graph.getConfigurationRevisions()));
        }
    }
    @Test void newInstancesContainOnlyTypedConfigurationFieldsAndCommonDisplayProperties()throws Exception {
        try(var f=new Fixture()) {
            var graph=graph();var instance=graph.getWireComponentConfigurations().get(0).getConfiguration();
            instance.setComponentId("new-node");instance.setIsWireComponent(true);instance.setComponentName("New name");
            instance.setComponentDescription("New description");
            f.service.updateWireConfiguration(new GwtXSRFToken(),graph,List.of());
            verify(f.wires).updateIfUnchanged(argThat(g->{
                var properties=g.getWireComponentConfigurations().get(0).getConfiguration().getConfigurationProperties();
                return properties.keySet().equals(Set.of("name","service.factoryPid",ConfigurationService.KURA_SERVICE_NAME,ConfigurationService.KURA_SERVICE_DESC))
                    && "New name".equals(properties.get(ConfigurationService.KURA_SERVICE_NAME));
            }),anyList(),eq(graph.getConfigurationRevisions()));
        }
    }
    @Test void anUnrelatedFactoryGuardCannotAuthorizeItsDeletionAsANewAsset()throws Exception {
        try(var f=new Fixture()) {
            var views=new HashMap<>(f.view.views());views.put("unrelated",read(configuration("unrelated","cloud.factory","private")));
            when(f.wires.getForEditing(anySet())).thenReturn(new WireGraphService.EditingView(f.view.graph(),views));
            var graph=graph();var baselines=graph.getConfigurationRevisions();baselines.put("unrelated",TOKEN);graph.setConfigurationRevisions(baselines);
            assertEquals(GwtKuraErrorCode.ILLEGAL_ARGUMENT,assertThrows(GwtKuraException.class,()->
                    f.service.updateWireConfiguration(new GwtXSRFToken(),graph,List.of())).getCode());
            verify(f.wires,never()).updateIfUnchanged(any(),anyList(),anyMap());f.noLegacy();
        }
    }
    @Test void dtoBaselineMapsAreCopiedAndIncludeGuardsNotPresentInTheNewGraph() {
        var source=new HashMap<>(Map.of(GRAPH,TOKEN,"removed",TOKEN));var dto=graph();dto.setConfigurationRevisions(source);source.clear();
        dto.getConfigurationRevisions().clear();assertEquals(Map.of(GRAPH,TOKEN,"removed",TOKEN),dto.getConfigurationRevisions());
    }
}
