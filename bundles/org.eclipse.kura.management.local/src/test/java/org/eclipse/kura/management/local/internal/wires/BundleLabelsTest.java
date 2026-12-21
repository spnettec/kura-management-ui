// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import static org.eclipse.kura.management.local.internal.wires.WireWorkspace.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.core.configuration.metatype.Tad;
import org.eclipse.kura.core.configuration.metatype.Tocd;
import org.eclipse.kura.core.configuration.metatype.Toption;
import org.eclipse.kura.core.configuration.metatype.Tscalar;
import org.eclipse.kura.management.local.internal.BundleLabels;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BundleLabelsTest {
    @TempDir Path dir;
    private static final Item ASSET = new Item("A", "Alias", "asset", "bench", "D");

    private Tocd resource(String name, String zh, String en) throws Exception {
        var ocd = new Tocd();
        var base = dir.resolve(name).toUri().toURL().getPath().substring(1);
        ocd.setLocalization(base);
        ocd.setLocaleUrls(new URL[] {
            Files.writeString(dir.resolve(name + "_zh.properties"), zh).toUri().toURL(),
            Files.writeString(dir.resolve(name + "_en.properties"), en).toUri().toURL()
        });
        return ocd;
    }

    private static Tad field(String id, String name) {
        var ad = new Tad();
        ad.setId(id);
        ad.setName(name);
        ad.setType(Tscalar.STRING);
        return ad;
    }

    @Test void channelsUseTheOwningBundleWithOverlappingKeysAndPreserveWireValues() throws Exception {
        var base = resource("asset", "state=启用\nhint=资产说明\n", "state=Enabled\nhint=Asset hint\n");
        var driver = resource("driver", "state=地址\nhint=驱动说明\nmode=读取\n",
                "state=Address\nhint=Driver hint\nmode=Read\n");
        var shared = field("Point#+enabled", "Point#%state");
        shared.setDescription("%hint");
        var custom = field("Point#address", "Point#%state");
        custom.setDescription("%hint");
        var choice = new Toption();
        choice.setValue("READ_VALUE");
        choice.setLabel("%mode");
        custom.setOption(choice);
        base.addAD(shared);
        base.addAD(custom);
        base.addAD(field("Point#missing", "Point#%notFound"));
        var component = new ComponentConfigurationImpl("A", base,
                Map.of("driver.pid", "D", "Point#+enabled", "true", "Point#address", "READ_VALUE"));
        var config = mock(ConfigurationService.class);
        when(config.getComponentConfiguration("D")).thenReturn(new ComponentConfigurationImpl("D", driver, Map.of()));
        var view = new View(component,"v1");
        var rows = buildIndex(ASSET,view,"zh",config).page(0,"").channels().get("Point");
        assertEquals(List.of("启用","地址","missing"), rows.stream().map(Field::name).toList());
        assertEquals("资产说明",rows.get(0).description());
        assertEquals("驱动说明",rows.get(1).description());
        assertEquals("Point#address",rows.get(1).id());
        assertEquals(Map.of("READ_VALUE","读取"),rows.get(1).optionLabels());
        assertEquals("READ_VALUE",rows.get(1).value());
        assertEquals(List.of("READ_VALUE"),rows.get(1).options());
        verify(config, times(1)).getComponentConfiguration("D");

        var en = buildIndex(ASSET,view,"en",config).page(0,"").channels().get("Point");
        assertEquals(List.of("Enabled","Address","missing"),en.stream().map(Field::name).toList());
        assertEquals("Read",en.get(1).optionLabels().get("READ_VALUE"));
        assertEquals(rows.get(1).writable(),en.get(1).writable());
        var export = describe(ASSET,view,0,"").channels().get("Point").get(1);
        assertEquals("Point#%state",export.name());
        assertNull(export.description());
        assertNull(export.optionLabels());
    }

    @Test void dynamicProviderCanTranslateButCannotChangeTypesOrExposePasswords() {
        var config = mock(ComponentConfiguration.class);
        var base = mock(OCD.class);
        var localized = mock(OCD.class);
        var raw = field("rate", "Rate");
        raw.setType(Tscalar.INTEGER);
        var hidden = field("credential", "Password");
        hidden.setType(Tscalar.PASSWORD);
        var extra = field("secret","私密");
        extra.setType(Tscalar.PASSWORD);
        when(base.getAD()).thenReturn(List.of(raw,hidden,field("secret","Opaque")));
        when(localized.getAD()).thenReturn(List.of(field("credential","口令"),field("rate","频率"),extra));
        when(config.getDefinition()).thenReturn(base);
        when(config.getLocalizedDefinition("zh")).thenReturn(localized);
        when(config.getConfigurationProperties()).thenReturn(Map.of("rate",42,"credential","PRIVATE","secret","PRIVATE_2"));
        var result = buildIndex(ASSET,new View(config,"v1"),"zh",null).page(0,"");
        assertEquals(1,result.fields().size());
        assertEquals("频率",result.fields().getFirst().name());
        assertEquals(Scalar.INTEGER.name(),result.fields().getFirst().type());
        assertEquals("42",result.fields().getFirst().value());
        assertFalse(result.toString().contains("PRIVATE"));
    }

    @Test void cachePartitionsLanguagesAndFreshDiscardsBoth() throws Exception {
        var cache = new DetailCache(() -> 1L);
        var config = mock(ComponentConfiguration.class);
        var base = mock(OCD.class);
        when(base.getAD()).thenReturn(List.<AD>of(field("k", "key")));
        when(config.getDefinition()).thenReturn(base);
        for (String lang : List.of("zh","en")) {
            var view = mock(OCD.class);
            when(view.getAD()).thenReturn(List.<AD>of(field("k", lang)));
            when(config.getLocalizedDefinition(lang)).thenReturn(view);
        }
        DetailCache.Reader reader = pid -> new View(config,"v1");
        var zh = cache.get(ASSET,reader,false,"zh",null);
        var en = cache.get(ASSET,reader,false,"en",null);
        assertEquals("zh",zh.base().getFirst().name());
        assertEquals("en",en.base().getFirst().name());
        assertEquals("key",cache.get(ASSET,reader,false).base().getFirst().name());
        assertSame(zh,cache.get(ASSET,reader,false,"zh",null));
        assertNotSame(en,cache.get(ASSET,reader,true,"en",null));
        assertNotSame(zh,cache.get(ASSET,reader,false,"zh",null));
        assertFalse(BundleLabels.supported("zh/../en"));
    }
}
