/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class LogArchiveTest {
    @TempDir Path root;

    @Test void configurationDefinesRootsAndNeverFollowsFileOrParentSymlinks() throws Exception {
        Path dir = root.toRealPath().resolve("logs");
        Files.createDirectory(dir);
        var outside = Files.writeString(root.resolve("private"),"not a log");
        var link = Files.createSymbolicLink(dir.resolve("kura.log"),outside);
        var alias = Files.createSymbolicLink(dir.resolveSibling("alias"),dir);
        var props = new Properties();
        assertEquals(Set.of(Path.of("/var/log")),LogFiles.roots(props));
        props.setProperty("kura.log.download.sources"," /, , relative, "+dir+", "+dir);
        var roots = LogFiles.roots(props);
        assertEquals(Set.of(dir),roots);
        assertNull(LogFiles.file(dir+"/../private",roots));
        assertNull(LogFiles.file(outside.toString(),roots));
        assertEquals(link,LogFiles.file(link.toString(),roots));
        assertNull(LogFiles.size(link));
        assertThrows(IOException.class,() -> LogFiles.directory(alias));
        assertThrows(IOException.class,() -> LogPages.file(link,new LogPages.Request(null,null,1)));
    }

    @EnabledOnOs(OS.LINUX) // SecureDirectoryStream is provided by the gateway JDK.
    @Test void rotatedArchiveWhitelistAndDuplicateNamesMatchLegacyZip() throws Exception {
        Path dir = root.toRealPath();
        Path second = Files.createDirectory(dir.resolve("second"));
        Path rolled = Files.createDirectory(dir.resolve("archives"));
        var safe = Files.writeString(dir.resolve("kura.log"),"one");
        Files.writeString(second.resolve("kura.log"),"two");
        Files.createSymbolicLink(second.resolve("other.log"),safe);
        Files.writeString(second.resolve("..\\outside"),"never");
        String name = "kura-audit-26-12-20-01-49-23-1.log.gz";
        Files.writeString(rolled.resolve(name),"three");
        Files.writeString(rolled.resolve("unrelated.log.gz"),"never");
        Files.createSymbolicLink(rolled.resolve("kura-26-12-20-01-49-23-2.log.gz"),safe);
        var archive = new LogArchive();
        var buffer = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(buffer)) {
            archive.collect(dir,false,out);
            archive.collect(second,false,out);
            archive.collect(rolled,true,out);
        }
        var contents = new TreeMap<String,String>();
        try (var stream = new ZipInputStream(new ByteArrayInputStream(buffer.toByteArray()))) {
            for (var entry=stream.getNextEntry(); entry!=null; entry=stream.getNextEntry()) {
                contents.put(entry.getName(),new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        assertEquals(Map.of("kura.log","one","kura_1.log","two",name,"three"),contents);
    }

    @EnabledOnOs(OS.LINUX)
    @Test void archiveLimitStopsBeforeCopyingLargeFiles() throws Exception {
        try (var sparse = new RandomAccessFile(root.resolve("huge").toFile(),"rw");
                var out = new ZipOutputStream(new ByteArrayOutputStream())) {
            sparse.setLength(LogArchive.MAX_BYTES+1);
            assertThrows(LogArchive.TooLarge.class,() -> new LogArchive().collect(root.toRealPath(),false,out));
        }
    }
}
