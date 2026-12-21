/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import org.eclipse.kura.web.server.util.ServiceLocator;
import org.eclipse.kura.web.session.Attributes;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.management.local.KeyException;

abstract class GatewayKeyRpc extends OsgiRemoteServiceServlet {
    private static final long serialVersionUID = 1L;

    protected void requireAdmin() {
        requirePermissions(getThreadLocalRequest(), RequiredPermissions.Mode.ALL, new String[] { KuraPermission.ADMIN });
    }

    protected boolean isSecureChannel() {
        return getThreadLocalRequest() != null && getThreadLocalRequest().isSecure();
    }

    protected String operator() throws GwtKuraException {
        var request = getThreadLocalRequest();
        var session = request == null ? null : request.getSession(false);
        Object user = session == null ? null : session.getAttribute(Attributes.AUTORIZED_USER.getValue());
        if (!(user instanceof String) || ((String) user).isBlank()) {
            throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        return (String) user;
    }

    @FunctionalInterface
    protected interface Action<S, R> {
        R run(S service, String principal) throws KeyException;
    }

    protected final <S, R> R invoke(GwtXSRFToken token, Class<S> type, Action<S, R> action) throws GwtKuraException {
        checkXSRFToken(token);
        requireAdmin();
        if (!isSecureChannel()) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        String principal = operator();
        try {
            return dispatch(type, principal, action);
        } catch (KeyException failure) {
            throw new GwtKuraException(GwtKuraErrorCode.valueOf(failure.reason.name()));
        } catch (Exception unavailable) {
            throw new GwtKuraException(GwtKuraErrorCode.CONNECTION_FAILURE);
        }
    }

    protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
        ServiceLocator locator = ServiceLocator.getInstance();
        var ref = locator.getServiceReference(type);
        try {
            S service = locator.getService(ref);
            if (service == null) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
            return action.run(service, principal);
        } finally {
            locator.ungetService(ref);
        }
    }
}
