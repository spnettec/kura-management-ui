/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/** Only existing, configured log roots. No file names are accepted over HTTP. */
final class LogFiles {
    static final Path SYSTEM = Path.of("/var/log");

    private LogFiles() {}

    static Set<Path> roots(Properties properties) {
        var result = new LinkedHashSet<Path>();
        for (var part : properties.getProperty("kura.log.download.sources",SYSTEM.toString()).split(",")) {
            if (part.isBlank()) continue;
            Path path = Path.of(part.strip()).normalize();
            if (path.isAbsolute() && path.getParent() != null) result.add(path);
        }
        return result;
    }

    static Path file(Object property, Set<Path> roots) {
        if (!(property instanceof String path) || path.isBlank()) return null;
        Path file = Path.of(path.strip());
        return file.isAbsolute() && file.equals(file.normalize()) && roots.contains(file.getParent()) ? file : null;
    }

    static SecureDirectoryStream<Path> directory(Path path) throws IOException {
        if (!path.isAbsolute() || !path.equals(path.normalize()) || path.getParent() == null) {
            throw new IOException("Invalid log directory");
        }
        var root = Files.newDirectoryStream(path.getRoot());
        if (!(root instanceof SecureDirectoryStream<Path> dir)) {
            root.close();
            throw new IOException("Secure file access unavailable");
        }
        try {
            for (Path segment : path) {
                var child = dir.newDirectoryStream(segment,LinkOption.NOFOLLOW_LINKS);
                dir.close();
                dir = child;
            }
            return dir;
        } catch (IOException | RuntimeException e) {
            dir.close();
            throw e;
        }
    }

    static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory, Path name) throws IOException {
        var attrs = directory.getFileAttributeView(name,BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS)
                .readAttributes();
        if (!attrs.isRegularFile()) throw new IOException("Not a log file");
        return attrs;
    }

    static SeekableByteChannel open(SecureDirectoryStream<Path> directory, Path name) throws IOException {
        attributes(directory,name);
        return directory.newByteChannel(name,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
    }

    static Long size(Path file) {
        if (file == null) return null;
        try (var directory = directory(file.getParent()); var input = open(directory,file.getFileName())) {
            return input.size();
        } catch (IOException e) { return null; }
    }
}
