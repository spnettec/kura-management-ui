/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Properties;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.fileupload2.core.DiskFileItemFactory;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.KuraRemoteServiceServlet;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.shared.FileUploadErrors;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

class UploadRequestCleanupTest {
    @TempDir Path directory;
    static final String BOUNDARY = "owned-upload-proof-boundary";
    static final class Environment implements AutoCloseable {
        final MockedStatic<FrameworkUtil> framework;
        final MockedStatic<ServiceLocator> lookup;
        final MockedStatic<KuraRemoteServiceServlet> security;
        final BundleContext context;
        final ServiceLocator locator;
        Environment(long limit) throws Exception {
            this.framework = mockStatic(FrameworkUtil.class);
            Bundle bundle = mock(Bundle.class);
            this.context = mock(BundleContext.class);
            when(bundle.getBundleContext()).thenReturn(this.context);
            this.framework.when(() -> FrameworkUtil.getBundle(any(Class.class))).thenReturn(bundle);
            this.lookup = mockStatic(ServiceLocator.class);
            this.locator = mock(ServiceLocator.class);
            SystemService system = mock(SystemService.class);
            this.lookup.when(ServiceLocator::getInstance).thenReturn(locator);
            when(locator.getService(SystemService.class)).thenReturn(system);
            Properties properties = new Properties();
            properties.setProperty("file.transfer.size.max", Long.toString(limit));
            when(system.getProperties()).thenReturn(properties);
            this.security = mockStatic(KuraRemoteServiceServlet.class);
        }
        @Override public void close() {
            this.security.close(); this.lookup.close(); this.framework.close();
        }
    }
    private HttpServletRequest request(String path, String content, boolean knownLength) throws Exception {
        byte[] bytes = ("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"xsrfToken\"\r\n\r\nowned-token\r\n"
                + "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"uploadedFile\"; filename=\"owned.xml\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n" + content + "\r\n--" + BOUNDARY + "--\r\n")
                .getBytes(StandardCharsets.UTF_8);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getPathInfo()).thenReturn(path);
        when(request.getContentType()).thenReturn("multipart/form-data; boundary=" + BOUNDARY);
        when(request.getCharacterEncoding()).thenReturn("UTF-8");
        when(request.getContentLength()).thenReturn(knownLength ? bytes.length : -1);
        when(request.getContentLengthLong()).thenReturn(knownLength ? (long) bytes.length : -1L);
        when(request.getInputStream()).thenReturn(new UploadGuardTest.Body(bytes));
        return request;
    }
    private DiskFileItemFactory factory() { return DiskFileItemFactory.builder().setBufferSize(1).setPath(this.directory).get(); }
    private FileServlet servlet() throws Exception {
        FileServlet result = new FileServlet(null);
        var field = FileServlet.class.getDeclaredField("diskFileItemFactory");field.setAccessible(true);field.set(result, factory());
        return result;
    }
    private long files() throws Exception { try (var paths = Files.list(this.directory)) { return paths.count(); } }

    @Test void diskBackedFormFieldsAreDeletedImmediatelyAndFileItemsAtClose() throws Exception {
        try (Environment environment = new Environment(4096)) {
            try (UploadRequest upload = new UploadRequest(factory())) {
                upload.parse(request("/configuration/snapshot", "private-file-data", true));
                assertEquals("owned-token", upload.getFormFields().get("xsrfToken"));
                assertEquals(1, upload.getFileItems().size());
                assertEquals(1, files(), "only the file body remains;form-field disk item is removed");
            }
            assertEquals(0, files());
        }
    }

    @Test void xsrfFailureDeletesAlreadyParsedFileInsteadOfWaitingForGarbageCollection() throws Exception {
        try (Environment environment = new Environment(4096)) {
            HttpServletRequest request = request("/configuration/snapshot", "private-file-data", true);
            environment.security.when(() -> KuraRemoteServiceServlet.checkXSRFToken(eq(request), any(GwtXSRFToken.class)))
                    .thenThrow(new SecurityException("owned XSRF refusal"));
            HttpServletResponse response = mock(HttpServletResponse.class);
            assertThrows(ServletException.class, () -> servlet().doPost(request, response));
            assertEquals(0, files());
        }
    }

    @Test void declaredOversizeIsARecognizable413BeforeSnapshotApplication() throws Exception {
        try (Environment environment = new Environment(512)) {
            HttpServletRequest request = request("/configuration/snapshot", "x".repeat(2048), true);
            HttpServletResponse response = mock(HttpServletResponse.class);StringWriter output = new StringWriter();
            when(response.getWriter()).thenReturn(new PrintWriter(output));
            servlet().doPost(request, response);
            verify(response).setStatus(413);
            assertEquals(512, FileUploadErrors.parseSizeLimitExceeded(output.toString()));
            assertEquals(0, files());
        }
    }

    @Test void unknownLengthStillEnforcesTheStreamedLimitAndDeletesPartialDiskItems() throws Exception {
        try (Environment environment = new Environment(512)) {
            HttpServletRequest request = request("/configuration/snapshot", "x".repeat(2048), false);
            HttpServletResponse response = mock(HttpServletResponse.class);StringWriter output = new StringWriter();
            when(response.getWriter()).thenReturn(new PrintWriter(output));
            servlet().doPost(request, response);
            verify(response).setStatus(413);
            assertEquals(512, FileUploadErrors.parseSizeLimitExceeded(output.toString()));
            assertEquals(0, files());
        }
    }
}
