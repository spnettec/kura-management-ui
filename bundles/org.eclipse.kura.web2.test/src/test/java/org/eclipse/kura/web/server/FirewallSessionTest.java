package org.eclipse.kura.web.server;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.eclipse.kura.net.*;
import org.eclipse.kura.net.firewall.*;
import org.eclipse.kura.net.firewall.transaction.*;
import org.eclipse.kura.web.shared.model.*;
import com.google.gson.*;

class FirewallSessionTest {
    FirewallTransactionService service;
    FirewallSession session;
    Map<String,Object> view;
    FirewallConfiguration four;
    FirewallConfiguration six;
    @BeforeEach void setup() throws Exception {
        service=mock(FirewallTransactionService.class);session=new FirewallSession();four=new FirewallConfiguration();six=new FirewallConfiguration();
        four.addConfig(FirewallOpenPortConfigIP4.builder().withPort(18080).withProtocol(NetProtocol.tcp)
            .withPermittedNetwork(new NetworkPair<>((IP4Address)IPAddress.parseHostAddress("0.0.0.0"),(short)0)).build());
        Map<String,Object> candidate=new LinkedHashMap<>();candidate.put("schemaVersion",3);
        candidate.put("ipv4",new LinkedHashMap<>(Map.of("inputPolicy","drop","forwardPolicy","drop","allowIcmp",true)));
        candidate.put("ipv6",new LinkedHashMap<>(Map.of("inputPolicy","drop","forwardPolicy","drop","allowIcmp",false)));
        candidate.put("input",new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("family","ipv4","protocol","tcp","ports",Map.of("first",18080,"last",18080))))));
        candidate.put("portForward",new ArrayList<>());candidate.put("nat",new ArrayList<>());
        view=new LinkedHashMap<>();view.put("revision",9007199254740993L);view.put("sourceDigest","a".repeat(64));view.put("projectable",true);view.put("writeEnabled",true);view.put("candidate",candidate);view.put("transaction",null);
        when(service.getFirewallSnapshot()).thenAnswer(c->new FirewallSnapshot(four,six,view));
        when(service.getFirewallView()).thenAnswer(c->view);
        when(service.prepareFirewallChange(anyString(),anyMap())).thenAnswer(c->receipt(c.getArgument(0),"WAIT_CONFIRM",true));
    }
    Map<String,Object> receipt(String request,String state,boolean token) {
        Map<String,Object> result=new LinkedHashMap<>(Map.of("requestId",request,"id","fw-original","state",state,"deadlineUnixMs",System.currentTimeMillis()+120000));
        if(token)result.put("confirmationToken","secret-token");return result;
    }
    GwtFirewallChange edit(GwtFirewallEdit base) {
        GwtFirewallChange change=new GwtFirewallChange();change.setEditId(base.getEditId());change.setCategory("open4");change.setOpen(base.getOpen4());return change;
    }
    @Test void countdownExistsOnlyWhileWaitingForConfirmation() throws Exception {
        for (String state : List.of("PREPARED", "APPLYING", "CONFIRMING", "COMMITTED", "ROLLING_BACK", "ROLLED_BACK", "RECOVERY_REQUIRED")) {
            view.put("transaction", receipt("historical", state, false));
            GwtNetworkTransaction result = session.read(service).getTransaction();
            assertEquals(0, result.getRemainingSeconds(), state);
            assertFalse(result.isControllable(), state);
        }
        view.put("transaction", receipt("historical", "WAIT_CONFIRM", false));
        assertTrue(session.read(service).getTransaction().getRemainingSeconds() > 0);
        // Original-outcome lookup and explicit actions use the same projection.
        view.put("transaction", null);
        GwtFirewallEdit base = session.read(service);
        session.prepare(service, "owner", edit(base));
        when(service.confirmFirewallChange(anyString(), anyString(), anyString()))
                .thenReturn(receipt("owner", "COMMITTED", false));
        assertEquals(0, session.action(service, "fw-original", true).getRemainingSeconds());
        when(service.getFirewallOutcome(anyString(), anyMap())).thenReturn(receipt("owner", "COMMITTED", false));
        assertEquals(0, session.current(service, "owner").getRemainingSeconds());
    }
    @SuppressWarnings("unchecked") @Test void natEditPreservesAutomaticPriorityNullableProtocolAndRuleProvenance() throws Exception {
        four.addConfig(new FirewallNatConfig("lan0","wan0","tcp",null,null,true,RuleType.GENERIC));
        four.addConfig(new FirewallAutoNatConfig("lan0","wan0",true));
        four.addConfig(new FirewallNatConfig("lan1","wan1",null,null,null,false,RuleType.IP_FORWARDING));
        Map<String,Object> candidate=(Map<String,Object>)view.get("candidate");
        Map<String,Object> first=new LinkedHashMap<>(Map.of("family","ipv4","inputInterface","lan0","outputInterface","wan0","protocol","tcp","masquerade",true,"automatic",false,"ruleType","GENERIC"));
        Map<String,Object> automatic=new LinkedHashMap<>(Map.of("family","ipv4","inputInterface","lan0","outputInterface","wan0","masquerade",true,"automatic",true));automatic.put("protocol",null);automatic.put("ruleType",null);
        Map<String,Object> last=new LinkedHashMap<>(Map.of("family","ipv4","inputInterface","lan1","outputInterface","wan1","masquerade",false,"automatic",false,"ruleType","IP_FORWARDING"));last.put("protocol",null);
        candidate.put("nat",new ArrayList<>(List.of(first,automatic,last)));
        GwtFirewallEdit base=session.read(service);GwtFirewallChange change=new GwtFirewallChange();change.setEditId(base.getEditId());change.setCategory("nat4");
        change.setNat(List.of(base.getNat4().get(1),base.getNat4().get(0))); // Modal edits may append a replacement DTO.
        session.prepare(service,"nat",change);
        verify(service).prepareFirewallChange(eq("nat"),argThat(c->{List<?> rules=(List<?>)((Map<?,?>)c.get("candidate")).get("nat");
            return rules.size()==3 && ((Map<?,?>)rules.get(1)).equals(automatic)
                && ((Map<?,?>)rules.get(0)).get("ruleType").equals("GENERIC")
                && ((Map<?,?>)rules.get(2)).get("ruleType").equals("IP_FORWARDING") && ((Map<?,?>)rules.get(2)).get("protocol")==null;
        }));
    }
    @Test void duplicateOriginalRowReferencesAreRejectedBeforeProviderCall() throws Exception {
        GwtFirewallEdit base=session.read(service);GwtFirewallChange change=edit(base);
        change.setOpen(List.of(base.getOpen4().get(0),base.getOpen4().get(0)));
        assertEquals("REJECTED",session.prepare(service,"duplicate",change).getState());verify(service,never()).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void eachDraftRetainsItsOwnRevisionEvenAfterAnotherRead() throws Exception {
        GwtFirewallEdit first=session.read(service);view.put("revision",9007199254740994L);session.read(service);
        session.prepare(service,"first",edit(first));
        verify(service).prepareFirewallChange(eq("first"),argThat(c->Long.valueOf(9007199254740993L).equals(c.get("expectedRevision"))));
    }
    @Test void consumedOldDraftCannotApplyAfterAnotherTransactionRollsBack() throws Exception {
        GwtFirewallEdit first=session.read(service),second=session.read(service);session.prepare(service,"first",edit(first));
        when(service.rollbackFirewallChange(anyString(),anyString(),anyString())).thenReturn(receipt("first","ROLLED_BACK",false));
        session.action(service,"fw-original",false);
        assertEquals("REJECTED",session.prepare(service,"second",edit(second)).getState());
        verify(service,times(1)).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void lostReplyRetainsOriginalChangeAndOnlyReadsOutcome() throws Exception {
        GwtFirewallEdit base=session.read(service);
        when(service.prepareFirewallChange(eq("lost"),anyMap())).thenThrow(new FirewallTransactionException("UNKNOWN","lost"));
        assertEquals("UNKNOWN",session.prepare(service,"lost",edit(base)).getState());
        when(service.getFirewallOutcome(eq("lost"),anyMap())).thenAnswer(c->{
            verify(service,times(1)).prepareFirewallChange(eq("lost"),eq(c.getArgument(1)));return receipt("lost","WAIT_CONFIRM",true);});
        GwtNetworkTransaction result=session.current(service,"lost");assertTrue(result.isControllable());
        String serialized=new Gson().toJson(result);assertFalse(serialized.contains("secret-token"));assertFalse(serialized.contains("ownerKey"));
        session.current(service,"lost");verify(service,times(1)).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void ambiguousConfirmationKeepsActionsClosedUntilTheOriginalOutcomeIsTerminal() throws Exception {
        checkAmbiguousAction(true, "COMMITTED");
    }

    @Test void ambiguousRollbackKeepsActionsClosedUntilTheOriginalOutcomeIsTerminal() throws Exception {
        checkAmbiguousAction(false, "ROLLED_BACK");
    }

    private void checkAmbiguousAction(boolean confirm, String terminal) throws Exception {
        String request = "original-change";
        session.prepare(service, request, edit(session.read(service)));
        FirewallTransactionException lost = new FirewallTransactionException("UNKNOWN", "action-call");
        if (confirm) {
            when(service.confirmFirewallChange(anyString(), anyString(), anyString())).thenThrow(lost);
        } else {
            when(service.rollbackFirewallChange(anyString(), anyString(), anyString())).thenThrow(lost);
        }
        assertEquals("UNKNOWN", session.action(service, "fw-original", confirm).getState());
        when(service.getFirewallOutcome(eq(request), anyMap()))
                .thenReturn(receipt(request, "WAIT_CONFIRM", true), receipt(request, "PREPARED", true),
                        receipt(request, terminal, false));
        for (int poll = 0; poll < 2; poll++) {
            GwtNetworkTransaction observed = session.current(service, request);
            assertEquals("UNKNOWN", observed.getState());
            assertFalse(observed.isControllable());
            assertEquals(Boolean.FALSE, observed.get("canRollback"));
            assertThrows(FirewallTransactionException.class, () -> session.action(service, "fw-original", true));
            assertThrows(FirewallTransactionException.class, () -> session.action(service, "fw-original", false));
        }
        assertEquals(terminal, session.current(service, request).getState());
        verify(service, times(1)).prepareFirewallChange(eq(request), anyMap());
        verify(service, times(confirm ? 1 : 0)).confirmFirewallChange(anyString(), anyString(), anyString());
        verify(service, times(confirm ? 0 : 1)).rollbackFirewallChange(anyString(), anyString(), anyString());
    }

    @Test void missingOriginalEvidenceRemainsUnknownAndBlocksNewWrites() throws Exception {
        GwtFirewallEdit base=session.read(service);when(service.prepareFirewallChange(anyString(),anyMap())).thenThrow(new FirewallTransactionException("UNKNOWN","lost"));
        session.prepare(service,"lost",edit(base));when(service.getFirewallOutcome(anyString(),anyMap())).thenThrow(new FirewallTransactionException("OUTCOME_UNKNOWN","read"));
        assertEquals("UNKNOWN",session.current(service,"lost").getState());assertFalse(session.read(service).isWritable());
        assertEquals("REJECTED",session.prepare(service,"new",edit(base)).getState());verify(service,times(1)).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void unrelatedOrMissingServerIntentDoesNotClearBrowserUncertainty() throws Exception {
        GwtNetworkTransaction result=session.current(service,"never-arrived");assertEquals("UNKNOWN",result.getState());assertFalse(result.isControllable());
        verify(service,never()).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void anotherHttpSessionCannotUseDraftOrConfirmationToken() throws Exception {
        GwtFirewallEdit base=session.read(service);FirewallSession other=new FirewallSession();
        assertEquals("REJECTED",other.prepare(service,"foreign",edit(base)).getState());
        session.prepare(service,"owner",edit(base));assertThrows(FirewallTransactionException.class,()->other.action(service,"fw-original",true));
        verify(service,never()).confirmFirewallChange(anyString(),anyString(),anyString());
    }
    @Test void otherTransactionCannotSupplyOutcomeOrUnblockUnknown() throws Exception {
        GwtFirewallEdit base=session.read(service);session.prepare(service,"owner",edit(base));
        when(service.getFirewallOutcome(anyString(),anyMap())).thenReturn(receipt("other","COMMITTED",true));
        assertEquals("UNKNOWN",session.current(service,"owner").getState());assertFalse(session.read(service).isWritable());
    }
    @Test void lostConfirmReplyDoesNotRepeatConfirm() throws Exception {
        GwtFirewallEdit base=session.read(service);session.prepare(service,"owner",edit(base));
        when(service.confirmFirewallChange(anyString(),anyString(),anyString())).thenThrow(new FirewallTransactionException("UNKNOWN","confirm"));
        assertEquals("UNKNOWN",session.action(service,"fw-original",true).getState());
        assertThrows(FirewallTransactionException.class,()->session.action(service,"fw-original",true));
        when(service.getFirewallOutcome(anyString(),anyMap())).thenReturn(receipt("owner","COMMITTED",true));
        assertEquals("COMMITTED",session.current(service,"owner").getState());verify(service,times(1)).confirmFirewallChange(anyString(),anyString(),anyString());
    }
    @Test void defaultOffAndUnprojectableViewsNeverSupplyWritableEmptyRules() throws Exception {
        view.put("writeEnabled",false);GwtFirewallEdit base=session.read(service);assertFalse(base.isWritable());
        assertEquals("REJECTED",session.prepare(service,"off",edit(base)).getState());
        view.put("projectable",false);view.put("candidate",null);GwtFirewallEdit missing=session.read(service);assertFalse(missing.isProjectable());assertFalse(missing.isWritable());
        verify(service,never()).prepareFirewallChange(anyString(),anyMap());
    }
    @Test void policyEditPreservesBothFamiliesRuleLists() throws Exception {
        GwtFirewallEdit base=session.read(service);GwtFirewallChange change=new GwtFirewallChange();change.setEditId(base.getEditId());change.setCategory("policies");
        change.setInput4("accept");change.setForwardPolicy4("drop");change.setInput6("drop");change.setForwardPolicy6("accept");change.setIcmp6(true);
        session.prepare(service,"policies",change);
        verify(service).prepareFirewallChange(eq("policies"),argThat(c->{Map<?,?> v=(Map<?,?>)c.get("candidate");return ((List<?>)v.get("input")).size()==1 && ((Map<?,?>)v.get("ipv6")).get("forwardPolicy").equals("accept");}));
    }
    @Test void knownInputRejectionCanBeCorrectedWithoutBeingLabeledUnknown() throws Exception {
        GwtFirewallEdit base=session.read(service);when(service.prepareFirewallChange(anyString(),anyMap())).thenThrow(new FirewallTransactionException("INVALID_ARGUMENT","bad"));
        assertEquals("REJECTED",session.prepare(service,"bad",edit(base)).getState());assertEquals("REJECTED",session.current(service,"bad").getState());assertTrue(session.read(service).isWritable());
        verify(service,never()).getFirewallOutcome(anyString(),anyMap());
    }
    @Test void oversizedOrMixedCategoryInputNeverReachesProvider() throws Exception {
        GwtFirewallEdit base=session.read(service);GwtFirewallChange mixed=edit(base);mixed.setNat(List.of());
        assertEquals("REJECTED",session.prepare(service,"mixed",mixed).getState());
        GwtFirewallChange tooBig=edit(base);tooBig.setOpen(Collections.nCopies(257,base.getOpen4().get(0)));
        assertEquals("REJECTED",session.prepare(service,"large",tooBig).getState());verify(service,never()).prepareFirewallChange(anyString(),anyMap());
    }
    @SuppressWarnings("unchecked") private void exactCandidate() {
        Map<String,Object> candidate=(Map<String,Object>)view.get("candidate");candidate.put("schemaVersion",4);
        ((Map<String,Object>)candidate.get("ipv4")).put("outputPolicy","drop");((Map<String,Object>)candidate.get("ipv6")).put("outputPolicy","accept");
    }
    @Test void v4RuleEditsRetainBothOutputPoliciesAndOriginalSchema() throws Exception {
        exactCandidate();GwtFirewallEdit base=session.read(service);assertEquals("drop",base.getOutputPolicy4());assertEquals("accept",base.getOutputPolicy6());
        session.prepare(service,"v4-rule",edit(base));verify(service).prepareFirewallChange(eq("v4-rule"),argThat(c->{Map<?,?> value=(Map<?,?>)c.get("candidate");return value.get("schemaVersion").equals(4)&&((Map<?,?>)value.get("ipv4")).get("outputPolicy").equals("drop")&&((Map<?,?>)value.get("ipv6")).get("outputPolicy").equals("accept");}));
    }
    @Test void v4PolicyEditsRequireExplicitOutputsAndCannotDowngradeTheConfirmedSchema() throws Exception {
        exactCandidate();GwtFirewallEdit base=session.read(service);GwtFirewallChange change=new GwtFirewallChange();change.setEditId(base.getEditId());change.setCategory("policies");change.setInput4("accept");change.setForwardPolicy4("drop");change.setInput6("drop");change.setForwardPolicy6("drop");
        assertEquals("REJECTED",session.prepare(service,"missing-output",change).getState());verify(service,never()).prepareFirewallChange(anyString(),anyMap());
        change.setOutputPolicy4("accept");change.setOutputPolicy6("drop");session.prepare(service,"exact-policies",change);verify(service).prepareFirewallChange(eq("exact-policies"),argThat(c->{Map<?,?> value=(Map<?,?>)c.get("candidate");return value.get("schemaVersion").equals(4)&&((Map<?,?>)value.get("ipv4")).get("outputPolicy").equals("accept")&&((Map<?,?>)value.get("ipv6")).get("outputPolicy").equals("drop");}));
    }
    @Test void legacyPolicyDraftCannotAcquireAnOutputPolicyThroughTheNewDto() throws Exception {
        GwtFirewallEdit base=session.read(service);assertNull(base.getOutputPolicy4());GwtFirewallChange change=new GwtFirewallChange();change.setEditId(base.getEditId());change.setCategory("policies");change.setInput4("accept");change.setForwardPolicy4("drop");change.setInput6("drop");change.setForwardPolicy6("drop");change.setOutputPolicy4("drop");
        assertEquals("REJECTED",session.prepare(service,"legacy-output",change).getState());verify(service,never()).prepareFirewallChange(anyString(),anyMap());
    }

}
