/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.net.*;
import java.lang.reflect.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
class ConfigurationOperationTest {
    @TempDir static Path output;
    static URLClassLoader loader;static Object assertions;
    @BeforeAll static void compileProductionPolicy()throws Exception {
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","--release","11","-classpath",cp,"-d",output.toString(),
                "../org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/client/util/ConfigurationOperation.java",
                "src/test/resources/fixtures/ConfigurationOperationAssertions.java"));
        loader=new URLClassLoader(new URL[]{output.toUri().toURL()},ConfigurationOperationTest.class.getClassLoader());
        assertions=loader.loadClass("org.eclipse.kura.web.client.util.ConfigurationOperationAssertions").getConstructor().newInstance();
    }
    @AfterAll static void close()throws Exception {if(loader!=null)loader.close();}
    void run(String name)throws Throwable {try{assertions.getClass().getMethod(name).invoke(assertions);}catch(InvocationTargetException failure){throw failure.getCause();}}
    @Test void dedicatedDomainSurvivesReloadAndCancellationWithoutChangingLegacyCodec()throws Throwable {run("dedicatedDomainSurvivesReloadAndCancellationWithoutChangingLegacyCodec");}
    @Test void onlyOriginalCommittedAndCurrentlyMatchingEvidenceResumesThePage()throws Throwable {run("onlyOriginalCommittedAndCurrentlyMatchingEvidenceResumesThePage");}
    @Test void reloadCodecRetainsOnlyTheOriginalCorrelationAndNeverARequestPayload()throws Throwable {run("reloadCodecRetainsOnlyTheOriginalCorrelationAndNeverARequestPayload");}
    @Test void unknownReservedRecoveredNotFoundAndCommitWithoutObservationNeverUnlock()throws Throwable {run("unknownReservedRecoveredNotFoundAndCommitWithoutObservationNeverUnlock");}
    @Test void currentObservationAndOriginalReceiptMetadataMustBothMatch()throws Throwable {run("currentObservationAndOriginalReceiptMetadataMustBothMatch");}
    @Test void onlyMatchingRejectedOrEmptyCancelledEvidenceCanBeAcknowledgedWithoutInspection()throws Throwable {run("onlyMatchingRejectedOrEmptyCancelledEvidenceCanBeAcknowledgedWithoutInspection");}
    @Test void corruptionUnknownVersionControlCharactersAndAdditionalFieldsAreNotDiscardedOrAccepted()throws Throwable {run("corruptionUnknownVersionControlCharactersAndAdditionalFieldsAreNotDiscardedOrAccepted");}
    @Test void legacyReferenceSurvivesUpgradeAndCancellationDispatchCannotRepeatAfterReload()throws Throwable {run("legacyReferenceSurvivesUpgradeAndCancellationDispatchCannotRepeatAfterReload");}
    @Test void recoveredAcceptanceIsSeparateFromOriginalSuccessAndRequiresCurrentEvidence()throws Throwable {run("recoveredAcceptanceIsSeparateFromOriginalSuccessAndRequiresCurrentEvidence");}
    @Test void recoveredDeletionNeedsCurrentAbsenceAndNeverBecomesOriginalSuccess()throws Throwable {run("recoveredDeletionNeedsCurrentAbsenceAndNeverBecomesOriginalSuccess");}

}
