/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class WireDocumentTest {
    private static final FactoryCatalog.Type TYPE =
            new FactoryCatalog.Type("factory","wire",true,0,1,1,0,1,1);
    private static final String NODE = """
            {"pid":"%s","inputPortCount":1,"outputPortCount":1,
             "renderingProperties":{"position":{"x":12.5,"y":80.1},"inputPortNames":{"0":"value"}}}
            """;
    private static final String EDGE = """
            {"emitter":"%s","receiver":"%s","emitterPort":0,"receiverPort":0}
            """;
    private static final String DATA = "{\"components\":[" + NODE.formatted("src") + "," + NODE.formatted("mid")
            + "," + NODE.formatted("sink") + "],\"wires\":[" + EDGE.formatted("src","mid") + ","
            + EDGE.formatted("mid","sink") + "," + EDGE.formatted("src","sink") + "]}";

    @Test void detachOnlyRemovesIncidentWiresAndPreservesOtherNamesAndPositions() {
        var graph = new WireDocument(DATA);
        assertEquals(2, graph.detach("mid"));
        assertEquals(Set.of("src","sink"),graph.pids());
        assertEquals(1,graph.edges());
        graph.add("new",TYPE,1,0,-10,90);
        var reloaded = new WireDocument(graph.encode());
        assertTrue(graph.same(reloaded));
        assertEquals(Set.of("src","sink","new"), reloaded.pids());
        assertEquals(1,reloaded.edges());
        assertTrue(graph.encode().contains("\"inputPortNames\":{\"0\":\"value\"}"));
        assertTrue(graph.encode().contains("12.5"));
        assertThrows(ChangePlan.Invalid.class, () -> graph.detach("mid"));
        assertThrows(ChangePlan.Invalid.class, () -> graph.add("new",TYPE,0,0,10,90));
        assertThrows(ChangePlan.Invalid.class, () -> graph.add("invalid",TYPE,2,0,10,90));
        assertThrows(ChangePlan.Invalid.class, () -> graph.add("invalid",TYPE,1,0,Double.NaN,90));
    }

    @Test void rejectBadEndpointsBadCountsDuplicateKeysAndOversizedGraphs() {
        for (String bad : List.of(
                DATA.replace("mid","sink"), DATA.replace("\"receiver\":\"sink\"", "\"receiver\":\"unknown\""),
                DATA.replace("\"emitterPort\":0","\"emitterPort\":1"),
                DATA.replace("\"outputPortCount\":1","\"outputPortCount\":-1"),
                DATA.replace("12.5","1e120"), DATA.replace("\"pid\":","\"pid\":\"extra\",\"pid\":"),
                DATA.replace(EDGE.formatted("src","mid"),EDGE.formatted("src","sink")),
                DATA.replace("src",ChangePlan.GRAPH), " ".repeat(256*1024) + DATA)) {
            assertThrows(ChangePlan.Invalid.class, () -> new WireDocument(bad));
        }
    }

    @Test void typedCommandsRejectCoercionAndUnrecognizedFields() {
        var valid = "{\"action\":\"create\",\"pid\":\"tank\",\"factory\":\"test.unit\"}";
        assertEquals("tank",ComponentLifecycle.parseCommand(valid).pid());
        for (String bad : List.of(valid.replace("\"tank\"","12"), valid.replace("\"tank\"","null"),
                valid.replace("}",",\"inputs\":1.1}"), valid.replace("}",",\"properties\":{}}"),
                valid.replace("}",",\"pid\":\"dup\"}"))) {
            assertThrows(ChangePlan.Invalid.class, () -> ComponentLifecycle.parseCommand(bad));
        }
    }

    @Test void reservedIdsHiddenFactoriesAndSinglesAreNeverLifecycleTargets() {
        for (String invalid : List.of("",".id"," spaced", "hello\n", "too?wild","org.eclipse.kura.identity",
                ComponentResource.USER_STORE,"n".repeat(129))) {
            assertFalse(ComponentLifecycle.newId(invalid));
        }
        assertTrue(ComponentLifecycle.newId("泵站 A-01"));
        for (String reserved : List.of("test.keystore", "org.eclipse.kura.http.server.manager.HttpService",
                "org.eclipse.kura.internal.rest.provider.RestService", "org.eclipse.kura.web.Console",
                "org.eclipse.kura.core.token.jwt.verifier.JwtVerificationService")) {
            assertTrue(FactoryCatalog.restricted(reserved),reserved);
        }
    }
}
