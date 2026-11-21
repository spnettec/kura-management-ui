/*******************************************************************************
 * Copyright (c) 2019, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.web.server.servlet;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.KuraRemoteServiceServlet;
import org.eclipse.kura.web.server.RequiredPermissions.Mode;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LogServlet extends AuditServlet {

    private static final long serialVersionUID = 3969980124054250070L;

    private static Logger logger = LoggerFactory.getLogger(LogServlet.class);
    private static final String KURA_JOURNAL_LOG_FILE = "kura_journal.log";
    private static final String SYSTEM_JOURNAL_LOG_FILE = "system_journal.log";
    private static final Path SYSTEM_LOG_DIRECTORY = Paths.get("/var/log");
    private static final Pattern ROLLED_LOG = Pattern.compile("kura-(?:audit-)?(?:[0-9]{2}-){6}[0-9]+\\.log\\.gz");
    private static final String JOURNAL_EXPORT = "/opt/eclipse/kura/bin/kura_journal_export.py";

    public LogServlet() {
        super("UI Log Download", "Download device logs");
    }

    @Override
    protected void doGet(HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse)
            throws ServletException, IOException {
        KuraRemoteServiceServlet.requirePermissions(httpServletRequest, Mode.ALL,
                new String[] { KuraPermission.DEVICE });

        // BEGIN XSRF - Servlet dependent code
        try {
            GwtXSRFToken token = new GwtXSRFToken(httpServletRequest.getParameter("xsrfToken"));
            KuraRemoteServiceServlet.checkXSRFToken(httpServletRequest, token);
        } catch (Exception e) {
            throw new ServletException("Security error: please retry this operation correctly.", e);
        }
        // END XSRF security check

        SystemService ss = null;
        ServiceLocator locator = ServiceLocator.getInstance();
        try {
            ss = locator.getService(SystemService.class);
        } catch (GwtKuraException e1) {
            logger.warn("Unable to get service");
            return;
        }

        List<String> paths = new ArrayList<>();

        String logSourcesVal = ss.getProperties().getProperty("kura.log.download.sources", "/var/log");
        if (logSourcesVal != null && !logSourcesVal.trim().isEmpty()) {
            String[] logSources = logSourcesVal.split(",");
            paths.addAll(Arrays.asList(logSources));
        }

        List<File> fileList = new ArrayList<>();
        paths.stream().forEach(path -> {
            try (Stream<Path> kuraLogDirStream = Files.list(Paths.get(path));) {
                fileList.addAll(kuraLogDirStream.filter(filePath -> filePath.toFile().isFile()).map(Path::toFile)
                        .collect(Collectors.toList()));
            } catch (IOException e) {
                logger.warn("Unable to fetch log files for {}", path);
            }
        });

        String outputFields = ss.getProperties().getProperty("kura.log.download.journal.fields",
                "SYSLOG_IDENTIFIER,PRIORITY,MESSAGE,STACKTRACE");

        String nonce = httpServletRequest.getParameter("nonce");
        Path staging;
        try {
            staging = Files.createTempDirectory("kura-journal-export-");
        } catch (IOException e) {
            logger.warn("Unable to stage the journal export", e);
            httpServletResponse.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            return;
        }
        Path kuraJournal = staging.resolve(KURA_JOURNAL_LOG_FILE);
        Path systemJournal = staging.resolve(SYSTEM_JOURNAL_LOG_FILE);
        Path archive = staging.resolve("Kura_Logs.zip");
        try {
            if (writeJournalLog("kura", outputFields, kuraJournal)) {
                fileList.add(kuraJournal.toFile());
            }
            if (writeJournalLog("system", outputFields, systemJournal)) {
                fileList.add(systemJournal.toFile());
            }
            boolean includeRolledLogs = paths.stream().map(Paths::get).map(Path::normalize)
                    .anyMatch(SYSTEM_LOG_DIRECTORY::equals);
            createReply(httpServletResponse, fileList, nonce, archive, includeRolledLogs);
        } finally {
            removeTemporaryFiles(kuraJournal, systemJournal, archive, staging);
        }
    }

    private void createReply(HttpServletResponse httpServletResponse, List<File> fileList, String nonce, Path archive,
            boolean includeRolledLogs)
            throws IOException {
        long length;
        try {
            zipFiles(fileList, archive, includeRolledLogs);
            length = Files.size(archive);
        } catch (IOException e) {
            logger.warn("Unable to stage the completed log archive", e);
            httpServletResponse.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            return;
        }

        // Complete the archive before sending the download headers or completion cookie.
        try (InputStream source = Files.newInputStream(archive)) {
            ServletOutputStream output = httpServletResponse.getOutputStream();
            Cookie downloadedCookie = new Cookie("LogsDownload-" + nonce, "finished");
            downloadedCookie.setPath("/");
            httpServletResponse.addCookie(downloadedCookie);
            httpServletResponse.setContentType("application/zip");
            httpServletResponse.setHeader("Content-Disposition", "attachment; filename=\"Kura_Logs.zip\"");
            httpServletResponse.setContentLengthLong(length);
            source.transferTo(output);
            output.flush();
        }
    }

    private void zipFiles(List<File> files, Path archive, boolean includeRolledLogs) throws IOException {
        byte[] bytes = new byte[8192];
        Set<String> usedEntryNames = new HashSet<>();

        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(
                Files.newOutputStream(archive, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)))) {
            for (File file : files) {
                zipFile(bytes, zos, file, usedEntryNames);
            }
            if (includeRolledLogs) {
                zipRolledLogs(SYSTEM_LOG_DIRECTORY, zos, usedEntryNames);
            }
        }
    }

    void zipRolledLogs(Path logRoot, ZipOutputStream zip, Set<String> names) throws IOException {
        try (DirectoryStream<Path> root = Files.newDirectoryStream(logRoot)) {
            if (!(root instanceof SecureDirectoryStream<?>)) {
                return;
            }
            SecureDirectoryStream<Path> directory = (SecureDirectoryStream<Path>) root;
            try (SecureDirectoryStream<Path> kura = openLogDirectory(directory, "kura");
                    SecureDirectoryStream<Path> archives = kura == null ? null : openLogDirectory(kura, "archives")) {
                if (archives == null) {
                    return;
                }
                for (Path entry : archives) {
                    Path name = entry.getFileName();
                    if (ROLLED_LOG.matcher(name.toString()).matches()) {
                        zipRolledLog(archives, name, zip, names);
                    }
                }
            }
        }
    }

    private SecureDirectoryStream<Path> openLogDirectory(SecureDirectoryStream<Path> parent, String name) {
        try {
            return parent.newDirectoryStream(Paths.get(name), LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            logger.warn("Skipping unavailable rolling log directory {}", name, e);
            return null;
        }
    }

    private void zipRolledLog(SecureDirectoryStream<Path> directory, Path name, ZipOutputStream zip,
            Set<String> names) throws IOException {
        // Main writes this directory. Keep each lookup relative to the open directory.
        BasicFileAttributeView view = directory.getFileAttributeView(name, BasicFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        InputStream input;
        try {
            if (!view.readAttributes().isRegularFile()) {
                return;
            }
            input = Channels.newInputStream(directory.newByteChannel(name,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)));
        } catch (IOException e) {
            logger.debug("Skipping unavailable rolling log {}", name, e);
            return;
        }
        try (InputStream source = input) {
            zip.putNextEntry(new ZipEntry(uniqueEntryName(names, name.toString())));
            source.transferTo(zip);
            zip.closeEntry();
        }
    }

    private void zipFile(byte[] bytes, ZipOutputStream zos, File file, Set<String> usedEntryNames) throws IOException {
        try (FileInputStream fis = new FileInputStream(file.getCanonicalPath());
                BufferedInputStream bis = new BufferedInputStream(fis);) {

            zos.putNextEntry(new ZipEntry(uniqueEntryName(usedEntryNames, file.getName())));

            int bytesRead;
            while ((bytesRead = bis.read(bytes)) != -1) {
                zos.write(bytes, 0, bytesRead);
            }
            zos.closeEntry();
        } catch (FileNotFoundException e) {
            // Log rotation can remove a file between directory listing and opening it.
            logger.warn("Skipping unavailable log file {}", file, e);
        }
    }

    private String uniqueEntryName(Set<String> usedEntryNames, String fileName) {
        if (usedEntryNames.add(fileName)) {
            return fileName;
        }

        int dotIndex = fileName.lastIndexOf('.');
        String baseName = dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
        String extension = dotIndex > 0 ? fileName.substring(dotIndex) : "";

        int suffix = 1;
        String candidate;
        do {
            candidate = baseName + "_" + suffix + extension;
            suffix++;
        } while (!usedEntryNames.add(candidate));
        return candidate;
    }

    private boolean writeJournalLog(String scope, String fields, Path output) {
        ProcessBuilder export = new ProcessBuilder("/usr/bin/python3", "-I", "-B", JOURNAL_EXPORT, "client",
                scope, fields);
        export.environment().clear();
        export.redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = null;
        try {
            process = export.start();
            if (process.waitFor(50, TimeUnit.SECONDS) && process.exitValue() == 0) {
                return true;
            }
        } catch (IOException e) {
            logger.debug("Unable to reach the journal export helper", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
        logger.warn("Unable to export the {} journal", scope);
        return false;
    }

    private void removeTemporaryFiles(Path... paths) {
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                logger.warn("Unable to discard staged journal output", e);
            }
        }
    }
}
