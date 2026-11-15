package org.eclipse.kura.web.client.util;

import static org.junit.jupiter.api.Assertions.*;
import org.eclipse.kura.web.shared.*;
import com.google.gwt.user.client.rpc.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.net.*;
import java.lang.reflect.*;
import javax.tools.ToolProvider;

class ConfigurationWriteFailureTest {
    @TempDir static Path output;
    static URLClassLoader loader;
    static Method normalize;
    static Method isUnknown;
    @BeforeAll static void compileProductionClientPolicy() throws Exception {
        Path source=Path.of("../org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/client/util/ConfigurationWriteFailure.java");
        assertTrue(Files.isRegularFile(source));
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","-classpath",cp,"-d",output.toString(),source.toString()));
        loader=new URLClassLoader(new URL[]{output.toUri().toURL()},ConfigurationWriteFailureTest.class.getClassLoader());
        normalize=loader.loadClass("org.eclipse.kura.web.client.util.ConfigurationWriteFailure").getDeclaredMethod("normalize",Throwable.class);
        normalize.setAccessible(true);
        isUnknown=loader.loadClass("org.eclipse.kura.web.client.util.ConfigurationWriteFailure").getDeclaredMethod("isOutcomeUnknown",Throwable.class);
        isUnknown.setAccessible(true);
    }
    @AfterAll static void closeLoader() throws Exception {if(loader!=null)loader.close();}
    static Throwable normalize(Throwable error) {
        try{return (Throwable)normalize.invoke(null,error);}catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    @Test void lostOrInvalidRepliesAreUnknownWithoutDetails() {
        for(Throwable cause:new Throwable[]{new StatusCodeException(0,"interrupted"),new StatusCodeException(500,"private server detail"),
                new InvocationException("lost response"),new GwtKuraException("legacy duplicate guess"),new RuntimeException("private")}) {
            Throwable actual=normalize(cause);
            assertEquals(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,((GwtKuraException)actual).getCode());
            assertFalse(actual.toString().contains("private"));
        }
    }
    @Test void actualTypedRejectionsAndUnknownArePreserved() {
        for(var code:new GwtKuraErrorCode[]{GwtKuraErrorCode.CONFIGURATION_CONFLICT,GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN,
                GwtKuraErrorCode.OPERATION_NOT_SUPPORTED,GwtKuraErrorCode.ILLEGAL_ARGUMENT}) {
            var error=new GwtKuraException(code);assertSame(error,normalize(error));
        }
    }
    @Test void authenticationFailuresRetainTheExistingLoginHandling() {
        for(int code:new int[]{401,403}) {var error=new StatusCodeException(code,"auth");assertSame(error,normalize(error));}
    }
    @Test void uncertainWriteMustSealTheCurrentEditorButAdmissionRejectionsDoNot() throws Exception {
        for (Throwable error : new Throwable[]{new InvocationException("lost"),new RuntimeException("bad reply"),
                new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN)}) {
            assertEquals(true,isUnknown.invoke(null,error));
        }
        for (Throwable error : new Throwable[]{new StatusCodeException(401,"auth"),new StatusCodeException(403,"auth"),
                new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT),
                new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED),
                new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT)}) {
            assertEquals(false,isUnknown.invoke(null,error));
        }
    }
}
