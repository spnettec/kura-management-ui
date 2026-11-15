package org.eclipse.kura.web.server;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.eclipse.kura.net.firewall.transaction.*;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtNetworkService;

class GwtFirewallTransactionServiceTest {
    static class Servlet extends GwtNetworkServiceImpl {
        private static final long serialVersionUID=1L;
        FirewallTransactionService service; boolean tokenAccepted=true; int checks;
        Servlet(FirewallTransactionService service) { this.service=service; }
        @Override protected FirewallTransactionService firewallTransactions() { return this.service; }
        @Override public void checkXSRFToken(GwtXSRFToken token) throws GwtKuraException {
            this.checks++; if(!this.tokenAccepted)throw new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ACCESS);
        }
        void request(jakarta.servlet.http.HttpServletRequest request) { this.perThreadRequest=new ThreadLocal<>();this.perThreadRequest.set(request); }
    }
    String previous;
    @BeforeEach void setup() { previous=System.getProperty("kura.firewall.provider");System.clearProperty("kura.firewall.provider"); }
    @AfterEach void restore() { if(previous==null)System.clearProperty("kura.firewall.provider");else System.setProperty("kura.firewall.provider",previous); }
    static Map<String,Object> http(Servlet servlet) {
        var request=mock(jakarta.servlet.http.HttpServletRequest.class);var http=mock(jakarta.servlet.http.HttpSession.class);Map<String,Object> state=new HashMap<>();
        state.put(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue(),"network-admin");
        when(request.getSession(false)).thenReturn(http);when(http.getAttribute(anyString())).thenAnswer(c->state.get(c.getArgument(0)));
        doAnswer(c->{state.put(c.getArgument(0),c.getArgument(1));return null;}).when(http).setAttribute(anyString(),any());servlet.request(request);return state;
    }
    @Test void allMutationsAndEditReadCheckXsrfBeforeAnyProviderCall() {
        var service=mock(FirewallTransactionService.class);var servlet=new Servlet(service);servlet.tokenAccepted=false;
        assertThrows(GwtKuraException.class,()->servlet.findFirewallEdit(null));
        assertThrows(GwtKuraException.class,()->servlet.prepareFirewallTransaction(null,"id",new GwtFirewallChange()));
        assertThrows(GwtKuraException.class,()->servlet.confirmFirewallTransaction(null,"id"));
        assertThrows(GwtKuraException.class,()->servlet.rollbackFirewallTransaction(null,"id"));
        assertEquals(4,servlet.checks);verifyNoInteractions(service);
    }
    @Test void legacyProfileReturnsNoNewFeatureAndAgentProfileMissingServiceFailsClosed() throws Exception {
        var servlet=new Servlet(null);assertNull(servlet.findFirewallEdit(null));assertNull(servlet.findFirewallTransaction(null));
        System.setProperty("kura.firewall.provider","agent");assertThrows(GwtKuraException.class,()->servlet.findFirewallEdit(null));
    }
    @Test void originalVoidSettersCannotBypassTransactionSession() {
        var service=mock(FirewallTransactionService.class);var servlet=new Servlet(service);
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallOpenPorts(null,List.of()));
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallOpenPortsIPv6(null,List.of()));
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallPortForwards(null,List.of()));
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallPortForwardsIPv6(null,List.of()));
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallNATs(null,List.of()));
        assertThrows(GwtKuraException.class,()->servlet.updateDeviceFirewallNATsIPv6(null,List.of()));
        assertEquals(6,servlet.checks);verifyNoInteractions(service);
    }
    @Test void sessionIsRequiredAndUnknownOriginalDoesNotWrite() throws Exception {
        var service=mock(FirewallTransactionService.class);var servlet=new Servlet(service);
        assertThrows(GwtKuraException.class,()->servlet.findFirewallTransaction(null));
        http(servlet);assertEquals("UNKNOWN",servlet.findFirewallTransaction("never-arrived").getState());verifyNoInteractions(service);
    }
    @Test void missingAuthenticatedPrincipalCannotReadOrCreateOwnerState() throws Exception {
        var service=mock(FirewallTransactionService.class);var servlet=new Servlet(service);Map<String,Object> http=http(servlet);
        http.remove(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue());
        assertThrows(GwtKuraException.class,()->servlet.findFirewallTransaction("old-request"));verifyNoInteractions(service);
    }
    @Test void anotherPrincipalInTheSameHttpSessionReceivesDifferentOwnerState() throws Exception {
        var service=mock(FirewallTransactionService.class);var servlet=new Servlet(service);Map<String,Object> http=http(servlet);
        servlet.findFirewallTransaction("first-unknown");
        long first=http.keySet().stream().filter(k->k.startsWith(FirewallSession.class.getName())).count();assertEquals(1,first);
        http.put(org.eclipse.kura.web.session.Attributes.AUTORIZED_USER.getValue(),"other-network-admin");servlet.findFirewallTransaction("first-unknown");
        assertEquals(2,http.keySet().stream().filter(k->k.startsWith(FirewallSession.class.getName())).count());verifyNoInteractions(service);
    }
    @Test void networkAdminAndAuditContractsApplyWithoutBrowserSecrets() throws Exception {
        var permissions=GwtNetworkService.class.getAnnotation(RequiredPermissions.class);
        assertTrue(Arrays.asList(permissions.value()).contains(KuraPermission.NETWORK_ADMIN));
        for(String name:List.of("prepareFirewallTransaction","confirmFirewallTransaction","rollbackFirewallTransaction")) {
            var method=Arrays.stream(GwtNetworkService.class.getMethods()).filter(m->m.getName().equals(name)).findFirst().orElseThrow();assertNotNull(method.getAnnotation(Audit.class));
        }
        assertTrue(Arrays.stream(GwtFirewallChange.class.getDeclaredFields()).noneMatch(f->f.getName().toLowerCase().contains("token")||f.getName().toLowerCase().contains("owner")));
        assertTrue(Arrays.stream(GwtFirewallEdit.class.getDeclaredFields()).noneMatch(f->f.getName().toLowerCase().contains("token")||f.getName().toLowerCase().contains("owner")));
    }
}
