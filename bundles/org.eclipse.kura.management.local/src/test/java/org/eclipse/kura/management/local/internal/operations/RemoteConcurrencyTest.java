// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import org.eclipse.kura.management.local.remote.RemoteIdentityRequestContext;
import org.eclipse.kura.management.local.remote.RemoteIdentityStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteConcurrencyTest {
    @TempDir Path folder;

    // Each GWT RPC or REST request has its own store. Synchronizing on one store is insufficient.
    private void simultaneous(IntFunction<java.util.concurrent.Callable<Void>> tasks) throws Exception {
        int readers = 6;
        var barrier = new CyclicBarrier(readers);
        var pool = Executors.newFixedThreadPool(readers);
        var futures = new ArrayList<Future<Void>>();
        try {
            for (int i = 0; i < readers; i++) {
                var task = tasks.apply(i);
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test void listAndPrepareUseOneCriticalSectionAcrossRequestInstances() throws Exception {
        Path root = folder.resolve("management-enrollment");
        String id = UUID.randomUUID().toString();
        var first = new RemoteIdentityStore(root).prepare(id, "gateway-one");
        simultaneous(index -> () -> {
            var store = new RemoteIdentityStore(index % 2 == 0 ? root : root.resolve("."));
            for (int round = 0; round < 3; round++) {
                var rows = store.list();
                assertEquals(1, rows.size());
                assertEquals(first.getCsrPem(), rows.get(0).getCsrPem());
                if (index % 2 == 0) {
                    assertEquals(first.getPublicKeySha256(), store.prepare(id, "gateway-one").getPublicKeySha256());
                }
            }
            return null;
        });
        assertEquals(1, new RemoteIdentityStore(root).list().size());
    }

    @Test void firstContextIsPublishedBeforeAnotherRequestCanReadIt() throws Exception {
        Path data = Files.createTempDirectory(folder, "data");
        String id = UUID.randomUUID().toString();
        simultaneous(index -> () -> {
            var context = new RemoteIdentityRequestContext(data);
            assertEquals(id, context.requireOrCreate(id));
            assertEquals(id, context.read());
            return null;
        });
        var context = new RemoteIdentityRequestContext(data);
        assertThrows(IOException.class, () -> context.requireOrCreate(UUID.randomUUID().toString()));
        assertEquals(id, context.read());
    }

    @Test void heldFileLockStillPreventsKeyCreation() throws Exception {
        Path root = folder.resolve("management-enrollment");
        var store = new RemoteIdentityStore(root);
        store.prepare(UUID.randomUUID().toString(), "gateway-one");
        String next = UUID.randomUUID().toString();
        try (var channel = FileChannel.open(root.resolve(".enrollment.lock"), StandardOpenOption.WRITE);
                var held = channel.lock()) {
            assertThrows(OverlappingFileLockException.class, () -> new RemoteIdentityStore(root).prepare(next, "other"));
            assertTrue(held.isValid());
            assertFalse(Files.exists(root.resolve(next)));
        }
        assertEquals(1, store.list().size());
    }
}
