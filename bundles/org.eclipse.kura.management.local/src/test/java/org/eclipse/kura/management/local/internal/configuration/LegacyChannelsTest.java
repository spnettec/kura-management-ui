/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;
import static org.eclipse.kura.management.local.internal.configuration.ProjectionTest.field;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.kura.configuration.metatype.Scalar;
import org.junit.jupiter.api.Test;

class LegacyChannelsTest {
    private static final String HEADER = "name,desc,register\r\n";
    private static final String PID = "Asset-001-01";

    private LegacyChannels schema() {
        var name = field("+name", Scalar.STRING);
        var address = field("register", Scalar.INTEGER);
        when(name.isRequired()).thenReturn(true);
        when(address.isRequired()).thenReturn(true);
        return new LegacyChannels(List.of(name, field("+desc", Scalar.STRING)), List.of(address));
    }

    private Map<String,Object> channels(int count) {
        var props = new HashMap<String,Object>();
        for (int i=1; i<=count; i++) {
            props.put("Point" + i + "#+name", "Channel-1");
            props.put("Point" + i + "#register", i);
        }
        props.put("driver.pid", "PLC-001");
        return props;
    }

    private ChangePlan review(Map<String,Object> props, String csv, boolean replace) throws Exception {
        var plan = new ChangePlan(null, 7L);
        schema().plan(plan, PID, props, csv.getBytes(StandardCharsets.UTF_8), false, replace);
        return plan;
    }

    @Test void oldDuplicateLabelsRoundTripThroughUniqueStorageKeys() throws Exception {
        var original = channels(400);
        var old = new StringBuilder(HEADER);
        for (int i=400; i>=1; i--) old.append("Channel-1,,").append(i).append("\r\n");
        var plan = review(original, old.toString(), true);
        assertEquals(400,plan.summary.get("matchedChannels"));
        assertTrue(plan.changes.isEmpty());
        String modern = new String(schema().export(original), StandardCharsets.UTF_8);
        assertTrue(modern.startsWith(HEADER));
        assertFalse(modern.contains("Channel-1"));
        assertEquals(401,modern.lines().distinct().count());
        assertTrue(review(original,modern,true).changes.isEmpty());
    }

    @Test void aLabelEqualToOneOfTheKeysStillUsesTheAddressWhenRepeated() throws Exception {
        var props = channels(2);
        props.put("Point1#+name", "Point2");
        props.put("Point2#+name", "Point2");
        assertTrue(review(props, HEADER + "Point2,,1\nPoint2,,2\n", true).changes.isEmpty());
        props.put("Point1#register",2);
        var invalid = assertThrows(ChangePlan.Invalid.class, () -> review(props, HEADER + "Point2,,2\nPoint2,,2",true));
        assertEquals("CSV_AMBIGUOUS", invalid.code);
    }

    @Test void partialFileMergesUnlessReplacementIsExplicit() throws Exception {
        var original = channels(2);
        String csv = "\ufeff" + HEADER + "Point1,\"流量, \"\"A\"\"\r\nline\",1\r\nPoint3,,3";
        var merged = review(original,csv,false);
        assertEquals(3,merged.summary.get("channels"));
        assertEquals(1,merged.summary.get("editedChannels"));
        assertEquals(1,merged.summary.get("addedChannels"));
        assertEquals(0,merged.summary.get("removedChannels"));
        assertEquals(Map.of("Point1#+desc","流量, \"A\"\r\nline","Point3#+name","Point3","Point3#register",3),
                merged.updates.getFirst().getConfigurationProperties());
        assertTrue(merged.removed.isEmpty());
        var replaced = review(original,csv,true);
        assertEquals(1,replaced.summary.get("removedChannels"));
        assertEquals(Map.of("Point1","update","Point2","delete","Point3","create"),replaced.summary.get("channelChanges"));
        assertEquals(Map.of(PID,Set.of("Point2#+name","Point2#register")),replaced.removed);
        assertEquals("PLC-001",original.get("driver.pid"));
    }

    @Test void blankOptionalStringsAreDistinctFromAbsentValues() throws Exception {
        var props = channels(1);
        props.put("Point1#+desc","old");
        var csv = HEADER + "Point1,,1";
        assertEquals(Set.of("Point1#+desc"), review(props,csv,false).removed.get(PID));
        var plan = new ChangePlan(null,0);
        schema().plan(plan, PID, props, csv.getBytes(StandardCharsets.UTF_8),true,false);
        assertEquals("",plan.updates.getFirst().getConfigurationProperties().get("Point1#+desc"));
        assertTrue(plan.removed.isEmpty());
    }

    @Test void rejectAmbiguityUnsupportedColumnsInvalidEscapingAndUnsafeExports() {
        for (String csv : List.of(HEADER, "name,wrong,register\nn,,1", "name,name,register\nn,n,1",
                HEADER+"n,unterminated\",1", HEADER+"n,\"bad,1", HEADER+"n,extra,1,2", HEADER+"n,wrong,",
                HEADER+"n,,1\nn,,2", HEADER+"Channel-1,,3", HEADER+"a,,1\0")) {
            assertThrows(ChangePlan.Invalid.class, () -> review(channels(2),csv,true),csv);
        }
        var props = channels(1);
        props.put("Point1#+desc"," =SUM(A1)");
        assertEquals("UNSAFE_SPREADSHEET",assertThrows(ChangePlan.Invalid.class, () -> schema().export(props)).code);
        assertThrows(java.nio.charset.CharacterCodingException.class, () ->
                schema().plan(new ChangePlan(null,0),PID,props,new byte[]{-128},false,false));
    }
}
