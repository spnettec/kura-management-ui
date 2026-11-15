/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt.State;
import org.junit.jupiter.api.Test;

public class ConfigurationOperationAssertions {
    public void dedicatedDomainSurvivesReloadAndCancellationWithoutChangingLegacyCodec() {
        var op=new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory",ConfigurationOperation.Domain.DRIVER_ASSET_V1);
        assertEquals("3\n"+id+"\nCREATE\nowned.pid\nowned.factory\n0\nDRIVER_ASSET_V1",op.encode());
        var restored=ConfigurationOperation.decode(op.encode());
        assertEquals(ConfigurationOperation.Domain.DRIVER_ASSET_V1,restored.domain());
        var cancelled=ConfigurationOperation.decode(restored.markCancellationIssued().encode());
        assertEquals(restored.domain(),cancelled.domain());
        assertFalse(cancelled.canRequestCancellation(receipt(State.NOT_FOUND,true)));
        for(String version:List.of("1","2")) {
            var legacy=ConfigurationOperation.decode(version+"\n"+id+"\nCREATE\nowned.pid\nowned.factory"+(version.equals("2")?"\n0":""));
            assertEquals(ConfigurationOperation.Domain.GENERIC,legacy.domain());
            assertEquals("2\n"+id+"\nCREATE\nowned.pid\nowned.factory\n0",legacy.encode());
        }
        for(String domain:List.of("GENERIC","DRIVER_ASSET_V2","","DRIVER_ASSET_V1\nextra"))
            assertThrows(IllegalArgumentException.class,()->ConfigurationOperation.decode(op.encode().replace("DRIVER_ASSET_V1",domain)));
    }
    public void onlyOriginalCommittedAndCurrentlyMatchingEvidenceResumesThePage() {
        for(boolean create:List.of(true,false)) {
            var op=new ConfigurationOperation(id,create?"CREATE":"DELETE","owned.pid",create?"owned.factory":"",ConfigurationOperation.Domain.DRIVER_ASSET_V1);
            for(State state:State.values()) {
                var r=receipt(state,create);r.setCurrentObservation(create?"CURRENT_INSTANCE_READY":"CURRENT_INSTANCE_ABSENT");
                assertEquals(state==State.CORE_COMMITTED,op.canContinueOriginalFlow(r,true),state.name());
                assertFalse(op.canContinueOriginalFlow(r,false));
                r.setScope(List.of("unrelated"));assertFalse(op.canContinueOriginalFlow(r,true));
            }
            var r=receipt(State.CORE_COMMITTED,create);
            assertFalse(op.canContinueOriginalFlow(r,true));
            r.setCurrentObservation(create?"CURRENT_INSTANCE_ABSENT":"CURRENT_INSTANCE_READY");
            assertFalse(op.canContinueOriginalFlow(r,true));
            assertFalse(op.canContinueOriginalFlow(null,true));
        }
    }
    String id="op-74e632af-1447-430a-9d78-fd513da24117";
    GwtConfigurationOperationReceipt receipt(State state,boolean create) {
        var r=new GwtConfigurationOperationReceipt();r.setOperationId(id);r.setState(state);
        if(state!=State.NOT_FOUND&&state!=State.CANCELLED) {
            r.setScope(Set.of("owned.pid"));
            if(create)r.setCreatedFactories(Map.of("owned.pid","owned.factory"));else r.setDeletedPids(Set.of("owned.pid"));
        }return r;
    }
    public void reloadCodecRetainsOnlyTheOriginalCorrelationAndNeverARequestPayload() {
        for(var op:List.of(new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory"),
                new ConfigurationOperation(id,"DELETE","owned.pid",""))) {
            var restored=ConfigurationOperation.decode(op.encode());assertEquals(op.encode(),restored.encode());
            assertEquals(id,restored.id());assertEquals("owned.pid",restored.pid());assertEquals(6,op.encode().split("\n",-1).length);
        }
    }
    public void unknownReservedRecoveredNotFoundAndCommitWithoutObservationNeverUnlock() {
        var op=new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory");
        for(State state:List.of(State.UNKNOWN,State.RESERVED,State.RECOVERED,State.NOT_FOUND,State.CORE_COMMITTED))
            assertFalse(op.canAcknowledge(receipt(state,true)),state.name());
    }
    public void currentObservationAndOriginalReceiptMetadataMustBothMatch() {
        var create=new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory");
        var delete=new ConfigurationOperation(id,"DELETE","owned.pid","");
        var r=receipt(State.CORE_COMMITTED,true);r.setCurrentObservation("CURRENT_INSTANCE_READY");assertTrue(create.canAcknowledge(r));
        assertFalse(delete.canAcknowledge(r));r.setOperationId("op-00000000-0000-0000-0000-000000000000");assertFalse(create.canAcknowledge(r));
        r=receipt(State.CORE_COMMITTED,false);r.setCurrentObservation("CURRENT_INSTANCE_ABSENT");assertTrue(delete.canAcknowledge(r));
        r.setCreatedFactories(Map.of("other","factory"));assertFalse(delete.canAcknowledge(r));
    }
    public void onlyMatchingRejectedOrEmptyCancelledEvidenceCanBeAcknowledgedWithoutInspection() {
        var op=new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory");
        assertTrue(op.canAcknowledge(receipt(State.REJECTED,true)));assertTrue(op.canAcknowledge(receipt(State.CANCELLED,true)));
        var cancelled=receipt(State.CANCELLED,true);cancelled.setDeletedPids(List.of("owned.pid"));assertFalse(op.canAcknowledge(cancelled));
        var rejected=receipt(State.REJECTED,true);rejected.setScope(List.of("unrelated"));assertFalse(op.canAcknowledge(rejected));
    }
    public void corruptionUnknownVersionControlCharactersAndAdditionalFieldsAreNotDiscardedOrAccepted() {
        for(String value:List.of("","2\n"+id+"\nDELETE\nowned.pid\n","1\n"+id+"\nDELETE\nowned.pid\n\npayload"))
            assertThrows(IllegalArgumentException.class,()->ConfigurationOperation.decode(value));
        assertThrows(IllegalArgumentException.class,()->new ConfigurationOperation(id,"CREATE","owned\npid","factory"));
        assertThrows(IllegalArgumentException.class,()->new ConfigurationOperation(id,"DELETE","owned.pid","unexpected.factory"));
    }
    public void legacyReferenceSurvivesUpgradeAndCancellationDispatchCannotRepeatAfterReload() {
        var legacy=ConfigurationOperation.decode("1\n"+id+"\nCREATE\nowned.pid\nowned.factory");
        var missing=receipt(State.NOT_FOUND,true);assertTrue(legacy.canRequestCancellation(missing));
        var sent=legacy.markCancellationIssued();assertFalse(sent.canRequestCancellation(missing));
        var reloaded=ConfigurationOperation.decode(sent.encode());assertFalse(reloaded.canRequestCancellation(missing));
        assertThrows(IllegalStateException.class,reloaded::markCancellationIssued);
        assertTrue(reloaded.canAcknowledge(receipt(State.CANCELLED,true)));
    }
    public void recoveredAcceptanceIsSeparateFromOriginalSuccessAndRequiresCurrentEvidence() {
        var op=new ConfigurationOperation(id,"CREATE","owned.pid","owned.factory");
        var recovered=receipt(State.RECOVERED,true);
        assertFalse(op.canAcknowledgeRecovered(recovered));
        recovered.setCurrentObservation("CURRENT_INSTANCE_READY");
        assertFalse(op.canAcknowledge(recovered));
        assertTrue(op.canAcknowledgeRecovered(recovered));
        recovered.setCreatedFactories(Map.of("owned.pid","other.factory"));
        assertFalse(op.canAcknowledgeRecovered(recovered));
        for(State state:List.of(State.UNKNOWN,State.RESERVED,State.CORE_COMMITTED,State.REJECTED,State.CANCELLED,State.NOT_FOUND)) {
            var other=receipt(state,true);other.setCurrentObservation("CURRENT_INSTANCE_READY");
            assertFalse(op.canAcknowledgeRecovered(other));
        }
    }
    public void recoveredDeletionNeedsCurrentAbsenceAndNeverBecomesOriginalSuccess() {
        var op=new ConfigurationOperation(id,"DELETE","owned.pid","");
        var recovered=receipt(State.RECOVERED,false);
        recovered.setCurrentObservation("CURRENT_INSTANCE_READY");assertFalse(op.canAcknowledgeRecovered(recovered));
        recovered.setCurrentObservation("CURRENT_INSTANCE_ABSENT");assertTrue(op.canAcknowledgeRecovered(recovered));
        assertFalse(op.canAcknowledge(recovered));
        recovered.setScope(List.of("unrelated"));assertFalse(op.canAcknowledgeRecovered(recovered));
    }

}
