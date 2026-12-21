/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Stage a bounded ZIP before sending any bytes. The journal client uses Kura's existing privileged helper. */
final class LogArchive {
    static final Pattern ROLLED = Pattern.compile("kura-(?:audit-)?(?:[0-9]{2}-){6}[0-9]+\\.log\\.gz");
    static final long MAX_BYTES = 256L * 1024 * 1024;
    static final int MAX_FILES = 2048;
    private static final String CLIENT = "/opt/eclipse/kura/bin/kura_journal_export.py";
    private final Set<String> names = new HashSet<>();
    private long remaining = MAX_BYTES;
    private int skipped;
    private final byte[] buffer = new byte[32 * 1024];

    record Download(InputStream input, long length, boolean kura, boolean system, int skipped) {}
    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    Download build(Properties properties) throws IOException, InterruptedException {
        Path temp = Files.createTempDirectory("kura-console-logs-");
        Path kura = temp.resolve("kura_journal.log");
        Path system = temp.resolve("system_journal.log");
        Path zip = temp.resolve("Kura_Logs.zip");
        try {
            String fields = properties.getProperty("kura.log.download.journal.fields",
                    "SYSLOG_IDENTIFIER,PRIORITY,MESSAGE,STACKTRACE");
            boolean hasKura = journal("kura", fields, kura);
            boolean hasSystem = journal("system", fields, system);
            try (var out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(zip,
                    StandardOpenOption.CREATE_NEW)))) {
                out.setLevel(1);
                try (var stage = LogFiles.directory(temp)) {
                    if (hasKura) hasKura = include(stage,kura.getFileName(),out);
                    if (hasSystem) hasSystem = include(stage,system.getFileName(),out);
                }
                var roots = LogFiles.roots(properties);
                for (Path root : roots) collect(root,false,out);
                if (roots.contains(LogFiles.SYSTEM)) collect(LogFiles.SYSTEM.resolve("kura/archives"),true,out);
            }
            if (names.isEmpty()) throw new IOException("No logs available");
            long size = Files.size(zip);
            // Linux unlinks the completed archive on open. No cleanup depends on successful network delivery.
            return new Download(Files.newInputStream(zip,StandardOpenOption.READ,StandardOpenOption.DELETE_ON_CLOSE),
                    size,hasKura,hasSystem,skipped);
        } finally {
            for (var item : new Path[]{zip, kura, system, temp}) {
                try { Files.deleteIfExists(item); } catch (IOException ignored) { /* Best effort after unlink. */ }
            }
        }
    }

    private static boolean journal(String scope, String fields, Path file) throws InterruptedException {
        ProcessBuilder export = new ProcessBuilder("/usr/bin/python3","-I","-B",CLIENT,"client",scope,fields);
        export.environment().clear();
        export.redirectOutput(file.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = null;
        try {
            process = export.start();
            return process.waitFor(50,TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    void collect(Path root, boolean archives, ZipOutputStream out) throws IOException {
        SecureDirectoryStream<Path> directory;
        try { directory = LogFiles.directory(root); }
        catch (NoSuchFileException e) { if (!archives) skipped++; return; }
        catch (IOException e) { skipped++; return; }
        try (directory) {
            for (Path entry : directory) {
                var name = entry.getFileName();
                if (archives && !ROLLED.matcher(name.toString()).matches()) continue;
                if (name.toString().matches(".*[\\\\/:\\p{Cntrl}].*") || name.toString().isBlank()) continue;
                var attributes = directory.getFileAttributeView(name,java.nio.file.attribute.BasicFileAttributeView.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
                try { if (!attributes.readAttributes().isRegularFile()) continue; }
                catch (IOException e) { skipped++; continue; }
                if (!include(directory,name,out)) skipped++;
            }
        }
    }

    // The channel size is a ceiling: never chase a continuously growing file.
    private boolean include(SecureDirectoryStream<Path> directory, Path name, ZipOutputStream out) throws IOException {
        if (names.size() >= MAX_FILES) throw new TooLarge();
        java.nio.channels.SeekableByteChannel channel;
        try { channel = LogFiles.open(directory,name); } catch (IOException e) { return false; }
        try (var input = Channels.newInputStream(channel)) {
            long size = channel.size();
            if (size > remaining) throw new TooLarge();
            out.putNextEntry(new ZipEntry(unique(name.toString())));
            while (size > 0) {
                int count = input.read(buffer,0,(int)Math.min(size,buffer.length));
                if (count < 0) { skipped++; break; }
                out.write(buffer,0,count);
                size -= count;
                remaining -= count;
            }
            out.closeEntry();
        }
        return true;
    }

    private String unique(String name) {
        if (names.add(name)) return name;
        int dot = name.lastIndexOf('.');
        if (dot < 1) dot = name.length();
        for (int index = 1; ; index++) {
            String next = name.substring(0,dot) + "_" + index + name.substring(dot);
            if (names.add(next)) return next;
        }
    }
}
