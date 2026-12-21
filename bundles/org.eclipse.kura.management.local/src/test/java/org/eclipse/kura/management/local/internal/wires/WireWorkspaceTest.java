// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.wire.graph.WireComponentConfiguration;
import org.eclipse.kura.wire.graph.WireGraphConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WireWorkspaceTest {
    private static WireWorkspace.Item item(String id, String kind, String driver) {
        return new WireWorkspace.Item(id, id, kind, "example", driver);
    }

    @Test void directoryPagesDriversAndTheirAssetsSeparately() {
        var items = new TreeMap<String, WireWorkspace.Item>();
        items.put("D", item("D", "driver", ""));
        items.put("Z", item("Z", "driver", ""));
        for (int i = 0; i < 45; i++) {
            String id = String.format("A%02d", i);
            items.put(id, item(id, "asset", "D"));
        }
        items.put("other", item("other", "asset", "Z"));
        var result = WireWorkspace.directoryPage(items, null, "", 0);
        assertEquals(2, result.get("total"));
        assertEquals(Map.of("D",45,"Z",1), result.get("counts"));
        assertEquals(46, result.get("assets"));
        assertEquals(5, ((List<?>) WireWorkspace.directoryPage(items,"D",null,2).get("items")).size());
        assertEquals(10, WireWorkspace.directoryPage(items,"D","a1",0).get("total"));
        assertEquals(0, WireWorkspace.directoryPage(items,"D","other",0).get("total"));
        assertEquals(46, WireWorkspace.directoryPage(items,"","",0).get("total"));
    }

    private static AD ad(String id, Scalar type) {
        var ad = mock(AD.class);
        when(ad.getId()).thenReturn(id);
        when(ad.getType()).thenReturn(type);
        return ad;
    }

    @Test void detailsArePagedAndNeverExposePasswordOrUnknownProperties() {
        var config = mock(ComponentConfiguration.class);
        var ocd = mock(OCD.class);
        var fields = new java.util.ArrayList<AD>();
        fields.add(ad("password",Scalar.PASSWORD));
        fields.add(ad("name",Scalar.STRING));
        Map<String,Object> values = new HashMap<>();
        values.put("password","sensitive");
        values.put("unknown","sensitive");
        values.put("name","Asset 1");
        IntStream.range(0,45).forEach(i->{
            String key = String.format("P%02d#register", i);
            fields.add(ad(key,Scalar.INTEGER));
            values.put(key,i);
        });
        when(ocd.getAD()).thenReturn(fields);
        when(config.getDefinition()).thenReturn(ocd);
        when(config.getConfigurationProperties()).thenReturn(values);
        var asset = item("asset1","asset","D");
        var result = WireWorkspace.describe(asset, new WireWorkspace.View(config,null),2,"");
        assertEquals(45,result.total());
        assertEquals(1,result.fields().size());
        assertEquals("name",result.fields().get(0).id());
        assertFalse(result.fields().get(0).writable());
        assertEquals(5,result.channels().size());
        assertEquals("44",result.channels().get("P44").get(0).value());
        assertFalse(result.toString().contains("sensitive"));
        assertEquals(10,WireWorkspace.describe(asset,new WireWorkspace.View(config,"v"),0,"p2").total());
    }

    @Test void editsOnlyAllowTypedScalarValues() {
        assertEquals(42,WireWorkspace.convert(ad("station", Scalar.INTEGER),"42"));
        assertThrows(IllegalArgumentException.class,()->WireWorkspace.convert(ad("driver.pid",Scalar.STRING),"D"));
        assertThrows(IllegalArgumentException.class,()->WireWorkspace.convert(ad("secret",Scalar.PASSWORD),"x"));
        assertThrows(IllegalArgumentException.class,()->WireWorkspace.convert(ad("enabled",Scalar.BOOLEAN),"yes"));
        assertThrows(IllegalArgumentException.class,()->WireWorkspace.convert(ad("register",Scalar.INTEGER),"2.1"));
    }

    @Test void topologyContainsGeometryWithoutComponentProperties() {
        String source = """
            {"components":[{"pid":"a","inputPortCount":1,"outputPortCount":2,
              "renderingProperties":{"position":{"x":7,"y":3}},"properties":{"secret":"sensitive"}},
              {"pid":"b"}],"wires":[{"emitter":"a","emitterPort":1,"receiver":"b","receiverPort":0}]}
            """;
        var result = WireWorkspace.topology(source,"v1",Map.of("a",item("a","asset","driver")));
        assertEquals(2,result.nodes().size());
        assertEquals(7,result.nodes().get(0).x());
        assertEquals("missing",result.nodes().get(1).kind());
        assertEquals(1,result.edges().get(0).emitterPort());
        assertFalse(result.toString().contains("sensitive"));
        assertThrows(IllegalArgumentException.class,()->WireWorkspace.topology(
                source.replace("\"pid\":\"b\"","\"pid\":\"a\""),"v1",Map.of()));
    }

    @Test void movementPreservesGraphMembershipWithoutResubmittingAssetProperties() {
        var config=mock(ComponentConfiguration.class);
        when(config.getPid()).thenReturn("A");
        var node=new WireComponentConfiguration(config,Map.of("position.x",2f,"inputPortCount",1,"outputPortCount",1));
        var graph=new WireGraphConfiguration(List.of(node),List.of());
        var change=new WireWorkspace.Layout("v",List.of(new WireWorkspace.Move("A",20,10)),List.of());
        var changed=WireWorkspace.layout(graph,change).getWireComponentConfigurations().get(0);
        assertEquals(2f,node.getProperties().get("position.x"));
        assertEquals(20f,changed.getProperties().get("position.x"));
        assertEquals(1,changed.getProperties().get("inputPortCount"));
        assertEquals("A",changed.getConfiguration().getPid());
        assertNull(changed.getConfiguration().getConfigurationProperties());
        for(var move : List.of(new WireWorkspace.Move("B",2,1),new WireWorkspace.Move("A",Double.NaN,1))) {
            assertThrows(IllegalArgumentException.class,()->WireWorkspace.layout(graph,
                    new WireWorkspace.Layout("v",List.of(move),List.of())));
        }
    }

    @Test void deltaUsesTheGraphServiceWithoutCollectingMemberViews() throws Exception {
        var service = mock(org.eclipse.kura.wire.graph.WireGraphService.class);
        var moves = IntStream.range(0, 1000).mapToObj(i ->
                new WireWorkspace.Placement("asset" + i, 1.0, (double)i)).toList();
        new WireWorkspace.Delta("v", moves, List.of(), List.of()).submit(service);
        verify(service).updateLayoutIfUnchanged(eq("v"), argThat(m -> m.size() == 1000
                && m.get("asset999").y() == 999f), eq(List.of()), eq(List.of()));
        verifyNoMoreInteractions(service);
    }

    @Test void repeatedMovesAndMissingCoordinatesOrPortsAreRejected() {
        var service = mock(org.eclipse.kura.wire.graph.WireGraphService.class);
        var move = new WireWorkspace.Placement("a", 1.0, 2.0);
        for (var delta : List.of(
                new WireWorkspace.Delta("v", List.of(move,move), List.of(), List.of()),
                new WireWorkspace.Delta("v", List.of(new WireWorkspace.Placement("a",null,0.0)), List.of(), List.of()),
                new WireWorkspace.Delta("v", List.of(), List.of(new WireWorkspace.Link("a",0,"b",null)), List.of()))) {
            assertThrows(IllegalArgumentException.class, () -> delta.submit(service));
        }
        verifyNoInteractions(service);
    }
}
