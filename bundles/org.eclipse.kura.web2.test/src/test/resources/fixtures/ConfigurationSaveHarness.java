package fixture;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.function.Consumer;
import org.eclipse.kura.web.client.util.*;
import org.eclipse.kura.web.shared.model.*;
import com.google.gwt.user.client.rpc.AsyncCallback;

public class ConfigurationSaveHarness {
    static GwtConfigComponent view(String pid,String revision,String value) {
        GwtConfigComponent c=new GwtConfigComponent();c.setComponentId(pid);c.setConfigurationRevision(revision);
        GwtConfigParameter p=new GwtConfigParameter();p.setId("value");p.setValue(value);
        c.setParameters(new ArrayList<>(List.of(p)));return c;
    }
    static class Fixture implements ConfigurationSave.Backend,ConfigurationSave.Observer {
        int writes,reads,acks,writeFailures,observationFailures;GwtConfigComponent submitted,ready;
        AsyncCallback<Void> writeCallback;
        Consumer<AsyncCallback<GwtConfigComponent>> readAction;
        TreeMap<Long,Deque<Runnable>> delayed=new TreeMap<>();long clock;
        @Override public void write(GwtConfigComponent c,AsyncCallback<Void> callback){writes++;submitted=c;writeCallback=callback;}
        @Override public void read(String pid,AsyncCallback<GwtConfigComponent> callback){assertEquals("owned",pid);reads++;readAction.accept(callback);}
        @Override public void acknowledged(){acks++;}
        @Override public void ready(GwtConfigComponent c){assertNull(ready);ready=c;}
        @Override public void observationFailed(Throwable failure){observationFailures++;}
        @Override public void writeFailed(Throwable failure){writeFailures++;}
        void start(GwtConfigComponent c){ConfigurationSave.submit(c,this,(millis,action)->delayed.computeIfAbsent(clock+millis,key->new ArrayDeque<>()).add(action),this);}
        void drain(){int budget=50;while(!delayed.isEmpty()){assertTrue(budget-->0);var entry=delayed.firstEntry();clock=entry.getKey();Runnable action=entry.getValue().remove();if(entry.getValue().isEmpty())delayed.remove(entry.getKey());action.run();}}
    }
    public static void serverValuesAndTokenAreAdoptedTogether() {
        Fixture f=new Fixture();GwtConfigComponent observed=view("owned","b".repeat(64),"server-normalized");
        f.readAction=callback->callback.onSuccess(observed);f.start(view("owned","a".repeat(64),"submitted"));
        f.writeCallback.onSuccess(null);assertEquals(1,f.writes);assertEquals(1,f.reads);assertEquals(1,f.acks);
        assertEquals("b".repeat(64),f.ready.getConfigurationRevision());assertEquals("server-normalized",f.ready.getParameter("value").getValue());
        f.ready.getParameter("value").setValue("edited");assertEquals("server-normalized",observed.getParameter("value").getValue());
    }
    public static void acknowledgedReadFailureNeverReplaysOrBecomesWriteFailure() {
        Fixture f=new Fixture();f.readAction=callback->callback.onFailure(new IllegalStateException("not ready"));
        f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
        assertEquals(1,f.writes);assertEquals(5,f.reads);assertEquals(1,f.acks);assertEquals(1,f.observationFailures);
        assertEquals(0,f.writeFailures);assertNull(f.ready);
    }
    public static void transientObservationRetriesOnlyReads() {
        Fixture f=new Fixture();f.readAction=callback->{if(f.reads<3)callback.onFailure(new IllegalStateException("transition"));else callback.onSuccess(view("owned","b".repeat(64),"actual"));};
        f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
        assertEquals(1,f.writes);assertEquals(3,f.reads);assertNotNull(f.ready);assertEquals(0,f.observationFailures);
    }
    public static void failedWriteDoesNotReadOrRetry() {
        Fixture f=new Fixture();f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onFailure(new IllegalStateException("UNKNOWN"));
        f.writeCallback.onSuccess(null);f.writeCallback.onFailure(new IllegalStateException("duplicate callback"));
        assertEquals(1,f.writes);assertEquals(0,f.reads);assertEquals(1,f.writeFailures);assertEquals(0,f.acks);
    }
    public static void invalidOrForeignViewsCannotReceiveAnEditableToken() {
        for(boolean foreign:new boolean[]{false,true}){
            Fixture f=new Fixture();f.readAction=callback->callback.onSuccess(view(foreign?"foreign":"owned",foreign?"b".repeat(64):"invalid","actual"));
            f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
            assertNull(f.ready);assertEquals(5,f.reads);assertEquals(1,f.observationFailures);assertEquals(1,f.writes);
        }
    }
    public static void capturedIntentIsDetachedFromLaterFormEdits() {
        Fixture f=new Fixture();GwtConfigComponent original=view("owned","a".repeat(64),"first");f.start(original);
        original.setComponentId("changed");original.setConfigurationRevision("c".repeat(64));original.getParameter("value").setValue("later");
        assertEquals("owned",f.submitted.getComponentId());assertEquals("a".repeat(64),f.submitted.getConfigurationRevision());assertEquals("first",f.submitted.getParameter("value").getValue());
    }
    public static void duplicateAcknowledgementsAndReadCallbacksAreIgnored() {
        Fixture f=new Fixture();f.readAction=callback->{callback.onSuccess(view("owned","b".repeat(64),"actual"));callback.onFailure(new IllegalStateException("late"));callback.onSuccess(view("owned","c".repeat(64),"late"));};
        f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.writeCallback.onSuccess(null);f.writeCallback.onFailure(new IllegalStateException("late"));f.drain();
        assertEquals(1,f.acks);assertEquals(1,f.reads);assertEquals(0,f.writeFailures);assertEquals(0,f.observationFailures);assertEquals("b".repeat(64),f.ready.getConfigurationRevision());
    }
    public static void synchronousReadFailuresRemainBoundedObservationFailures() {
        Fixture f=new Fixture();f.readAction=callback->{throw new IllegalStateException("read failed");};f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
        assertEquals(5,f.reads);assertEquals(1,f.writes);assertEquals(1,f.observationFailures);assertEquals(0,f.writeFailures);
    }
    public static void secondSaveUsesObservedVersion() {
        Fixture first=new Fixture();first.readAction=c->c.onSuccess(view("owned","b".repeat(64),"normalized"));first.start(view("owned","a".repeat(64),"first"));first.writeCallback.onSuccess(null);
        Fixture second=new Fixture();GwtConfigComponent next=new GwtConfigComponent(first.ready);next.getParameter("value").setValue("second");second.start(next);
        assertEquals("b".repeat(64),second.submitted.getConfigurationRevision());assertEquals("second",second.submitted.getParameter("value").getValue());
    }
    public static void lifecycleVersionsMustMatchEveryRenderedPairedView() {
        GwtConfigComponent a=view("one","a".repeat(64),"one"),b=view("two","b".repeat(64),"two");Map<String,String> map=Map.of("one","a".repeat(64),"two","b".repeat(64));
        assertTrue(ConfigurationBaseline.matchesRevisions(map,List.of(a,b)));
        assertFalse(ConfigurationBaseline.matchesRevisions(map,List.of(a,a)));
        assertFalse(ConfigurationBaseline.matchesRevisions(map,List.of(a)));
        b.setConfigurationRevision("c".repeat(64));assertFalse(ConfigurationBaseline.matchesRevisions(map,List.of(a,b)));
    }
    public static void unansweredReadsMustTerminateWithoutReplayingTheAcknowledgedWrite() {
        Fixture f=new Fixture();f.readAction=callback->{};
        f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
        assertEquals(1,f.writes);assertEquals(5,f.reads);assertEquals(1,f.acks);
        assertEquals(1,f.observationFailures);assertEquals(0,f.writeFailures);assertNull(f.ready);
        assertEquals(10800,f.clock);
    }
    public static void aTimedOutReplyCannotReplaceAReadyBaseline() {
        Fixture f=new Fixture();List<AsyncCallback<GwtConfigComponent>> held=new ArrayList<>();
        f.readAction=callback->{if(f.reads==1)held.add(callback);else callback.onSuccess(view("owned","b".repeat(64),"fresh"));};
        f.start(view("owned","a".repeat(64),"submitted"));f.writeCallback.onSuccess(null);f.drain();
        assertEquals(1,f.writes);assertEquals(2,f.reads);assertEquals("fresh",f.ready.getParameter("value").getValue());
        assertFalse(ConfigurationSave.isReadPending(held.get(0)));
        held.get(0).onSuccess(view("owned","c".repeat(64),"late"));held.get(0).onFailure(new IllegalStateException("late failure"));
        assertEquals("b".repeat(64),f.ready.getConfigurationRevision());assertEquals(0,f.observationFailures);assertEquals(0,f.writeFailures);
    }
    public static void noObservationTimerCanDecideAnUnacknowledgedWrite() {
        Fixture f=new Fixture();f.start(view("owned","a".repeat(64),"submitted"));f.drain();
        assertEquals(1,f.writes);assertEquals(0,f.reads);assertEquals(0,f.acks);assertEquals(0,f.writeFailures);assertEquals(0,f.observationFailures);
        f.writeCallback.onFailure(new IllegalStateException("UNKNOWN"));f.drain();
        assertEquals(1,f.writeFailures);assertEquals(0,f.reads);assertEquals(1,f.writes);
    }
}
