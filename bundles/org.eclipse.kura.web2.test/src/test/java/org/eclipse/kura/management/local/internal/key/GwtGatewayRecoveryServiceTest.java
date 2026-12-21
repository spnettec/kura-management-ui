/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import org.eclipse.kura.management.local.*;

import static org.junit.jupiter.api.Assertions.*;
import org.eclipse.kura.web.server.GwtGatewayRecoveryServiceImpl;
import org.eclipse.kura.web.server.RequiredPermissions;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.KuraPermission;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtGatewayRecoveryService;
import org.junit.jupiter.api.Test;

class GwtGatewayRecoveryServiceTest {
    static class Servlet extends GwtGatewayRecoveryServiceImpl {
        @Override protected boolean isSecureChannel() { return true; }
        @Override protected String operator() { return "authenticated-admin"; }
        @Override protected <S, R> R dispatch(Class<S> type, String principal, Action<S, R> action) throws Exception {
            return action.run(type.cast(local), principal);
        }
        private final GatewayKeyServiceImpl local = new GatewayKeyServiceImpl() {
            @Override protected void authorize(String principal) { assert principal != null; }
            @Override public String getRecoveryInfo(String principal) throws KeyException {
                reads++;
                if (fail) { throw new KeyException(KeyException.Reason.CONNECTION_FAILURE); }
                try { return GatewayRecoveryProtocol.project(GatewayRecoveryProtocolTest.info().toString()); } catch (Exception e) { throw new AssertionError(e); }
            }
        };

        boolean token = true, admin = true, fail;
        int reads, roles;
        @Override public void checkXSRFToken(GwtXSRFToken ignored) throws GwtKuraException {
            if (!token) { throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS); }
        }
        @Override protected void requireAdmin() { roles++; if (!admin) { throw new SecurityException(); } }
    }
    @Test void xsrfAndAdminAreCheckedBeforeTheReadOnlyClient() throws Exception {
        for (boolean denyToken : new boolean[] {true, false}) {
            Servlet servlet = new Servlet(); servlet.token = !denyToken; servlet.admin = denyToken;
            assertThrows(Exception.class, () -> servlet.getRecoveryInfo(null));
            assertEquals(0, servlet.reads); assertEquals(denyToken ? 0 : 1, servlet.roles);
        }
        assertArrayEquals(new String[] {KuraPermission.ADMIN}, GwtGatewayRecoveryService.class.getAnnotation(RequiredPermissions.class).value());
        assertEquals(1, GwtGatewayRecoveryService.class.getDeclaredMethods().length);
    }
    @Test void publicReadHasNoKeyJournalOrWriteAndFailureIsSanitized() throws Exception {
        Servlet servlet = new Servlet(); assertEquals(GatewayRecoveryProtocolTest.info().toString(), servlet.getRecoveryInfo(null));
        assertEquals(1, servlet.reads); servlet.fail = true;
        GwtKuraException error = assertThrows(GwtKuraException.class, () -> servlet.getRecoveryInfo(null));
        assertEquals(GwtKuraErrorCode.CONNECTION_FAILURE, error.getCode()); assertFalse(error.toString().contains("sensitive"));
    }
}
