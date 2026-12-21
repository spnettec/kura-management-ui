// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;
import org.eclipse.kura.channel.Channel;
import org.eclipse.kura.channel.ChannelType;
import org.eclipse.kura.channel.ScaleOffsetType;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.type.DataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParityTest {
    @TempDir Path folder;

    @Test void pointIntegersAndArraysDoNotPassThroughAFloatingPointValue() throws Exception {
        assertEquals(Long.MIN_VALUE,PointResource.value(DataType.LONG,"-9223372036854775808").getValue());
        var huge = "90071992547409931234567890";
        assertEquals(new BigInteger(huge),PointResource.value(DataType.BIGINTEGER,huge).getValue());
        assertArrayEquals(new Long[]{-1L,Long.MAX_VALUE},(Long[])PointResource.value(DataType.LONGS,
                "[-1,9223372036854775807]").getValue());
        assertArrayEquals(new String[]{"灯",""},(String[])PointResource.value(DataType.STRINGS,"[\"灯\",\"\"]").getValue());
        assertArrayEquals(new byte[]{0,1,2},(byte[])PointResource.value(DataType.BYTE_ARRAY,"AAEC").getValue());
        assertArrayEquals(new Boolean[]{false,true},(Boolean[])PointResource.value(DataType.BOOLEANS,"[false,true]").getValue());
        assertEquals("",PointResource.value(DataType.STRING,"").getValue());
    }

    @Test void noImplicitCoercionOversizeOrNonfiniteValues() {
        for (String invalid : List.of("NaN","Infinity","1e309","0xff"," 1","1f")) {
            assertThrows(IllegalArgumentException.class, () -> PointResource.value(DataType.DOUBLE,invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> PointResource.value(DataType.BOOLEAN,"yes"));
        assertThrows(IllegalArgumentException.class, () -> PointResource.value(DataType.INTEGER,"4294967295"));
        assertThrows(IllegalArgumentException.class, () -> PointResource.value(DataType.LONG,"1.2"));
        assertThrows(IllegalArgumentException.class, () -> PointResource.value(DataType.BYTE_ARRAY,"not base64"));
        for (String invalid : List.of("not json","[0,1] false","[1,null]","[\"2\"]","[1,]","["+"1,".repeat(1024)+"1]")) {
            assertThrows(Exception.class, () -> PointResource.value(DataType.INTEGERS,invalid));
        }
    }

    @Test void entireBatchMustMatchEnabledWriteChannelsAndTypes() throws Exception {
        var channel = new Channel("setpoint",ChannelType.WRITE,DataType.INTEGER,
                ScaleOffsetType.DEFINED_BY_VALUE_TYPE,1,0,new HashMap<>());
        channel.setEnabled(true);
        var channels = Map.of(channel.getName(),channel);
        var items = WireDocument.parse("{\"0\":{\"channel\":\"setpoint\",\"type\":\"INTEGER\",\"value\":\"42\"}}");
        var rows = PointResource.records(items,channels);
        assertEquals(42,rows.get(0).getValue().getValue());
        assertEquals("UNKNOWN",PointResource.Result.from(rows.get(0)).status());
        channel.setEnabled(false);
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(items,channels));
        channel.setEnabled(true);
        channel.setType(ChannelType.READ);
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(items,channels));
        channel.setType(ChannelType.READ_WRITE);
        channel.setValueType(DataType.LONG);
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(items,channels));
        channel.setValueType(DataType.INTEGER);
        items.add("1",items.get("0").deepCopy());
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(items,channels));
        items.remove("0");
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(items,channels));
        assertThrows(IllegalArgumentException.class, () -> PointResource.records(new JsonObject(),channels));
    }

    private StoreResource.Catalog choices() {
        return new StoreResource.Catalog(Set.of(),Set.of(StoreResource.FILE,StoreResource.TOKEN),
                Set.of("/approved/sdk.so"),folder.toString());
    }

    @Test void acceptOnlyANewKeystoreBelowTheConfiguredDirectory() throws Exception {
        var fields = new JsonObject();
        var target = folder.resolve("gateway.p12");
        fields.addProperty(StoreResource.PATH,target.toString());
        assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.FILE,fields,choices(),true,false));
        fields.addProperty(StoreResource.PASSWORD,"example-only");
        var result = StoreResource.convert(StoreResource.FILE,fields,choices(),true,false);
        assertInstanceOf(Password.class,result.get(StoreResource.PASSWORD));
        assertFalse(StoreResource.settings(StoreResource.FILE,result).toString().contains("example-only"));
        Files.createFile(target);
        for (String name : List.of("gateway.p12","other.crl","../a.p12","arbitrary","first/child.p12")) {
            fields.addProperty(StoreResource.PATH,folder.resolve(name).toString());
            assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.FILE,fields,choices(),true,false));
        }
        fields.addProperty(StoreResource.PATH,folder.resolve("another.ks").toString());
        fields.addProperty(StoreResource.RANDOM,true);
        assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.FILE,fields,choices(),true,false));
        fields.remove(StoreResource.PASSWORD);
        assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.FILE,fields,choices(),false,true));
        assertEquals(true,StoreResource.convert(StoreResource.FILE,fields,choices(),true,false).get(StoreResource.RANDOM));
    }

    @Test void tokenLibrariesAreApprovedLocallyAndPinsAreWriteOnly() {
        var fields = new JsonObject();
        fields.addProperty(StoreResource.PIN,"example-pin");
        fields.addProperty(StoreResource.LIB,"/unknown/module.so");
        assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.TOKEN,fields,choices(),true,false));
        fields.addProperty(StoreResource.LIB,"/approved/sdk.so");
        fields.addProperty("slot","2");
        var result = StoreResource.convert(StoreResource.TOKEN,fields,choices(),true,false);
        assertEquals(2,result.get("slot"));
        assertInstanceOf(Password.class,result.get(StoreResource.PIN));
        assertFalse(StoreResource.settings(StoreResource.TOKEN,result).containsKey(StoreResource.PIN));
        fields.addProperty("attributes","compatibility\nname=other");
        assertThrows(ChangePlan.Invalid.class, () -> StoreResource.convert(StoreResource.TOKEN,fields,choices(),true,false));
    }

    @Test void crlsDoNotExposeAuthenticationDataAndPreviewsCannotBeReused() throws Exception {
        for (String url : List.of("file:///etc/hosts","https://u:pass@localhost/file","https://a.invalid/?token=x","relative")) {
            assertFalse(StoreResource.safeUrl(url));
            assertFalse(StoreResource.settings(StoreResource.FILE,Map.of(StoreResource.URLS,new String[]{url}))
                    .containsKey(StoreResource.URLS));
        }
        assertTrue(StoreResource.safeUrl("https://ca.invalid/a.crl"));
        var provider = new PrivatePreview();
        String first = provider.bind("same");
        assertEquals(first,provider.bind("same"));
        assertNotEquals(first,provider.bind("different"));
        assertNotEquals(first,new PrivatePreview().bind("same"));
    }

    @Test void cloudGuardsIncludeEveryMemberAndProtectRelationships() throws Exception {
        String a = CloudResource.token(Map.of("a","1","b","2"));
        assertEquals(a,CloudResource.token(Map.of("b","2","a","1")));
        assertNotEquals(a,CloudResource.token(Map.of("a","1","b","3")));
        assertNotEquals(CloudResource.token(Map.of("a","bc")),CloudResource.token(Map.of("ab","c")));
        for (String property : List.of("DataService.target","CloudEndpoint.target","cloud.endpoint.service.pid",
                "DataTransportService.target","cloud.connection.factory.pid")) {
            assertTrue(CloudResource.linked(property));
        }
        assertFalse(CloudResource.linked("topic.filter"));
    }
}
