/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.script.validation.ScriptValidationError;
import org.eclipse.kura.script.validation.ScriptValidationResult;
import org.eclipse.kura.script.validation.ScriptValidationService;
import org.junit.jupiter.api.Test;

class ScriptResourceTest {
    @Test void compositionReflectsDynamicValidatorsWithoutEvaluatingAnything() {
        var core = mock(ScriptValidationService.class);
        var camel = mock(ScriptValidationService.class);
        when(core.getSupportedLanguages()).thenReturn(Set.of("JS","javascript","Python",""));
        when(camel.getSupportedLanguages()).thenReturn(Set.of("js","camel-xml","camel-yaml","bad value"));
        var resource = new ScriptResource();
        resource.validators = List.of(core,camel);
        assertEquals(Map.of("js",core,"javascript",core,"python",core,"camel-xml",camel,"camel-yaml",camel),
                resource.providers());
        resource.validators = List.of(core);
        assertEquals(Set.of("js","javascript","python"),resource.providers().keySet());
        verify(core,never()).validate(anyString(),anyString());
        verify(camel,never()).validate(anyString(),anyString());
    }

    @Test void aWarningFromAnUnavailableEngineIsNotASuccessOrASyntaxFailure() {
        var warning = new ScriptValidationError(-1,-1,"binary source required","warning");
        var absent = ScriptValidationResult.invalid(List.of(warning));
        assertEquals("unavailable",ScriptResource.report("wasm",absent).status());
        var mixed = ScriptValidationResult.invalid(List.of(warning,new ScriptValidationError(2,3,"syntax","error")));
        var report = ScriptResource.report("js",mixed);
        assertEquals("invalid",report.status());
        assertEquals(2,report.errors().get(1).line());
        assertEquals(3,report.errors().get(1).column());
        assertEquals("valid",ScriptResource.report("python",ScriptValidationResult.valid()).status());
    }

    @Test void useCamelDiagnosticsOnlyWhenTheProviderOmitsALocation() {
        var errors = ScriptValidationResult.invalid(List.of(
                new ScriptValidationError(-1,-1,"/Route.java:3: error: syntax","error"),
                new ScriptValidationError(-1,-1,"bad element @1:24)","error"),
                new ScriptValidationError(20,5,"/Route.java:4: error: syntax","error")));
        assertEquals(3,ScriptResource.report("camel-java",errors).errors().get(0).line());
        assertEquals(20,ScriptResource.report("camel-java",errors).errors().get(2).line());
        assertEquals(24,ScriptResource.report("camel-xml",errors).errors().get(1).column());
        assertEquals(-1,ScriptResource.report("groovy",errors).errors().get(0).line());
    }

    @Test void capDiagnosticsAndRejectMissingResults() {
        var longError = new ScriptValidationError(1,2,"x".repeat(2500),"error");
        var result = ScriptResource.report("groovy",ScriptValidationResult.invalid(Collections.nCopies(200,longError)));
        assertEquals(200,result.total());
        assertEquals(80,result.errors().size());
        assertTrue(result.errors().getFirst().message().endsWith("…"));
        assertThrows(IllegalStateException.class,() -> ScriptResource.report("js",null));
    }
}
