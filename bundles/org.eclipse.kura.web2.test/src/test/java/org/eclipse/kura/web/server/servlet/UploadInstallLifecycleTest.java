/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.fileupload2.core.DiskFileItemFactory;
import org.eclipse.kura.deployment.agent.DeploymentAgentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventHandler;

class UploadInstallLifecycleTest {
    @TempDir Path directory;
    private static final String PAYLOAD = "owned deployment bytes";
    private HttpServletRequest upload() throws Exception {
        String boundary = "owned-dp-upload";
        byte[] bytes = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"xsrfToken\"\r\n\r\nowned\r\n"
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"uploadedFile\"; filename=\"private.dp\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n" + PAYLOAD + "\r\n--" + boundary + "--\r\n")
                .getBytes(StandardCharsets.UTF_8);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");when(request.getPathInfo()).thenReturn("/deploy/upload");
        when(request.getContentType()).thenReturn("multipart/form-data; boundary=" + boundary);
        when(request.getContentLength()).thenReturn(bytes.length);when(request.getContentLengthLong()).thenReturn((long) bytes.length);
        when(request.getCharacterEncoding()).thenReturn("UTF-8");when(request.getInputStream()).thenReturn(new UploadGuardTest.Body(bytes));
        return request;
    }
    private HttpServletRequest url(String value) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getPathInfo()).thenReturn("/deploy/url");when(request.getParameter("packageUrl")).thenReturn(value);
        when(request.getParameter("xsrfToken")).thenReturn("owned");when(request.getInputStream()).thenReturn(new UploadGuardTest.Body(new byte[0]));
        return request;
    }
    private HttpServletResponse response() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));return response;
    }
    @Test void actualDiskItemMoveAndSuccessfulInstallationReleaseTheSharedAdmission() throws Exception { lifecycle(true); }
    @Test void failedInstallationEventAlsoCleansItsOwnFileAndReleasesAdmission() throws Exception { lifecycle(false); }

    @SuppressWarnings("unchecked")
    private void lifecycle(boolean successful) throws Exception {
        AtomicReference<Path> staged = new AtomicReference<>();
        try (UploadRequestCleanupTest.Environment environment = new UploadRequestCleanupTest.Environment(4096)) {
            DeploymentAgentService agent = mock(DeploymentAgentService.class);
            when(environment.locator.getService(DeploymentAgentService.class)).thenReturn(agent);
            List<EventHandler> handlers = new ArrayList<>();
            when(environment.context.registerService(eq(EventHandler.class), any(EventHandler.class),
                    ArgumentMatchers.<Dictionary<String, ?>>any())).thenAnswer(call -> {
                        EventHandler handler = call.getArgument(1);handlers.add(handler);
                        ServiceRegistration<EventHandler> registration = mock(ServiceRegistration.class);
                        doAnswer(ignore -> { handlers.remove(handler);return null; }).when(registration).unregister();
                        return registration;
                    });
            List<String> dispatched = new ArrayList<>();
            doAnswer(call -> {
                String value = call.getArgument(0);dispatched.add(value);
                if (value.startsWith("file:")) {
                    Path file = Path.of(URI.create(value));staged.set(file);
                    assertEquals(PAYLOAD, Files.readString(file));
                }
                return null;
            }).when(agent).installDeploymentPackageAsync(anyString());
            FileServlet servlet = new FileServlet(null);
            var factory = FileServlet.class.getDeclaredField("diskFileItemFactory");factory.setAccessible(true);
            factory.set(servlet, DiskFileItemFactory.builder().setPath(this.directory).setBufferSize(1).get());
            servlet.doPost(upload(), response());
            assertNotNull(staged.get());assertTrue(Files.isRegularFile(staged.get()));assertEquals(1, handlers.size());
            try (var files = Files.list(this.directory)) { assertEquals(0, files.count(), "parsed sources are gone;staged DP remains"); }
            Event unrelated = new Event(DeploymentAgentService.EVENT_INSTALLED_TOPIC,
                    Map.of(DeploymentAgentService.EVENT_PACKAGE_URL, "file:/unrelated-owned-operation"));
            handlers.get(0).handleEvent(unrelated);
            HttpServletResponse blocked = response();servlet.doPost(url("http://owned.invalid/blocked.dp"), blocked);
            verify(blocked).setStatus(429);assertEquals(1, dispatched.size());assertTrue(Files.exists(staged.get()));
            handlers.get(0).handleEvent(new Event(DeploymentAgentService.EVENT_INSTALLED_TOPIC,
                    Map.of(DeploymentAgentService.EVENT_PACKAGE_URL, dispatched.get(0), DeploymentAgentService.EVENT_SUCCESSFUL, successful)));
            assertFalse(Files.exists(staged.get()));assertTrue(handlers.isEmpty());
            String next = "http://owned.invalid/next.dp";HttpServletResponse accepted = response();servlet.doPost(url(next), accepted);
            verify(accepted, never()).setStatus(429);assertEquals(List.of(dispatched.get(0), next), dispatched);
            handlers.get(0).handleEvent(new Event(DeploymentAgentService.EVENT_INSTALLED_TOPIC,
                    Map.of(DeploymentAgentService.EVENT_PACKAGE_URL, next, DeploymentAgentService.EVENT_SUCCESSFUL, true)));
            assertTrue(handlers.isEmpty());
        } finally {
            if (staged.get() != null) { Files.deleteIfExists(staged.get()); }
        }
    }
}
