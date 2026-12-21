/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Optional;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.core.configuration.snapshot.SnapshotQuery;
import org.junit.jupiter.api.Test;

class SnapshotReaderTest {
    private interface Indexed extends ConfigurationService, SnapshotQuery { }

    @Test
    void theSameServiceCanSupplyAProjectionWithoutConstructingEveryMember() throws Exception {
        var source = mock(Indexed.class);
        var pair = new ProjectedSnapshots();
        pair.query = source;
        var resource = new SnapshotResource();
        resource.configuration = source;
        resource.projection = pair;
        var stored = mock(ComponentConfiguration.class);
        when(source.getSnapshotPids(5)).thenReturn(List.of("disabled", "test"));
        when(source.getSnapshotComponent(5, "test")).thenReturn(Optional.of(stored));
        assertEquals(List.of("disabled", "test"), resource.directory(5));
        assertSame(stored, resource.member(5, "test").orElseThrow());
        assertTrue(resource.member(5, "absent").isEmpty());
        verify(source, never()).getSnapshot(anyLong());
        verifyNoInteractions(stored);
    }

    @Test
    void noCrossProviderReadsAndNoRetryIfTheSelectedProviderFails() throws Exception {
        var old = mock(ConfigurationService.class);
        var current = mock(Indexed.class);
        var projected = new ProjectedSnapshots();
        projected.query = current;
        var resource = new SnapshotResource();
        resource.configuration = old;
        var stored = mock(ComponentConfiguration.class);
        when(stored.getPid()).thenReturn("disabled");
        when(old.getSnapshot(1)).thenReturn(List.of(stored));
        assertEquals(List.of("disabled"), resource.directory(1));
        resource.projection = projected;
        assertSame(stored, resource.member(1, "disabled").orElseThrow());
        assertTrue(resource.member(1, "absent").isEmpty());
        verifyNoInteractions(current);
        resource.configuration = current;
        when(current.getSnapshotPids(1)).thenThrow(mock(KuraException.class));
        assertThrows(KuraException.class, () -> resource.directory(1));
        verify(current, never()).getSnapshot(anyLong());
        resource.projection = null;
        when(current.getSnapshot(1)).thenReturn(List.of(stored));
        assertEquals(List.of("disabled"), resource.directory(1));
    }
}
