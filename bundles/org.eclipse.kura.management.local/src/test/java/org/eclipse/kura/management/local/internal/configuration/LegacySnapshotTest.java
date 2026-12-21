/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class LegacySnapshotTest {
    private static final String XML = """
            <esf:configurations xmlns:esf="http://eurotech.com/esf/2.0">
              <esf:configuration pid="A"><esf:properties>
                <esf:property name="device" type="Integer" array="false"><esf:value>42</esf:value></esf:property>
                <esf:property name="line" type="String"><esf:value><![CDATA[架 #4 <A> & B]]></esf:value></esf:property>
                <esf:property name="channels" type="Long" array="true" container="PRIMITIVE_ARRAY">
                  <esf:value>1</esf:value><esf:value>4294967298</esf:value>
                </esf:property>
                <esf:property name="secret" type="Password" encrypted="true"><esf:value>discard</esf:value></esf:property>
              </esf:properties></esf:configuration>
            </esf:configurations>
            """;
    private static final String JSON = """
            {"configs":[{"pid":"A","properties":{
              "device":{"value":42,"type":"INTEGER"},
              "line":{"type":"STRING","value":"架 #4 <A> & B"},
              "channels":{"type":"LONG","value":[1,4294967298]},
              "secret":{"type":"PASSWORD","value":"discard"}}}]}
            """;

    private static LegacySnapshot parse(String text, String format) throws Exception {
        return LegacySnapshot.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), format);
    }

    @Test void preserveNativeTypesAndIgnoreProtectedValues() throws Exception {
        var xml = parse(XML, "xml");
        var json = parse(JSON, "json");
        for (var archive : List.of(xml,json)) {
            assertEquals(1,archive.protectedFields);
            var fields = archive.entries.get("A");
            assertEquals(42,fields.get("device"));
            assertEquals("架 #4 <A> & B",fields.get("line"));
            assertNull(fields.get("secret"));
            assertFalse(fields.toString().contains("discard"));
        }
        assertArrayEquals(new long[]{1,4294967298L},(long[])xml.entries.get("A").get("channels"));
        assertArrayEquals(new Long[]{1L,4294967298L},(Long[])json.entries.get("A").get("channels"));
    }

    @Test void rejectTextThatCannotSurviveAnXmlCheckpoint() {
        for (String prohibited : List.of("\0", "\u0001", "\ud800", "\udfff", "\uffff")) {
            assertFalse(LegacySnapshot.encodable(prohibited));
        }
        assertTrue(LegacySnapshot.encodable("\n\t\r☀️ 测试 𠀀"));
        assertThrows(Exception.class, () -> parse(JSON.replace("架", "\\u0000"), "json"));
        assertThrows(Exception.class, () -> parse(JSON.replace("\"STRING\"", "[\"STRING\"]"), "json"));
    }

    @Test void duplicateNamesTruncatedFilesAndMalformedContainersDoNotApply() {
        for (String invalid : List.of(
                JSON.repeat(2), JSON.replace("line", "device"), JSON.replace("42","\"42\""),
                JSON.replace("42","42,\"type\":\"INTEGER\""), JSON.replace("42","2147483648"),
                JSON.replace("\"pid\":","\"pid\":\"B\",\"pid\":"), JSON.replace("4294967298","null"),
                "{\"configs\":[{\"pid\":\"A\",\"properties\":{}},{\"pid\":\"A\",\"properties\":{}}]}",
                "{\"configs\":[]}", JSON.substring(0,JSON.length()-3))) {
            assertThrows(Exception.class, () -> parse(invalid, "json"));
        }
        for (String invalid : List.of(
                XML.repeat(2), XML.replace("line","device"), XML.replace("type=\"Long\"","type=\"Unknown\""),
                XML.replace("PRIMITIVE_ARRAY","BAD"), XML.replace("esf/2.0","esf/1.0"),
                XML.replace("</esf:properties>",""), XML.replace("false","neither"),
                "<!DOCTYPE configurations [<!ENTITY test 'shadow'>]>" + XML,
                "<!DOCTYPE configurations SYSTEM 'urn:should-not-resolve'>" + XML)) {
            assertThrows(Exception.class, () -> parse(invalid,"xml"));
        }
    }

    @Test void selectionsRejectAccidentalExpansions() throws Exception {
        var components = new ComponentLifecycle();
        components.configuration = org.mockito.Mockito.mock(org.eclipse.kura.configuration.ConfigurationService.class);
        components.runtime = org.mockito.Mockito.mock(org.osgi.service.component.runtime.ServiceComponentRuntime.class);
        components.context = org.mockito.Mockito.mock(org.osgi.framework.BundleContext.class);
        var archive = parse(JSON, "json");
        for (String invalid : List.of("", "00", "2", "0", "101")) {
            var error = assertThrows(ChangePlan.Invalid.class, () ->
                    new SnapshotPlan(components).prepare(new ChangePlan(null, 0),archive,false,invalid));
            assertEquals("INVALID_SELECTION",error.code);
        }
        var plan = new ChangePlan(null,0);
        new SnapshotPlan(components).prepare(plan,archive,false,"1");
        assertEquals(List.of("A"),plan.excluded);
        assertEquals(1,plan.summary.get("protectedFields"));
        assertTrue(plan.changes.isEmpty());
        assertEquals(Map.of(),plan.guards);
    }
}
