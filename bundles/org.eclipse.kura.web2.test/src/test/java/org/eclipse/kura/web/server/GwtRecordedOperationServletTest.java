/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.web.server.util.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtComponentService;
import org.junit.jupiter.api.Test;

class GwtRecordedOperationServletTest {
    static class Denied extends GwtComponentServiceImpl {
        int checks;
        @Override public void checkXSRFToken(GwtXSRFToken token)throws GwtKuraException {
            checks++;throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
    }
    @Test void allNewReadsAndWritesCheckXsrfBeforeLookingUpAnyProvider() {
        var servlet=new Denied();
        try(var operations=mockStatic(GwtConfigurationOperations.class);var components=mockStatic(GwtComponentServiceInternal.class)) {
            assertThrows(GwtKuraException.class,()->servlet.createFactoryComponentRecorded(null,"id","factory","pid","name","description"));
            assertThrows(GwtKuraException.class,()->servlet.deleteFactoryConfigurationRecorded(null,"id","pid","revision"));
            assertThrows(GwtKuraException.class,()->servlet.getConfigurationOperationReceipt(null,"id"));
            assertThrows(GwtKuraException.class,()->servlet.inspectConfigurationOperation(null,"id"));
            assertThrows(GwtKuraException.class,()->servlet.cancelUnreservedConfigurationOperation(null,"id"));
            assertEquals(5,servlet.checks);operations.verifyNoInteractions();components.verifyNoInteractions();
        }
    }
    @Test void newEndpointsRetainTheAdminInterfaceRequirementWithoutAPermissionOverride() {
        var required=GwtComponentService.class.getAnnotation(RequiredPermissions.class);
        assertArrayEquals(new String[]{KuraPermission.ADMIN},required.value());
        var names=Set.of("createFactoryComponentRecorded","deleteFactoryConfigurationRecorded",
                "getConfigurationOperationReceipt","inspectConfigurationOperation","cancelUnreservedConfigurationOperation");
        int found=0;
        for(var method:GwtComponentService.class.getMethods())if(names.contains(method.getName())) {
            assertNull(method.getAnnotation(RequiredPermissions.class));found++;
        }
        assertEquals(5,found);
    }
}
