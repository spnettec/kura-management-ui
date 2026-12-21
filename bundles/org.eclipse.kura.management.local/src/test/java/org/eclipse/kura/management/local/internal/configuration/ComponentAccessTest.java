/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ProjectionTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Set;
import com.google.gson.JsonParser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import org.eclipse.kura.configuration.ConfigurationRevisionService;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.identity.Permission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.runtime.ServiceComponentRuntime;

class ComponentAccessTest {
    private static final String FACTORY = "example.MessagingService";
    private static final String REVISION = "a".repeat(64);
    private static final String FIXED = "line.A-MQTT";
    private static final String AUTO = "service-0399eb20-73f1-44de-8a2d-9a192be16855";
    private final ComponentResource api = new ComponentResource();
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final SecurityContext security = mock(SecurityContext.class);
    private final BundleContext context = mock(BundleContext.class);
    private final ServiceReference<?> ref = mock(ServiceReference.class);
    private MockedStatic<Response> responses;

    @BeforeEach void setUp() throws Exception {
        // The unit class path has the Jakarta API only. Replace its response builder,
        // leaving the actual authorization, serialization and validation in place.
        responses = mockStatic(Response.class);
        responses.when(() -> Response.status(anyInt())).thenAnswer(call -> {
            int code = call.getArgument(0);
            var builder = mock(Response.ResponseBuilder.class, RETURNS_SELF);
            var result = mock(Response.class);
            when(result.getStatus()).thenReturn(code);
            when(builder.entity(any())).thenAnswer(entity -> {
                Object body = entity.getArgument(0);
                when(result.getEntity()).thenReturn(body);
                return builder;
            });
            when(builder.build()).thenReturn(result);
            return builder;
        });
        var session = mock(HttpSession.class);
        when(request.getSession(false)).thenReturn(session);
        when(request.isSecure()).thenReturn(true);
        when(security.isSecure()).thenReturn(true);
        when(security.getUserPrincipal()).thenReturn(() -> "operator");
        when(session.getAttribute("org.eclipse.kura.user")).thenReturn("operator");
        when(session.getAttribute("org.eclipse.kura.xsrf.token")).thenReturn("token");
        when(request.getHeader("X-XSRF-Token")).thenReturn("token");
        api.identities = mock(IdentityService.class);
        api.configuration = mock(ConfigurationService.class);
        api.revisions = mock(ConfigurationRevisionService.class);
        api.components = new ComponentLifecycle();
        api.components.configuration = api.configuration;
        api.components.context = context;
        api.components.runtime = mock(ServiceComponentRuntime.class);
        when(context.getAllServiceReferences(null, "(kura.service.pid=*)")).thenReturn(new ServiceReference<?>[] {ref});
        when(ref.getProperty("objectClass")).thenReturn(new String[]{"org.eclipse.kura.configuration.ConfigurableComponent"});
        when(api.configuration.getFactoryComponentPids()).thenReturn(Set.of(FACTORY));
        api.activate(context);
        register(FIXED, FACTORY);
    }

    @AfterEach void close() { responses.close(); }

    private void register(String pid, String factory) throws Exception {
        when(ref.getProperty("kura.service.pid")).thenReturn(pid);
        when(ref.getProperty("service.factoryPid")).thenReturn(factory);
        when(api.configuration.getConfigurableComponentPids()).thenReturn(Set.of(pid));
        var config = component(pid, Map.of("kura.service.pid",pid,"service.factoryPid",factory,"rate",10),
                field("rate", Scalar.INTEGER), field("kura.service.pid", Scalar.STRING));
        when(api.revisions.readRevisionView(pid)).thenReturn(new ConfigurationRevisionService.Read(config, REVISION));
        when(api.revisions.applicability(pid)).thenReturn(new ConfigurationRevisionService.Applicability(
                ConfigurationRevisionService.ComponentKind.CONFIGURABLE, false));
    }

    private boolean editable(String pid) {
        var result = api.component(request, security, pid, "zh", 0, null, null);
        assertEquals(200, result.getStatus());
        return JsonParser.parseString((String) result.getEntity()).getAsJsonObject().get("updateEnabled").getAsBoolean();
    }

    private int update(String pid, String revision, String key) {
        return api.apply(request, security, """
                {"pid":"%s","locale":"zh","expectedRevision":"%s","properties":{"%s":"20"}}
                """.formatted(pid, revision, key)).getStatus();
    }

    @Test void fixedAndGeneratedPidsAreWritableWithoutSiteConfiguration() throws Exception {
        assertTrue(editable(FIXED));
        assertEquals(200, update(FIXED, REVISION, "rate"));
        verify(api.revisions).updateRevision(FIXED, REVISION, Map.of("rate",20));
        register(AUTO, FACTORY);
        assertTrue(editable(AUTO));
        assertEquals(200, update(AUTO, REVISION, "rate"));
        verify(api.revisions).updateRevision(AUTO, REVISION, Map.of("rate",20));
    }

    @Test void previousSiteGrantsDoNotRestrictNewServicesOrAllowChangingTheirIdentity() throws Exception {
        when(context.getProperty("kura.local.configuration.update.pids")).thenReturn("another.pid");
        api.activate(context);
        assertTrue(editable(FIXED));
        assertEquals(400, update(FIXED, REVISION, "kura.service.pid"));
        assertEquals(409, update(FIXED, "b".repeat(64), "rate"));
        verify(api.revisions, never()).updateRevision(any(), any(), any());
    }

    @Test void nonAdminCannotWriteEvenWithAnOldGrant() throws Exception {
        when(context.getProperty("kura.local.configuration.update.pids")).thenReturn(FIXED);
        api.activate(context);
        doThrow(new SecurityException()).when(api.identities).checkPermission(eq("operator"), any(Permission.class));
        assertFalse(editable(FIXED));
        assertEquals(403, update(FIXED, REVISION, "rate"));
        verify(api.revisions, never()).updateRevision(any(), any(), any());
    }

    @Test void submitRechecksHiddenOrReplacedServicesAndDoesNotTrustAPidPrefix() throws Exception {
        assertTrue(editable(FIXED));
        when(ref.getProperty("kura.ui.service.hide")).thenReturn(true);
        assertFalse(editable(FIXED));
        assertEquals(422, update(FIXED, REVISION, "rate"));
        when(ref.getProperty("kura.ui.service.hide")).thenReturn(null);
        when(ref.getProperty("service.factoryPid")).thenReturn("other.Factory");
        assertEquals(422, update(FIXED, REVISION, "rate"));
        register(AUTO, "example.Security");
        assertFalse(editable(AUTO));
        assertEquals(422, update(AUTO, REVISION, "rate"));
        register(AUTO, FACTORY);
        when(api.configuration.getFactoryComponentPids()).thenReturn(Set.of());
        assertFalse(editable(AUTO));
        assertEquals(422, update(AUTO, REVISION, "rate"));
        verify(api.revisions, never()).updateRevision(any(), any(), any());
    }
}
