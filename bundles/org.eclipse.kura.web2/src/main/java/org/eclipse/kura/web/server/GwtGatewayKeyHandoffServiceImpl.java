/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import com.google.gson.JsonObject;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffClient;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffJournal;
import org.eclipse.kura.web.server.keybackup.GatewayKeyHandoffProtocol;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.session.Attributes;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoffRequest;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayKeyHandoffService;
import org.eclipse.kura.web.shared.util.GatewayKeyInputs;

/** Human ADMIN/XSRF boundary. Root still independently verifies the actual Core peer PID. */
public class GwtGatewayKeyHandoffServiceImpl extends OsgiRemoteServiceServlet implements GwtGatewayKeyHandoffService {
    private static final long serialVersionUID = 1L;
    protected void requireAdmin() {
        requirePermissions(getThreadLocalRequest(), RequiredPermissions.Mode.ALL, new String[] {KuraPermission.ADMIN});
    }
    private void authorize(GwtXSRFToken token) throws GwtKuraException {
        checkXSRFToken(token); requireAdmin();
        if (!isSecureChannel()) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
    }
    protected boolean isSecureChannel() { return getThreadLocalRequest() != null && getThreadLocalRequest().isSecure(); }
    protected GwtGatewayKeyHandoff call(JsonObject request) throws Exception { return new GatewayKeyHandoffClient().call(request); }
    protected GatewayKeyHandoffJournal journal() throws Exception {
        String directory = ServiceLocator.getInstance().getService(SystemService.class).getKuraDataDirectory();
        if (directory == null || !Path.of(directory).isAbsolute()) { throw new IllegalStateException(); }
        return new GatewayKeyHandoffJournal(Path.of(directory).toRealPath().resolve("gateway-key-handoffs"));
    }
    protected String operator() throws GwtKuraException {
        var request = getThreadLocalRequest(); var session = request == null ? null : request.getSession(false);
        Object value = session == null ? null : session.getAttribute(Attributes.AUTORIZED_USER.getValue());
        if (!(value instanceof String)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        String user = (String) value;
        if (user.isBlank() || user.getBytes(StandardCharsets.UTF_8).length > 128 || user.chars().anyMatch(Character::isISOControl)) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        return user;
    }

    @Override public GwtGatewayKeyHandoff createHandoff(GwtXSRFToken token, GwtGatewayKeyHandoffRequest input) throws GwtKuraException {
        authorize(token); String user = operator(); JsonObject request;
        try { request = GatewayKeyHandoffProtocol.create(input, user); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
        try { return journal().submit(request, this::call); }
        catch (Exception failure) { return unknown(input.handoffId); }
    }
    @Override public GwtGatewayKeyHandoff getHandoff(GwtXSRFToken token, String id) throws GwtKuraException {
        authorize(token); id(id);
        try { return journal().original(id, this::call); }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public GwtGatewayKeyHandoff getHandoffToken(GwtXSRFToken token, String id) throws GwtKuraException {
        authorize(token); id(id); String user = operator();
        try { return journal().token(id, user, this::call); }
        catch (Exception failure) { return unknown(id); }
    }
    @Override public List<GwtGatewayKeyHandoff> listHandoffs(GwtXSRFToken token) throws GwtKuraException {
        authorize(token);
        try { return journal().list(); }
        catch (Exception failure) { throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE); }
    }
    private static void id(String value) throws GwtKuraException {
        if (!GatewayKeyInputs.id(value)) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT); }
    }
    private static GwtGatewayKeyHandoff unknown(String id) {
        GwtGatewayKeyHandoff result = new GwtGatewayKeyHandoff(); result.handoffId = id;
        result.state = "UNKNOWN"; result.scope = "ORIGINAL_AUTHORIZATION_ONLY"; result.resultSource = "SENDER_INTENT";
        result.error = "UNAVAILABLE"; return result;
    }
}
