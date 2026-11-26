package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.osgi.framework.*;
import org.osgi.service.component.runtime.*;
import org.osgi.service.component.runtime.dto.*;

class FactoryActivationObserverTest {
    @Test void anImmediateDsServiceCannotBlockTheDeadlineByBeingAcquired() throws Exception {
        var context=mock(BundleContext.class);var runtime=mock(ServiceComponentRuntime.class);var ref=mock(ServiceReference.class);
        String pid="literal*(a)\\b";when(ref.getProperty("kura.service.pid")).thenReturn(pid);when(ref.getProperty("component.id")).thenReturn(4L);when(ref.getProperty(Constants.SERVICE_ID)).thenReturn(9L);
        when(context.getAllServiceReferences(isNull(),anyString())).thenAnswer(i->{
            assertTrue(FrameworkUtil.createFilter(i.getArgument(1)).matches(Map.of("kura.service.pid",pid)));
            return new ServiceReference[]{ref};
        });
        var description=new ComponentDescriptionDTO();description.immediate=true;
        var component=new ComponentConfigurationDTO();component.id=4;component.description=description;
        component.service=new org.osgi.framework.dto.ServiceReferenceDTO();component.service.id=9;
        component.properties=Map.of("kura.service.pid",pid);component.state=ComponentConfigurationDTO.SATISFIED;
        when(runtime.getComponentDescriptionDTOs()).thenReturn(List.of(description));
        when(runtime.getComponentConfigurationDTOs(description)).thenReturn(List.of(component));
        doAnswer(i->{throw new AssertionError("never acquire/activate target service");}).when(context).getService(any());
        long start=System.nanoTime();assertFalse(FactoryActivationObserver.await(context,runtime,pid,30));
        assertTrue(System.nanoTime()-start<2_000_000_000L);verify(context,never()).getService(any());
        component.state=ComponentConfigurationDTO.ACTIVE;assertTrue(FactoryActivationObserver.await(context,runtime,pid,30));
        component.state=ComponentConfigurationDTO.FAILED_ACTIVATION;assertFalse(FactoryActivationObserver.await(context,runtime,pid,30));
        verify(context,never()).getService(any());
    }
    @Test void unrelatedActiveDsAndWildcardReferencesCannotProveActivation() throws Exception {
        var context=mock(BundleContext.class);var runtime=mock(ServiceComponentRuntime.class);var ref=mock(ServiceReference.class);
        when(ref.getProperty("kura.service.pid")).thenReturn("other");when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{ref});
        assertFalse(FactoryActivationObserver.await(context,runtime,"*",5));verifyNoInteractions(runtime);verify(context,never()).getService(any());
    }
    @Test void aNonDsRegistrationIsObservedWithoutObtainingItsService() throws Exception {
        var context=mock(BundleContext.class);var runtime=mock(ServiceComponentRuntime.class);var ref=mock(ServiceReference.class);
        when(ref.getProperty("kura.service.pid")).thenReturn("programmatic");when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{ref});
        assertTrue(FactoryActivationObserver.await(context,runtime,"programmatic",5));verifyNoInteractions(runtime);verify(context,never()).getService(any());
    }
}
