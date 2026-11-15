/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.osgi.framework.*;
import org.osgi.framework.dto.ServiceReferenceDTO;
import org.osgi.service.component.runtime.*;
import org.osgi.service.component.runtime.dto.*;

class FactoryReadinessContractTest {
    static class Fixture {
        final BundleContext context=mock(BundleContext.class);
        final ServiceComponentRuntime runtime=mock(ServiceComponentRuntime.class);
        final ComponentDescriptionDTO selector=new ComponentDescriptionDTO(),actual=new ComponentDescriptionDTO();
        final ComponentConfigurationDTO component=new ComponentConfigurationDTO();
        final ServiceReference<?> reference=mock(ServiceReference.class);
        Fixture()throws Exception {
            when(reference.getProperty("kura.service.pid")).thenReturn("owned");
            when(reference.getProperty("component.id")).thenReturn(4L);
            when(reference.getProperty(Constants.SERVICE_ID)).thenReturn(9L);
            when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{reference});
            actual.serviceInterfaces=new String[]{Runnable.class.getName()};
            component.id=4;component.description=actual;component.properties=Map.of("kura.service.pid","owned");
            component.state=ComponentConfigurationDTO.SATISFIED;component.service=new ServiceReferenceDTO();component.service.id=9;
            when(runtime.getComponentDescriptionDTOs()).thenReturn(List.of(selector));
            when(runtime.getComponentConfigurationDTOs(selector)).thenReturn(List.of(component));
        }
        boolean ready()throws Exception{return FactoryActivationObserver.await(context,runtime,"owned",5);}
        void noAcquire(){verify(context,never()).getService(any());}
    }
    @Test void aRegisteredSatisfiedDelayedServiceIsReadyWithoutInstantiation()throws Exception {
        var f=new Fixture();assertTrue(f.ready());f.noAcquire();
    }
    @Test void immediateServicesStillWaitForActiveAndCannotUseTheOuterDescriptionAsFreshMetadata()throws Exception {
        var f=new Fixture();f.selector.immediate=false;f.actual.immediate=true;assertFalse(f.ready());
        f.component.state=ComponentConfigurationDTO.ACTIVE;assertTrue(f.ready());f.noAcquire();
    }
    @Test void unsatisfiedOrFailedDelayedConfigurationsDoNotBecomeReady()throws Exception {
        for(int state:new int[]{ComponentConfigurationDTO.UNSATISFIED_CONFIGURATION,ComponentConfigurationDTO.UNSATISFIED_REFERENCE,ComponentConfigurationDTO.FAILED_ACTIVATION}){
            var f=new Fixture();f.component.state=state;assertFalse(f.ready());f.noAcquire();
        }
    }
    @Test void aStaleServiceRegistrationDoesNotAuthorizeAReplacementWithTheSameComponentId()throws Exception {
        var f=new Fixture();f.component.service.id=10;f.component.state=ComponentConfigurationDTO.ACTIVE;assertFalse(f.ready());f.noAcquire();
    }
    @Test void missingCurrentDescriptionOrRegisteredServiceNeverManufacturesReady()throws Exception {
        var f=new Fixture();f.component.description=null;assertFalse(f.ready());
        f.component.description=f.actual;f.component.service=null;assertFalse(f.ready());f.noAcquire();
    }
    @Test void aComponentFactoryOrNoServiceDefinitionIsNotAnOrdinaryDelayedInstance()throws Exception {
        var f=new Fixture();f.actual.factory="component-factory";assertFalse(f.ready());
        f.actual.factory=null;f.actual.serviceInterfaces=new String[0];assertFalse(f.ready());f.noAcquire();
    }
}
