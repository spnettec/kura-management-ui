// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Dictionary;
import java.util.Hashtable;

import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.wireadmin.Wire;
import org.osgi.service.wireadmin.WireAdminEvent;
import org.osgi.service.wireadmin.WireAdminListener;

class WireActivityTest {
    @Test void onlyTracedLinksAndOnlyWhileSubscribed() {
        var ctx = mock(BundleContext.class);
        var reg = mock(ServiceRegistration.class);
        doReturn(reg).when(ctx).registerService(eq(WireAdminListener.class),any(WireAdminListener.class),any(Dictionary.class));
        var a = new WireActivity(ctx);
        var first = a.subscribe(null);
        var second = a.subscribe(null);
        var wire = mock(Wire.class);
        var props = new Hashtable<String,Object>();
        doReturn(props).when(wire).getProperties();
        assertNull(WireActivity.Link.from(wire));
        props.put("emitter.kura.service.pid","src");
        props.put("receiver.kura.service.pid","dst");
        props.put("emitter.port",1);
        props.put("receiver.port",0);
        var event = mock(WireAdminEvent.class);
        when(event.getWire()).thenReturn(wire);
        when(event.getType()).thenReturn(WireAdminEvent.WIRE_CREATED, WireAdminEvent.WIRE_TRACE);
        a.wireAdminEvent(event);
        a.wireAdminEvent(event);
        a.wireAdminEvent(event);
        props.put("receiver.port",2);
        a.wireAdminEvent(event);
        var batch = first.drain();
        assertEquals(batch, second.drain());
        assertEquals(2,batch.pulses().size());
        assertEquals(new WireActivity.Pulse(new WireActivity.Link("src",1,"dst",0),2), batch.pulses().get(0));
        assertEquals(3L,a.status().get("received"));
        a.unsubscribe(first);
        verify(reg,never()).unregister();
        a.unsubscribe(second);
        verify(reg).unregister();
        assertThrows(IOException.class, () -> a.stream(new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException(); }
        }, null));
        assertEquals(0,a.status().get("subscribers"));
        assertEquals(false,a.status().get("listening"));
    }

    @Test void onlyOneRenewalCanClaimTheSameQueueAndExpiredClientsAreReleased() {
        var ctx = mock(BundleContext.class);
        var reg = mock(ServiceRegistration.class);
        doReturn(reg).when(ctx).registerService(eq(WireAdminListener.class),any(WireAdminListener.class),any(Dictionary.class));
        var a = new WireActivity(ctx);
        var first = a.subscribe(null);
        String id = a.handoff(first);
        first.offer(new WireActivity.Link("src",1,"dst",0));
        var resumed = a.subscribe(id);
        assertSame(first,resumed);
        assertEquals(1,resumed.drain().pulses().size());
        a.expire(id);
        assertEquals(1,a.status().get("subscribers"));
        var other = a.subscribe(id);
        assertNotSame(first,other);
        a.unsubscribe(other);
        a.expire(a.handoff(resumed));
        assertEquals(0,a.status().get("subscribers"));
        verify(reg).unregister();
    }

    @Test void remoteCursorRenewsOnlyItsOwnSubscriptionAndDrainsOnce() {
        var ctx = mock(BundleContext.class);
        var reg = mock(ServiceRegistration.class);
        doReturn(reg).when(ctx).registerService(eq(WireAdminListener.class),any(WireAdminListener.class),any(Dictionary.class));
        var a = new WireActivity(ctx);
        var first = a.remote("");
        var local = a.subscribe(null);
        var wire = mock(Wire.class);
        var props = new Hashtable<String,Object>();
        props.put("emitter.kura.service.pid","src");
        props.put("receiver.kura.service.pid","dst");
        props.put("emitter.port",0);
        props.put("receiver.port",0);
        doReturn(props).when(wire).getProperties();
        var event = mock(WireAdminEvent.class);
        when(event.getWire()).thenReturn(wire);
        when(event.getType()).thenReturn(WireAdminEvent.WIRE_TRACE);
        a.wireAdminEvent(event);
        var next = a.remote((String)first.get("cursor"));
        var batch = local.drain();
        assertEquals(1,batch.pulses().size());
        assertEquals(batch,next.get("batch"));
        var last = a.remote((String)next.get("cursor"));
        assertEquals(local.drain(), last.get("batch"));
        assertEquals(2,a.status().get("subscribers"));
        a.expire("remote:" + last.get("cursor"));
        assertEquals(1,a.status().get("subscribers"));
        a.unsubscribe(local);
        verify(reg).unregister();
    }

    @Test void boundedPerSubscriberAndCountersResetOnDrain() {
        var s = new WireActivity.Subscription();
        for (int i=0;i<4096;i++) { assertTrue(s.offer(new WireActivity.Link("e",0,"r",i))); }
        assertFalse(s.offer(new WireActivity.Link("e",0,"r",4096)));
        assertTrue(s.offer(new WireActivity.Link("e",0,"r",0)));
        var batch = s.drain();
        assertEquals(1,batch.dropped());
        assertEquals(2,batch.pulses().get(0).count());
        assertEquals(0,s.drain().dropped());
        assertTrue(s.drain().pulses().isEmpty());
    }
}
