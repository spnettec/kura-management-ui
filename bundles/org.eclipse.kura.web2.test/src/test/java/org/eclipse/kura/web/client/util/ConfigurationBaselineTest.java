package org.eclipse.kura.web.client.util;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.*;
import javax.tools.ToolProvider;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ConfigurationBaselineTest {
    @TempDir static Path output;
    static URLClassLoader loader;
    static Method select;
    @BeforeAll static void compileProductionPolicy() throws Exception {
        Path source=Path.of("../org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/client/util/ConfigurationBaseline.java");
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","-classpath",cp,"-d",output.toString(),source.toString()));
        loader=new URLClassLoader(new URL[]{output.toUri().toURL()},ConfigurationBaselineTest.class.getClassLoader());
        select=loader.loadClass("org.eclipse.kura.web.client.util.ConfigurationBaseline").getMethod("select",String.class,List.class);
    }
    @AfterAll static void closeLoader() throws Exception {if(loader!=null)loader.close();}
    static GwtConfigComponent view(String pid,String revision,String value) {
        var c=new GwtConfigComponent();c.setComponentId(pid);c.setConfigurationRevision(revision);
        var p=new GwtConfigParameter();p.setId("count");p.setValue(value);p.setType(GwtConfigParameterType.INTEGER);
        c.setParameters(new ArrayList<>(List.of(p)));return c;
    }
    static GwtConfigComponent select(String pid,List<GwtConfigComponent> views) throws Exception {
        return(GwtConfigComponent)select.invoke(null,pid,views);
    }
    @Test void theNewRevisionAlwaysTravelsWithItsActualServerValues() throws Exception {
        var server=view("owned","b".repeat(64),"12");
        var current=select("owned",List.of(view("other","a".repeat(64),"7"),server));
        assertEquals("b".repeat(64),current.getConfigurationRevision());assertEquals("12",current.getParameter("count").getValue());
        current.getParameter("count").setValue("edited");assertEquals("12",server.getParameter("count").getValue());
    }
    @Test void missingOrUnsettledViewsCannotProduceAnEditableBaseline() throws Exception {
        for(String revision:new String[]{null,"","latest","A".repeat(64),"a".repeat(63)}) {
            assertNull(select("owned",List.of(view("owned",revision,"12"))));
        }
        assertNull(select("owned",List.of(view("other","a".repeat(64),"7"))));
        assertNull(select("owned",null));assertNull(select(null,List.of()));
    }
    @Test void duplicatePidViewsCannotAuthorizeAnyFollowingWrite() throws Exception {
        assertNull(select("owned",List.of(view("owned","a".repeat(64),"7"),view("owned","b".repeat(64),"12"))));
    }
    @Test void readOnlyViewsKeepTheirActualValuesWithoutReceivingWriteAuthority() throws Exception {
        var method=loader.loadClass("org.eclipse.kura.web.client.util.ConfigurationBaseline")
                .getMethod("selectDisplay",String.class,List.class);
        var source=view("owned",null,"actual");
        var display=(GwtConfigComponent)method.invoke(null,"owned",List.of(source));
        assertEquals("actual",display.getParameter("count").getValue());
        assertNull(display.getConfigurationRevision());
        assertNull(select("owned",List.of(display)));
        display.getParameter("count").setValue("local");
        assertEquals("actual",source.getParameter("count").getValue());
        assertNull(method.invoke(null,"owned",List.of(source,source)));
        assertNull(method.invoke(null,"foreign",List.of(source)));
    }
}
