/*******************************************************************************
 * Copyright (c) 2011, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.web.server.servlet;

import java.util.concurrent.CompletableFuture;
import static java.util.Objects.isNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.commons.fileupload2.core.DiskFileItem;
import org.apache.commons.fileupload2.core.DiskFileItemFactory;
import org.apache.commons.fileupload2.core.FileUploadException;
import org.apache.commons.fileupload2.jakarta.servlet5.JakartaFileCleaner;
import org.apache.commons.fileupload2.jakarta.servlet5.JakartaServletFileUpload;
import org.apache.commons.io.FileCleaningTracker;
import org.apache.commons.io.IOUtils;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.core.configuration.ComponentConfigurationImpl;
import org.eclipse.kura.core.configuration.XmlComponentConfigurations;
import org.eclipse.kura.deployment.agent.DeploymentAgentService;
import org.eclipse.kura.marshalling.Unmarshaller;
import org.eclipse.kura.rest.configuration.api.ComponentConfigurationList;
import org.eclipse.kura.rest.configuration.api.DTOUtil;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.util.service.ServiceUtil;
import org.eclipse.kura.web.server.KuraRemoteServiceServlet;
import org.eclipse.kura.web.server.RequiredPermissions.Mode;
import org.eclipse.kura.web.server.util.AssetConfigValidator;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtSupportedFeatures;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.service.metatype.MetaTypeInformation;
import org.osgi.service.metatype.MetaTypeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

public class FileServlet extends AuditServlet {

    private static final String SYSTEM_SERVICE_ERROR_MESSAGE = "Error locating SystemService";

    private static final String CANNOT_CLOSE_INPUT_STREAM = "Cannot close input stream";

    private static final String CANNOT_CLOSE_OUTPUT_STREAM = "Cannot close output stream";

    private static final String XSRF_TOKEN = "xsrfToken";

    private static final String ERROR_PARSING_THE_FILE_UPLOAD_REQUEST = "Error parsing the file upload request";

    private static final String ERROR_PARSING_QUERY_STRING = "Error parsing query string.";

    private static final String REQUEST_PATH_INFO_NOT_FOUND = "Request path info not found";

    private static final long serialVersionUID = -5016170117606322129L;

    private static Logger logger = LoggerFactory.getLogger(FileServlet.class);

    private static final String JAVA_IO_TMPDIR = "java.io.tmpdir";
    private static final String EXPECTED_1_FILE_PATTERN = "expected 1 file item but found {}";

    private static final int BUFFER = 1024;
    private static int tooBig = 0x6400000; // Max size of unzipped data, 100MB
    private static int tooMany = 1024; // Max number of files

    private DiskFileItemFactory diskFileItemFactory;
    private FileCleaningTracker fileCleaningTracker;

    private final BundleContext bundleContext;
    private final UploadGuard uploadGuard = new UploadGuard();
    private final GwtSupportedFeatures supportedFeatures;

    public FileServlet(final GwtSupportedFeatures supportedFeatures) {
        super("UI FileServlet", "Handle upload request");
        this.supportedFeatures = supportedFeatures;
        this.bundleContext = FrameworkUtil.getBundle(FileServlet.class).getBundleContext();
    }

    @Override
    public void destroy() {
        super.destroy();

        logger.info("Servlet {} destroyed", getServletName());

        if (this.fileCleaningTracker != null) {
            logger.info("Number of temporary files tracked: {}", this.fileCleaningTracker.getTrackCount());
        }
    }

    @Override
    public void init() throws ServletException {
        super.init();

        logger.info("Servlet {} initialized", getServletName());

        ServletContext ctx = getServletContext();
        this.fileCleaningTracker = JakartaFileCleaner.getFileCleaningTracker(ctx);

        getZipUploadSizeMax();
        getZipUploadCountMax();

        int sizeThreshold = getFileUploadInMemorySizeThreshold();
        File repository = new File(System.getProperty(JAVA_IO_TMPDIR));

        logger.info("DiskFileItemFactory.DEFAULT_THRESHOLD: {}", DiskFileItemFactory.DEFAULT_THRESHOLD);
        logger.info("DiskFileItemFactory: using size threshold of: {}", sizeThreshold);

        this.diskFileItemFactory = DiskFileItemFactory.builder() //
                .setBufferSize(sizeThreshold) //
                .setPath(repository.toPath()).setFileCleaningTracker(this.fileCleaningTracker).get();
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        resp.setContentType("image/jpeg");

        String reqPathInfo = req.getPathInfo();

        if (reqPathInfo == null) {
            logger.error(REQUEST_PATH_INFO_NOT_FOUND);
            throw new ServletException(REQUEST_PATH_INFO_NOT_FOUND);
        }

        logger.debug("req.getRequestURI(): {}", req.getRequestURI());
        logger.debug("req.getRequestURL(): {}", req.getRequestURL());
        logger.debug("req.getPathInfo(): {}", req.getPathInfo());

        if (reqPathInfo.startsWith("/icon")) {
            doGetIcon(req, resp);
        } else {
            logger.error("Unknown request path info: {}", reqPathInfo);
            throw new ServletException("Unknown request path info: " + reqPathInfo);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        resp.setContentType("text/html");
        String path = req.getPathInfo();
        if (path == null) {
            throw new ServletException(REQUEST_PATH_INFO_NOT_FOUND);
        }
        if (path.startsWith("/deploy")) {
            KuraRemoteServiceServlet.requirePermissions(req, Mode.ALL, new String[] { KuraPermission.PACKAGES_ADMIN });
            doPostDeploy(req, resp);
        } else if (path.equals("/configuration/snapshot")) {
            KuraRemoteServiceServlet.requirePermissions(req, Mode.ALL, new String[] { KuraPermission.ADMIN });
            this.uploadGuard.handle(req, resp, () -> doPostConfigurationSnapshot(req));
        } else if (path.equals("/asset")) {
            KuraRemoteServiceServlet.requirePermissions(req, Mode.ALL, new String[] { KuraPermission.WIRES_ADMIN });
            this.uploadGuard.handle(req, resp, () -> doPostAsset(req, resp));
        } else {
            throw new ServletException("Unknown request path info: " + path);
        }
    }

    private void doGetIcon(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        String queryString = req.getQueryString();

        if (queryString == null) {
            logger.error(ERROR_PARSING_QUERY_STRING);
            throw new ServletException(ERROR_PARSING_QUERY_STRING);
        }

        // Parse the query string
        Map<String, String> pairs;
        try {
            pairs = parseQueryString(queryString);
        } catch (UnsupportedEncodingException e) {
            logger.error(ERROR_PARSING_QUERY_STRING, e);
            throw new ServletException("Error parsing query string: " + e.getLocalizedMessage());
        }

        // Check for malformed request
        if (pairs == null || pairs.size() != 1) {
            logger.error(ERROR_PARSING_QUERY_STRING);
            throw new ServletException(ERROR_PARSING_QUERY_STRING);
        }

        final boolean factories;
        final String pid;
        if (pairs.containsKey("factoryId")) {
            factories = true;
            pid = pairs.get("factoryId");
        } else {
            factories = false;
            pid = pairs.get("pid");
        }

        if (pid != null && pid.length() > 0) {
            Bundle[] bundles = this.bundleContext.getBundles();
            ServiceLocator locator = ServiceLocator.getInstance();

            final MetaTypeService mts;
            try {
                mts = locator.getService(MetaTypeService.class);
            } catch (GwtKuraException e) {
                logger.error("Error getting MetaTypeService", e);
                throw new ServletException("Error getting MetaTypeService", e);
            }

            // Iterate over bundles to find PID
            for (Bundle b : bundles) {
                MetaTypeInformation mti = mts.getMetaTypeInformation(b);

                if (mti == null) {
                    continue;
                }

                final String[] ids = factories ? mti.getFactoryPids() : mti.getPids();

                for (String p : ids) {
                    if (p.equals(pid)) {
                        try (InputStream is = mti.getObjectClassDefinition(pid, null).getIcon(32)) {
                            if (is == null) {
                                logger.error("Error reading icon file.");
                                throw new ServletException("Error reading icon file.");
                            }
                            try (OutputStream os = resp.getOutputStream()) {
                                IOUtils.copy(is, os);
                            }
                        }

                        // break for loop ... only send one icon
                        break;
                    }
                }
            }
        } else {
            logger.error(ERROR_PARSING_QUERY_STRING);
            throw new ServletException(ERROR_PARSING_QUERY_STRING);
        }

    }

    private Map<String, String> parseQueryString(String queryString) throws UnsupportedEncodingException {
        Map<String, String> qp = new HashMap<>();

        String[] pairs = queryString.split("&");
        for (String p : pairs) {
            int index = p.indexOf('=');
            qp.put(URLDecoder.decode(p.substring(0, index), StandardCharsets.UTF_8.name()),
                    URLDecoder.decode(p.substring(index + 1), StandardCharsets.UTF_8.name()));
        }
        return qp;
    }

    private String validateFileName(String zipFileName, String intendedDir) throws IOException, GwtKuraException {
        File zipFile = new File(zipFileName);
        String filePath = zipFile.getCanonicalPath();

        File iD = new File(intendedDir);
        String canonicalID = iD.getCanonicalPath();

        if (filePath.startsWith(canonicalID)) {
            return filePath;
        } else {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
    }

    private void doPostAsset(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        try (UploadRequest upload = new UploadRequest(this.diskFileItemFactory)) {
            upload.setHeaderCharset(StandardCharsets.UTF_8);
            List<String> errors = new ArrayList<>();

            HttpSession session = req.getSession(false);

            try {
                upload.parse(req);
            } catch (FileUploadException e) {
                errors.add(ERROR_PARSING_THE_FILE_UPLOAD_REQUEST);
                resp.getWriter().write("Error parsing the file upload request.");
                throw new IOException(e);
            }

            Map<String, String> formFields = upload.getFormFields();
            try {
                // BEGIN XSRF - Servlet dependent code
                GwtXSRFToken token = new GwtXSRFToken(formFields.get(XSRF_TOKEN));
                KuraRemoteServiceServlet.checkXSRFToken(req, token);
                // END XSRF security check

                List<DiskFileItem> fileItems = upload.getFileItems();
                int fileItemsSize = fileItems.size();
                if (fileItemsSize != 1) {
                    logger.error(EXPECTED_1_FILE_PATTERN, fileItemsSize);
                    errors.add("Security error: please retry this operation.");
                    throw new ServletException();
                }

                DiskFileItem fileItem = fileItems.get(0);
                byte[] data = fileItem.get();
                String csvString = new String(data, StandardCharsets.UTF_8);
                String assetPid = formFields.get("assetPid");
                String driverPid = formFields.get("driverPid");
                Boolean nullValueAsEmptyString = Boolean.parseBoolean(formFields.get("doEmptyStringConversion"));

                List<GwtConfigParameter> parametersFromCsv = AssetConfigValidator.get().validateCsv(csvString, driverPid,
                        errors, nullValueAsEmptyString);

                final GwtConfigComponent config = new GwtConfigComponent();
                config.setParameters(parametersFromCsv);

                session.setAttribute("kura.csv.config." + assetPid, config);

            } catch (GwtKuraException e) {
                logger.error("Error updating device configuration", e);
                throw new ServletException(e);
            } catch (ServletException ex) {
                if (!errors.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    errors.forEach(line -> sb.append(line).append("\n"));
                    try {
                        resp.getWriter().write(sb.toString());
                    } catch (Exception e) {
                        logger.error("Error while writing output", e);
                    }
                } else {
                    logger.error("Servlet exception.", ex);
                }
                throw ex;
            } catch (Exception ex2) {
                logger.warn("Security error: please retry this operation correctly.", ex2);
                resp.getWriter().write("Security error: please retry this operation.");
                throw ex2;
            }

        }
    }

    private void doPostConfigurationSnapshot(HttpServletRequest req) throws ServletException, IOException {
        final List<ComponentConfiguration> configImpls;
        try (UploadRequest upload = new UploadRequest(this.diskFileItemFactory)) {
            try {
                upload.parse(req);
            } catch (FileUploadException e) {
                throw new ServletException(ERROR_PARSING_THE_FILE_UPLOAD_REQUEST, e);
            }
            try {
                KuraRemoteServiceServlet.checkXSRFToken(req, new GwtXSRFToken(upload.getFormFields().get(XSRF_TOKEN)));
            } catch (Exception e) {
                throw new ServletException("Security error: please retry this operation correctly.", e);
            }
            if (upload.getFileItems().size() != 1) {
                throw new ServletException("Wrong number of file items");
            }
            DiskFileItem fileItem = upload.getFileItems().get(0);
            String fileName = fileItem.getName();
            fileName = fileName == null ? "" : fileName.toLowerCase(java.util.Locale.ROOT);
            try (InputStream data = fileItem.getInputStream()) {
                if (fileName.endsWith("xml")) {
                    configImpls = parseXmlSnapshot(data);
                } else if (fileName.endsWith("json")) {
                    configImpls = parseJsonSnapshot(data);
                } else {
                    throw new ServletException("Unsupported content type");
                }
            }
        }
        // Close streams/delete upload material before changing Core state. A
        // cleanup error must not turn a successful configuration write into a
        // misleading upload failure, and rejected parsing must not leave an FD.
        ServiceLocator locator = ServiceLocator.getInstance();
        try {
            ConfigurationService cs = locator.getService(ConfigurationService.class);
            cs.updateConfigurations(new ArrayList<>(configImpls));
            SystemService ss = locator.getService(SystemService.class);
            long delay = Long.parseLong(ss.getProperties().getProperty("console.updateConfigDelay", "5000"));
            if (delay > 0) {
                Thread.sleep(delay);
            }
        } catch (Exception e) {
            logger.error("Error updating device configuration");
            throw new ServletException("Error updating device configuration");
        }
    }

    private List<ComponentConfiguration> parseXmlSnapshot(InputStream xmlStream) throws ServletException {
        XmlComponentConfigurations xmlConfigs;
        try {
            xmlConfigs = unmarshal(xmlStream, XmlComponentConfigurations.class);
        } catch (Exception e) {
            throw new ServletException("Error unmarshaling device configuration");
        }
        return xmlConfigs.getConfigurations();
    }

    private List<ComponentConfiguration> parseJsonSnapshot(InputStream jsonStrem) throws ServletException {
        final ComponentConfigurationList configs;
        try {
            String fileItemString = IOUtils.toString(jsonStrem, StandardCharsets.UTF_8.name());
            configs = new Gson().fromJson(fileItemString, ComponentConfigurationList.class);
        } catch (Exception e) {
            throw new ServletException("Error unmarshaling device configuration");
        }
        return configs.getConfigs().stream().map(c -> new ComponentConfigurationImpl(c.getPid(), null,
                DTOUtil.dtosToConfigurationProperties(c.getProperties()))).collect(Collectors.toList());
    }

    private CompletableFuture<Void> doPostDeployUpload(HttpServletRequest req,
            DeploymentAgentService deploymentAgentService) throws ServletException, IOException {
        if (!JakartaServletFileUpload.isMultipartContent(req)) {
            throw new ServletException("Not a file upload request");
        }
        File packageFile = null;
        try (UploadRequest upload = new UploadRequest(this.diskFileItemFactory)) {
            try {
                upload.parse(req);
            } catch (FileUploadException e) {
                throw new ServletException(ERROR_PARSING_THE_FILE_UPLOAD_REQUEST, e);
            }
            try {
                KuraRemoteServiceServlet.checkXSRFToken(req, new GwtXSRFToken(upload.getFormFields().get(XSRF_TOKEN)));
            } catch (Exception e) {
                throw new ServletException("Security error: please retry this operation correctly.", e);
            }
            if (upload.getFileItems().size() != 1) {
                throw new ServletException("Wrong number of file items");
            }
            packageFile = new File(System.getProperty(JAVA_IO_TMPDIR), UUID.randomUUID() + ".dp");
            try {
                upload.getFileItems().get(0).write(packageFile.toPath());
            } catch (Exception e) {
                deleteUploadedPackage(packageFile);
                throw new ServletException("Failed to store deployment package file", e);
            }
        } catch (ServletException | IOException | RuntimeException e) {
            if (packageFile != null) {
                deleteUploadedPackage(packageFile);
            }
            throw e;
        }
        final File stagedPackage = packageFile;
        try {
            return installPackage(deploymentAgentService, stagedPackage.toURI().toString())
                    .whenComplete((result, failure) -> deleteUploadedPackage(stagedPackage));
        } catch (ServletException | RuntimeException e) {
            deleteUploadedPackage(packageFile);
            throw e;
        }
    }

    private void doPostDeploy(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        DeploymentAgentService deploymentAgentService;
        try {
            deploymentAgentService = ServiceLocator.getInstance().getService(DeploymentAgentService.class);
        } catch (GwtKuraException e) {
            throw new ServletException("Error locating DeploymentAgentService", e);
        }
        if (deploymentAgentService == null) {
            throw new ServletException("DeploymentAgentService is not available; install the kura-deployment addon");
        }
        String path = req.getPathInfo();
        if (path.endsWith("url")) {
            String url = req.getParameter("packageUrl");
            if (url == null) {
                throw new ServletException("Deployment package URL parameter missing");
            }
            try {
                KuraRemoteServiceServlet.checkXSRFToken(req, new GwtXSRFToken(req.getParameter(XSRF_TOKEN)));
            } catch (Exception e) {
                throw new ServletException("Security error: please retry this operation correctly.", e);
            }
            this.uploadGuard.handleAsync(req, resp, () -> installPackage(deploymentAgentService, url));
        } else if (path.endsWith("upload")) {
            this.uploadGuard.handleAsync(req, resp, () -> doPostDeployUpload(req, deploymentAgentService));
        } else {
            throw new ServletException("Unsupported package deployment request");
        }
    }

    private CompletableFuture<Void> installPackage(DeploymentAgentService service, String url) throws ServletException {
        PackageInstallationTracker tracker = new PackageInstallationTracker(url, this.bundleContext);
        try {
            service.installDeploymentPackageAsync(url);
        } catch (Exception e) {
            tracker.complete();
            logger.error("Failed to start deployment package installation ({})", e.getClass().getSimpleName());
            throw new ServletException("Error installing deployment package");
        }
        return tracker.getCompletionFuture();
    }

    private static void deleteUploadedPackage(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException e) {
            logger.warn("Cannot delete uploaded deployment package", e);
        }
    }

    private void getZipUploadSizeMax() {
        ServiceLocator locator = ServiceLocator.getInstance();
        try {
            SystemService systemService = locator.getService(SystemService.class);
            int sizeInMB = systemService.getFileCommandZipMaxUploadSize();
            int sizeInBytes = sizeInMB * 1024 * 1024;
            tooBig = sizeInBytes;
        } catch (GwtKuraException e) {
            logger.error(SYSTEM_SERVICE_ERROR_MESSAGE, e);
        }
    }

    private void getZipUploadCountMax() {
        ServiceLocator locator = ServiceLocator.getInstance();
        try {
            SystemService systemService = locator.getService(SystemService.class);
            tooMany = systemService.getFileCommandZipMaxUploadNumber();
        } catch (GwtKuraException e) {
            logger.error(SYSTEM_SERVICE_ERROR_MESSAGE, e);
        }
    }

    static long getFileUploadSizeMax() {
        ServiceLocator locator = ServiceLocator.getInstance();

        long sizeMax = 25L * 1024 * 1024;
        String propertyName = "file.transfer.size.max";
        try {
            SystemService systemService = locator.getService(SystemService.class);
            Properties properties = systemService == null ? null : systemService.getProperties();
            if (properties == null) {
                return sizeMax;
            }
            if (properties.getProperty("file.upload.size.max") != null) {
                propertyName = "file.upload.size.max";
                logger.warn("{} is deprecated; use file.transfer.size.max instead", propertyName);
            }
            sizeMax = Long.parseLong(properties.getProperty(propertyName, Long.toString(sizeMax)).trim());
        } catch (GwtKuraException e) {
            logger.error(SYSTEM_SERVICE_ERROR_MESSAGE, e);
        } catch (NumberFormatException e) {
            logger.warn("Invalid {}; using default upload limit of {} bytes", propertyName, sizeMax);
        }

        return sizeMax < 0 ? -1 : sizeMax;
    }

    private static int getFileUploadInMemorySizeThreshold() {
        ServiceLocator locator = ServiceLocator.getInstance();

        int sizeThreshold = DiskFileItemFactory.DEFAULT_THRESHOLD;
        try {
            SystemService systemService = locator.getService(SystemService.class);
            sizeThreshold = Integer.parseInt(systemService.getProperties().getProperty(
                    "file.upload.in.memory.size.threshold", String.valueOf(DiskFileItemFactory.DEFAULT_THRESHOLD)));
        } catch (GwtKuraException e) {
            logger.error(SYSTEM_SERVICE_ERROR_MESSAGE, e);
        }

        return sizeThreshold;
    }

    private ServiceReference<Unmarshaller>[] getXmlUnmarshallers() {
        String filterString = String.format("(&(kura.service.pid=%s))",
                "org.eclipse.kura.xml.marshaller.unmarshaller.provider");
        return ServiceUtil.getServiceReferences(FrameworkUtil.getBundle(FileServlet.class).getBundleContext(),
                Unmarshaller.class, filterString);
    }

    private void ungetServiceReferences(final ServiceReference<?>[] refs) {
        ServiceUtil.ungetServiceReferences(FrameworkUtil.getBundle(FileServlet.class).getBundleContext(), refs);
    }

    protected <T> T unmarshal(InputStream inputStream, Class<T> clazz) throws KuraException {
        T result = null;
        ServiceReference<Unmarshaller>[] unmarshallerSRs = getXmlUnmarshallers();
        try {
            for (final ServiceReference<Unmarshaller> unmarshallerSR : unmarshallerSRs) {
                Unmarshaller unmarshaller = FrameworkUtil.getBundle(FileServlet.class).getBundleContext()
                        .getService(unmarshallerSR);
                result = unmarshaller.unmarshal(inputStream, clazz);
            }
        } catch (Exception e) {
            logger.warn("Failed to extract persisted configuration.");
        } finally {
            ungetServiceReferences(unmarshallerSRs);
        }
        if (result == null) {
            throw new KuraException(KuraErrorCode.DECODER_ERROR, "configuration");
        }
        return result;
    }
}

class UploadRequest extends JakartaServletFileUpload<DiskFileItem, DiskFileItemFactory> implements AutoCloseable {
    private final Map<String, String> formFields = new HashMap<>();
    private final List<DiskFileItem> fileItems = new ArrayList<>();
    private List<DiskFileItem> parsedItems = new ArrayList<>();

    UploadRequest(DiskFileItemFactory factory) {
        super(factory);
        setMaxSize(FileServlet.getFileUploadSizeMax());
        setMaxFileCount(20L);
    }

    void parse(HttpServletRequest req) throws FileUploadException, UploadSizeLimitExceededException {
        try {
            this.parsedItems = parseRequest(req);
        } catch (org.apache.commons.fileupload2.core.FileUploadFileCountLimitException e) {
            throw e;
        } catch (org.apache.commons.fileupload2.core.FileUploadSizeException e) {
            throw new UploadSizeLimitExceededException(e.getPermitted(), e);
        }
        try {
            for (DiskFileItem item : this.parsedItems) {
                if (item.isFormField()) {
                    try {
                        this.formFields.put(item.getFieldName(), item.getString(StandardCharsets.UTF_8));
                    } finally {
                        item.delete();
                    }
                } else {
                    this.fileItems.add(item);
                }
            }
        } catch (IOException | RuntimeException e) {
            try { close(); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw new FileUploadException("Cannot read multipart upload fields", e);
        }
    }

    Map<String, String> getFormFields() { return this.formFields; }
    List<DiskFileItem> getFileItems() { return this.fileItems; }

    @Override public void close() throws IOException {
        IOException failure = null;
        for (DiskFileItem item : this.parsedItems) {
            try { item.delete(); }
            catch (IOException e) {
                if (failure == null) { failure = e; } else { failure.addSuppressed(e); }
            }
        }
        this.parsedItems.clear();
        this.fileItems.clear();
        if (failure != null) { throw failure; }
    }
}
