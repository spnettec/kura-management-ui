package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RemoteIdentityRequestContextTest {
    @org.junit.jupiter.api.io.TempDir Path data;
    Path file() { return data.resolve("management-enrollment-context-v1"); }
    Object metadata() throws Exception { return Files.readAttributes(file(),"unix:dev,ino,uid,gid,mode,nlink,size,lastModifiedTime,ctime"); }
    @Test void missingReadDoesNotCreateAnyFileOrDirectory() throws Exception {
        var before=Files.readAttributes(data,"unix:ino,lastModifiedTime,ctime");
        assertNull(new RemoteIdentityRequestContext(data).read());
        try (var paths=Files.list(data)) { assertEquals(0,paths.count()); }
        assertEquals(before,Files.readAttributes(data,"unix:ino,lastModifiedTime,ctime"));
    }
    @Test void originalContextIsDurableAndNeverRewrittenByReadOrSameContext() throws Exception {
        var context=new RemoteIdentityRequestContext(data);String id=UUID.randomUUID().toString();
        assertEquals(id,context.requireOrCreate(id));var before=metadata();byte[] bytes=Files.readAllBytes(file());
        assertEquals(id,new RemoteIdentityRequestContext(data).read());assertEquals(id,context.require(id));
        assertEquals(id,context.requireOrCreate(id));assertEquals(before,metadata());assertArrayEquals(bytes,Files.readAllBytes(file()));
        assertThrows(java.io.IOException.class,()->context.requireOrCreate(UUID.randomUUID().toString()));
        assertEquals(before,metadata());assertArrayEquals(bytes,Files.readAllBytes(file()));
    }
    @Test void partialOriginalMetadataIsPreservedAndNotReinitialized() throws Exception {
        Files.write(file(),new byte[0]);Files.setPosixFilePermissions(file(),PosixFilePermissions.fromString("rw-------"));
        var before=metadata();var context=new RemoteIdentityRequestContext(data);
        assertThrows(java.io.IOException.class,context::read);
        assertThrows(java.io.IOException.class,()->context.requireOrCreate(UUID.randomUUID().toString()));
        assertEquals(before,metadata());assertEquals(0,Files.size(file()));
    }
    @Test void linkedOrPublicMetadataAndUnreviewedParentAreNeverAdopted() throws Exception {
        var context=new RemoteIdentityRequestContext(data);context.requireOrCreate(UUID.randomUUID().toString());
        Files.setPosixFilePermissions(file(),PosixFilePermissions.fromString("rw-r--r--"));var before=metadata();
        assertThrows(java.io.IOException.class,context::read);assertEquals(before,metadata());
        Files.setPosixFilePermissions(file(),PosixFilePermissions.fromString("rw-------"));
        Files.createLink(data.resolve("alias"),file());assertThrows(java.io.IOException.class,context::read);
        Files.delete(data.resolve("alias"));Files.move(file(),data.resolve("retained"));Files.createSymbolicLink(file(),Path.of("retained"));
        assertThrows(java.io.IOException.class,context::read);assertTrue(Files.isSymbolicLink(file()));
        Files.setPosixFilePermissions(data,PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThrows(java.io.IOException.class,context::read);
    }
    @Test void competingFirstSubmissionsCannotCreateDifferentNamespaces() throws Exception {
        String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();var start=new java.util.concurrent.CountDownLatch(1);
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->{start.await();try{return new RemoteIdentityRequestContext(data).requireOrCreate(a);}catch(Exception uncertain){return null;}});
            var second=pool.submit(()->{start.await();try{return new RemoteIdentityRequestContext(data).requireOrCreate(b);}catch(Exception uncertain){return null;}});
            start.countDown();var results=java.util.Arrays.asList(first.get(),second.get());
            assertEquals(1,results.stream().filter(java.util.Objects::nonNull).count());
            assertTrue(results.contains(new RemoteIdentityRequestContext(data).read()));
        }
    }
}
