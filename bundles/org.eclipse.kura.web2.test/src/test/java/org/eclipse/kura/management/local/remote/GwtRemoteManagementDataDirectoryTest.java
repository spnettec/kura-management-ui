/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.GwtRemoteManagementServiceImpl;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GwtRemoteManagementDataDirectoryTest {
    @TempDir Path temporary;
    private String previousData;

    @BeforeEach
    void saveLegacyProperty() {
        this.previousData=System.getProperty("kura.data");
        System.clearProperty("kura.data");
    }

    @AfterEach
    void restoreLegacyProperty() {
        if (this.previousData==null) { System.clearProperty("kura.data"); }
        else { System.setProperty("kura.data",this.previousData); }
    }

    @Test
    void installedSystemServiceCreatesIdentityWithoutJvmOverrideOrAgentConnection() throws Exception {
        Path data=this.temporary.resolve("configured-core-data");
        Files.createDirectory(data);
        Servlet servlet=new Servlet(data.toString());
        String id=UUID.randomUUID().toString();
        servlet.prepareIdentity(null,id,"data-directory-fixture");
        Path request=data.resolve("management-enrollment").resolve(id);
        assertTrue(Files.readString(request.resolve("request.pem")).startsWith("-----BEGIN CERTIFICATE REQUEST-----"));
        assertTrue(Files.size(request.resolve("private.pk8"))>0);
        assertEquals("data-directory-fixture",Files.readString(request.resolve("gateway.id")));
        assertEquals(1,servlet.identities().list().size());
        assertTrue(servlet.renewals().list().isEmpty());
        assertFalse(Files.exists(data.resolve("management-renewals")));
    }

    @Test
    void matchingLegacyOverrideRetainsTheSameIdentity() throws Exception {
        Path data=this.temporary.resolve("same-data");
        Files.createDirectory(data);
        Servlet servlet=new Servlet(data.toString());
        String id=UUID.randomUUID().toString();
        servlet.prepareIdentity(null,id,"same-fixture");
        Path key=data.resolve("management-enrollment").resolve(id).resolve("private.pk8");
        byte[] before=Files.readAllBytes(key);
        System.setProperty("kura.data",data.toString());
        assertEquals(id,servlet.identities().list().get(0).getRequestId());
        org.junit.jupiter.api.Assertions.assertArrayEquals(before,Files.readAllBytes(key));
    }

    @Test
    void conflictingLegacyRootCannotMoveOrReplaceRetainedMaterial() throws Exception {
        Path original=this.temporary.resolve("old-data");Files.createDirectory(original);
        Path retained=original.resolve("retained-private");Files.writeString(retained,"retained");
        Path configured=this.temporary.resolve("new-data");
        System.setProperty("kura.data",original.toString());
        Servlet servlet=new Servlet(configured.toString());
        assertThrows(GwtKuraException.class,()->servlet.prepareIdentity(null,UUID.randomUUID().toString(),"fixture"));
        assertThrows(IllegalStateException.class,()->servlet.renewals());
        assertFalse(Files.exists(configured));
        assertEquals("retained",Files.readString(retained));
    }

    @Test
    void missingOrRelativeSystemDirectoryNeverFallsBackToAPropertyOrWorkingDirectory() throws Exception {
        Path legacy=this.temporary.resolve("legacy");System.setProperty("kura.data",legacy.toString());
        assertThrows(GwtKuraException.class,()->new Servlet(null).prepareIdentity(null,UUID.randomUUID().toString(),"fixture"));
        assertThrows(GwtKuraException.class,()->new Servlet("relative-data").prepareIdentity(null,UUID.randomUUID().toString(),"fixture"));
        assertFalse(Files.exists(legacy));
    }

    private static final class Servlet extends GwtRemoteManagementServiceImpl {
        private static final long serialVersionUID=1L;
        private final SystemService system=mock(SystemService.class);
        Servlet(String data) { when(this.system.getKuraDataDirectory()).thenReturn(data); }
        @Override protected SystemService systemService() { return this.system; }
        @Override protected boolean agentInstalled() { return true; }
        @Override public void checkXSRFToken(GwtXSRFToken token) { }
        @Override protected org.eclipse.kura.management.RemoteManagementService remoteService() {
            throw new AssertionError("CSR and local history cannot depend on a running agent");
        }
        RemoteIdentityStore identities() throws Exception { return identityStore(); }
        RemoteRenewalJournal renewals() throws Exception { return renewalJournal(); }
    }
}
