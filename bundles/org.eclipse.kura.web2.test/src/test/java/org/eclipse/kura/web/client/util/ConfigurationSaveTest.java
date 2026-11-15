package org.eclipse.kura.web.client.util;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.net.*;
import java.lang.reflect.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ConfigurationSaveTest {
    @TempDir static Path output;
    static URLClassLoader loader;static Class<?> harness;
    @BeforeAll static void compileProductionFlow()throws Exception {
        Path source=Path.of("../org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/client/util");
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","--release","11","-classpath",cp,"-d",output.toString(),
            source.resolve("ConfigurationBaseline.java").toString(),source.resolve("ConfigurationSave.java").toString(),"src/test/resources/fixtures/ConfigurationSaveHarness.java"));
        loader=new URLClassLoader(new URL[]{output.toUri().toURL()},ConfigurationSaveTest.class.getClassLoader());harness=loader.loadClass("fixture.ConfigurationSaveHarness");
    }
    @AfterAll static void close()throws Exception {if(loader!=null)loader.close();}
    void run(String name)throws Throwable {try{harness.getMethod(name).invoke(null);}catch(InvocationTargetException failure){throw failure.getCause();}}
    @Test void serverValuesAndTokenAreAdoptedTogether()throws Throwable{run("serverValuesAndTokenAreAdoptedTogether");}
    @Test void acknowledgedReadFailureNeverReplaysOrBecomesWriteFailure()throws Throwable{run("acknowledgedReadFailureNeverReplaysOrBecomesWriteFailure");}
    @Test void transientObservationRetriesOnlyReads()throws Throwable{run("transientObservationRetriesOnlyReads");}
    @Test void failedWriteDoesNotReadOrRetry()throws Throwable{run("failedWriteDoesNotReadOrRetry");}
    @Test void invalidOrForeignViewsCannotReceiveAnEditableToken()throws Throwable{run("invalidOrForeignViewsCannotReceiveAnEditableToken");}
    @Test void capturedIntentIsDetachedFromLaterFormEdits()throws Throwable{run("capturedIntentIsDetachedFromLaterFormEdits");}
    @Test void duplicateAcknowledgementsAndReadCallbacksAreIgnored()throws Throwable{run("duplicateAcknowledgementsAndReadCallbacksAreIgnored");}
    @Test void synchronousReadFailuresRemainBoundedObservationFailures()throws Throwable{run("synchronousReadFailuresRemainBoundedObservationFailures");}
    @Test void secondSaveUsesObservedVersion()throws Throwable{run("secondSaveUsesObservedVersion");}
    @Test void lifecycleVersionsMustMatchEveryRenderedPairedView()throws Throwable{run("lifecycleVersionsMustMatchEveryRenderedPairedView");}
    @Test void unansweredReadsMustTerminateWithoutReplayingTheAcknowledgedWrite()throws Throwable{run("unansweredReadsMustTerminateWithoutReplayingTheAcknowledgedWrite");}
    @Test void aTimedOutReplyCannotReplaceAReadyBaseline()throws Throwable{run("aTimedOutReplyCannotReplaceAReadyBaseline");}
    @Test void noObservationTimerCanDecideAnUnacknowledgedWrite()throws Throwable{run("noObservationTimerCanDecideAnUnacknowledgedWrite");}
}
