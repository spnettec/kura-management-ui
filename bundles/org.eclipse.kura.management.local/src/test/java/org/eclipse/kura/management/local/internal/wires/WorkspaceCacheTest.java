// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import static org.eclipse.kura.management.local.internal.wires.WireWorkspace.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.junit.jupiter.api.Test;
import org.osgi.framework.ServiceReference;

class WorkspaceCacheTest {
    private static ServiceReference<Object> ref(String pid, String kind) {
        @SuppressWarnings("unchecked")
        ServiceReference<Object> r = mock(ServiceReference.class);
        when(r.getProperty("kura.service.pid")).thenReturn(pid);
        when(r.getProperty("objectClass")).thenReturn(new String[] {kind});
        return r;
    }

    @Test void serviceEventsTrackNewDriverPidRenameAndDuplicateFallback() {
        var changes = new AtomicInteger();
        var d = new ServiceDirectory(changes::incrementAndGet);
        var wire = ref("A","org.eclipse.kura.wire.WireComponent");
        var asset = ref("A",ASSET);
        var driver = ref("P",DRIVER);
        when(asset.getProperty("driver.pid")).thenReturn("P");
        d.addingService(wire);
        d.addingService(driver);
        d.addingService(asset);
        var before = d.snapshot();
        assertSame(before, d.snapshot());
        assertEquals(1, before.page("P", "", 0).get("total"));
        assertEquals("asset",before.items.get("A").kind());
        when(asset.getProperty("kura.service.pid")).thenReturn("B");
        when(asset.getProperty("driver.pid")).thenReturn("Q");
        d.modifiedService(asset, asset);
        assertEquals(0, d.snapshot().page("P","",0).get("total"));
        assertEquals("wire", d.snapshot().items.get("A").kind());
        assertEquals("asset", before.items.get("A").kind());
        assertEquals(1, d.snapshot().page("Q","",0).get("total"));
        d.removedService(asset, asset);
        assertFalse(d.snapshot().items.containsKey("B"));
        assertEquals(5,changes.get());
    }

    private static Item item(String pid) { return new Item(pid,pid,"asset","bench","PLC"); }
    private static View view(String rev) {
        var config = mock(ComponentConfiguration.class);
        when(config.getConfigurationProperties()).thenReturn(Map.of());
        return new View(config,rev);
    }

    @Test void reusesConfirmedIndexAcrossPagesButRechecksAfterExpiryOrRefresh() throws Exception {
        AtomicLong time = new AtomicLong();
        var cache = new DetailCache(time::get);
        var a = item("A");
        var first = cache.get(a, p -> view("1"),false);
        assertSame(first,cache.get(a,p -> fail("Unexpected reread"),false));
        time.set(4_000_000_000L);
        assertSame(first,cache.get(a,p -> view("1"),false));
        time.set(8_000_000_000L);
        assertEquals("2",cache.get(a,p -> view("2"),false).revision());
        assertEquals("3",cache.get(a,p -> view("3"),true).revision());
        cache.clear();
        assertNull(cache.get(a,p -> view(null),false).revision());
        assertEquals("4",cache.get(a,p -> view("4"),false).revision());
    }

    @Test void invalidationDuringReadCannotRepopulateTheCache() throws Exception {
        var cache = new DetailCache(System::nanoTime);
        cache.get(item("A"),p -> { cache.clear(); return view("old"); },false);
        assertEquals("new",cache.get(item("A"),p -> view("new"),false).revision());
    }

    @Test void capacityEvictsOldEntries() throws Exception {
        var cache = new DetailCache(() -> 0L);
        for(int i=0;i<=32;i++) cache.get(item(""+i), p -> view("1"),false);
        assertEquals("2",cache.get(item("0"),p -> view("2"),false).revision());
    }
}
