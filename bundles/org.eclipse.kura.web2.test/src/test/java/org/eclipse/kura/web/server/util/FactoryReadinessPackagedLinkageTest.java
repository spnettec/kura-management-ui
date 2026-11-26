package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.Test;
import org.osgi.framework.*;
import org.osgi.framework.dto.ServiceReferenceDTO;
import org.osgi.service.component.runtime.*;
import org.osgi.service.component.runtime.dto.*;

/** Exercise packaged bytecode with only its declared OSGi imports, rather than the broad test classpath. */
class FactoryReadinessPackagedLinkageTest {
    @Test void packagedReadinessCanLinkAndReadTheExactServiceDto() throws Exception {
        Path jar=Path.of("../org.eclipse.kura.web2/target/org.eclipse.kura.web2-3.0.0-SNAPSHOT.jar");
        String imports;
        try(var archive=new JarFile(jar.toFile())){imports=archive.getManifest().getMainAttributes().getValue("Import-Package");}
        var loader=new URLClassLoader(new URL[]{jar.toUri().toURL()},getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
                if(name.startsWith("org.osgi.")) {
                    String pkg=name.substring(0,name.lastIndexOf('.'));
                    if(!java.util.regex.Pattern.compile("(?:^|,)\\s*"+java.util.regex.Pattern.quote(pkg)+"(?:;|,|$)").matcher(imports).find())
                        throw new ClassNotFoundException("undeclared OSGi package: "+pkg);
                }
                if(name.equals("org.eclipse.kura.web.server.util.FactoryActivationObserver")||name.equals("org.eclipse.kura.web.server.util.GwtServerUtil")){
                    Class<?> value=findLoadedClass(name);if(value==null)value=findClass(name);if(resolve)resolveClass(value);return value;
                }
                return super.loadClass(name,resolve);
            }
        };
        try(loader) {
            var context=mock(BundleContext.class);var runtime=mock(ServiceComponentRuntime.class);var reference=mock(ServiceReference.class);
            when(reference.getProperty("kura.service.pid")).thenReturn("owned");when(reference.getProperty("component.id")).thenReturn(4L);
            when(reference.getProperty(Constants.SERVICE_ID)).thenReturn(9L);
            when(context.getAllServiceReferences(isNull(),anyString())).thenReturn(new ServiceReference[]{reference});
            var description=new ComponentDescriptionDTO();description.serviceInterfaces=new String[]{Runnable.class.getName()};
            var component=new ComponentConfigurationDTO();component.id=4;component.state=ComponentConfigurationDTO.ACTIVE;
            component.description=description;component.properties=Map.of("kura.service.pid","owned");component.service=new ServiceReferenceDTO();component.service.id=9;
            when(runtime.getComponentDescriptionDTOs()).thenReturn(List.of(description));when(runtime.getComponentConfigurationDTOs(description)).thenReturn(List.of(component));
            Class<?> type=loader.loadClass("org.eclipse.kura.web.server.util.FactoryActivationObserver");
            Method await=type.getDeclaredMethod("await",BundleContext.class,ServiceComponentRuntime.class,String.class,long.class);await.setAccessible(true);
            assertEquals(true,await.invoke(null,context,runtime,"owned",5L));verify(context,never()).getService(any());
        }
    }
}
