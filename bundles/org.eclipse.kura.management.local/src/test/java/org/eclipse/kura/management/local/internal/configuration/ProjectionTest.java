/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.junit.jupiter.api.Test;

class ProjectionTest {
    static AD field(String id, Scalar type) {
        AD ad = mock(AD.class);
        when(ad.getId()).thenReturn(id);
        when(ad.getType()).thenReturn(type);
        return ad;
    }
    static ComponentConfiguration component(String pid, Map<String,Object> values, AD... fields) {
        OCD type = mock(OCD.class);
        when(type.getId()).thenReturn("example.config");
        when(type.getAD()).thenReturn(List.of(fields));
        var part = mock(ComponentConfiguration.class);
        when(part.getPid()).thenReturn(pid);
        when(part.getConfigurationProperties()).thenReturn(values);
        when(part.getDefinition()).thenReturn(type);
        when(part.getLocalizedDefinition("zh")).thenReturn(type);
        return part;
    }
    @Test void denyWildcardsReservedStoresAndNetworkAliases() {
        for (String value : List.of(" ", "safe,", "safe.*", "safe,unsafe?", "one,one", ComponentResource.USER_STORE)) {
            assertTrue(ComponentResource.reviewed(value).isEmpty());
        }
        assertEquals(Set.of("one","two"), ComponentResource.reviewed("one, two"));
        for (String name : List.of("org.eclipse.kura.net.admin", "kura.NetworkService", "test.Firewall",
                "test.management.bridge", "kura.identity", "org.eclipse.kura.wire.graph.WireGraphService")) {
            assertFalse(ComponentResource.ordinary(component(name,Map.of())));
            assertFalse(ComponentResource.ordinary(component("ordinary", Map.of("service.factoryPid", name))));
        }
        assertTrue(ComponentResource.ordinary(component("PLC-001", Map.of("service.factoryPid", "bench.Sim"))));
    }

    @Test void exposeOnlyTheMatchingInstancePidAsReadOnlyWhenMetatypeIsMissing() throws Exception {
        var key = ConfigurationService.KURA_SERVICE_PID;
        var current = component("line-A", Map.of(key, "line-A", "service.pid", "internal.123"));
        var field = ConfigurationView.read(current, "zh", 0, key).getAsJsonArray("properties").get(0).getAsJsonObject();
        assertEquals("line-A", field.get("value").getAsString());
        assertEquals("STRING", field.get("type").getAsString());
        assertFalse(field.get("editable").getAsBoolean());
        assertFalse(field.get("redacted").getAsBoolean());
        assertFalse(ConfigurationView.read(current, "zh", 0, null).toString().contains("internal.123"));
        var mismatch = component("line-A", Map.of(key, "other.instance"));
        assertFalse(ConfigurationView.read(mismatch, "en", 0, key).toString().contains("other.instance"));
    }

    @Test void aFileOrOverviewNeverContainsPasswordObjectsOrUnclassifiedValues() throws Exception {
        var component = component("ordinary", Map.of("login", "do-not-return", "token", "do-not-return",
            "pw", new Password("do-not-return".toCharArray()), "hidden", "mystery", "station", 27),
            field("login",Scalar.PASSWORD), field("token",Scalar.STRING), field("pw",Scalar.STRING), field("station",Scalar.INTEGER));
        var json = ConfigurationView.read(component,"zh",0,null).toString();
        assertFalse(json.contains("do-not-return"));
        assertFalse(json.contains("mystery"));
        var parts = SnapshotFiles.projection(List.of(component,component(ComponentResource.USER_STORE,Map.of())),null);
        assertEquals(1, parts.size());
        assertEquals(27, parts.getFirst().getConfigurationProperties().get("station"));
        assertFalse(parts.getFirst().getConfigurationProperties().toString().contains("do-not-return"));
        assertThrows(IllegalArgumentException.class, () -> SnapshotFiles.projection(List.of(component,component), null));
    }

    @Test void aLargeFieldAndItsNeighbourAreNeverReturnedTogether() throws Exception {
        String value = "x".repeat(5000);
        var c = component("driver", Map.of("script",value,"other","second"),
            field("script",Scalar.STRING),field("other",Scalar.STRING));
        var preview = ConfigurationView.read(c,"zh",0,null);
        assertFalse(preview.toString().contains(value));
        assertTrue(preview.toString().contains("\"deferred\":true"));
        var selected = ConfigurationView.read(c,"zh",0,"script");
        assertEquals(1,selected.getAsJsonArray("properties").size());
        assertFalse(selected.toString().contains("second"));
        assertTrue(selected.toString().contains(value));
        var huge = component("pid",Map.of("script","汉".repeat(200000)),field("script",Scalar.STRING));
        assertThrows(ConfigurationView.Rejected.class, () -> ConfigurationView.read(huge,"zh",0,"script"));
    }

    @Test void largeAssetsPageAndStrictPatchesDoNotTruncateSilently() throws Exception {
        Map<String,Object> values = new java.util.HashMap<>();
        for (int i=0; i<4408; i++) values.put("channel"+i, "data");
        var c = component("asset",values);
        assertEquals(128, ConfigurationView.read(c,"zh",0,null).getAsJsonArray("properties").size());
        assertEquals(56, ConfigurationView.read(c,"zh",34,null).getAsJsonArray("properties").size());
        assertThrows(ConfigurationView.Rejected.class, () -> ConfigurationView.read(c,"zh",35,null));
        String prefix = "{\"pid\":\"n\",\"locale\":\"zh\",\"expectedRevision\":\"" + "1".repeat(64) + "\",\"properties\":{";
        var update = ComponentResource.Update.parse(prefix + "\"station\":\"3\"}}");
        assertFalse(update.toString().contains("station"));
        for (String bad : List.of("","\"station\":1","\"station\":null","\"station\":\"1\",\"station\":\"2\"",
            "\"x\":{\"inner\":1}", "\"x\":\""+"汉".repeat(6000)+"\"")) {
            assertThrows(Exception.class, () -> ComponentResource.Update.parse(prefix + bad + "}}"));
        }
        var numeric = component("n",Map.of("station",1,"name","keep"),field("station",Scalar.INTEGER));
        var read = new ConfigurationRevisionService.Read(numeric,"1".repeat(64));
        assertEquals(Map.of("station",3), ConfigurationPatch.convert(read, update.properties(),"zh"));
        update.properties().addProperty("service.pid","not-editable");
        assertThrows(ConfigurationRevisionService.Rejected.class, () -> ConfigurationPatch.convert(read,update.properties(),"zh"));
    }

    @Test void historicalDetailUsesOnlyMatchingSchemaAndNeverBorrowsALiveValue() throws Exception {
        var resource = new SnapshotResource();
        resource.configuration = mock(ConfigurationService.class);
        var saved = new SnapshotFiles.Part("one",Map.of("station",1,"service.factoryPid","f"),null);
        var before = component("one",Map.of("station",2,"service.factoryPid","f"),field("station",Scalar.INTEGER));
        var other = component("one",Map.of("station",2,"service.factoryPid","other"),field("station",Scalar.INTEGER));
        when(resource.configuration.getComponentConfiguration("one")).thenReturn(before, other);
        var merged = resource.withMetadata(saved);
        assertNotNull(merged.getDefinition());
        assertEquals(1,merged.getConfigurationProperties().get("station"));
        assertSame(saved,resource.withMetadata(saved));
    }
}
