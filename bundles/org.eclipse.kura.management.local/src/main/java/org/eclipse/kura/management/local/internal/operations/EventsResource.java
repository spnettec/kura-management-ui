// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;
import java.util.*;
import org.eclipse.kura.identity.IdentityService;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;

/** Exact EventAdmin topics in events.xml. No subscriptions to arbitrary application data. */
@Path("/local/v1/events")
@Produces(MediaType.APPLICATION_JSON)
public final class EventsResource implements EventHandler {
    IdentityService identities;
    static final int CAPACITY = 256;
    private final String generation = UUID.randomUUID().toString();
    private final Deque<Item> history = new ArrayDeque<>();
    private long sequence;

    record Item(long id,long timestamp,String topic,Map<String,String> fields) {}
    record Batch(String generation,long latest,boolean gap,List<Item> events) {}

    @Override public void handleEvent(Event event) {
        // EventAdmin can deliver framework objects and arbitrary configuration dictionaries.
        // Publish only bounded public identifiers. Never stringify a bundle, credential or whole payload.
        Map<String,String> fields = new TreeMap<>();
        for (String key : List.of("bundle.id","bundle.symbolicName","bundle.version","timestamp","pid","service.pid",
                "kura.service.pid","service.factoryPid","name","version","package.name","package.version","containerName",
                "role.name","cloudServicePid","cloudConnectionPid","cloudEndpointPid","status","state","topicName",
                "org.osgi.service.useradmin.role.name","org.eclipse.kura.cloud.CloudService.PID")) {
            Object value = event.getProperty(key);
            if (value instanceof String s && s.length() <= 256 || value instanceof Number || value instanceof Boolean) {
                fields.put(key,String.valueOf(value));
            }
        }
        synchronized (this) {
            if (history.size() == CAPACITY) history.removeLast();
            history.addFirst(new Item(++sequence,System.currentTimeMillis(),event.getTopic(),fields));
        }
    }

    synchronized Batch page(String epoch, Long after) {
        require((epoch == null) == (after == null));
        boolean gap = false;
        if (after != null) {
            require(after >= 0);
            gap = !generation.equals(epoch) || after < sequence - history.size() || after > sequence;
        }
        long cut = gap || after == null ? 0 : after;
        return new Batch(generation,sequence,gap,history.stream().filter(row -> row.id() > cut).toList());
    }

    @GET
    public Response events(@Context HttpServletRequest req,@Context SecurityContext sec,
            @QueryParam("generation") String epoch,@QueryParam("after") Long after) {
        return run(req,sec,identities,ADMIN,null,user -> page(epoch,after));
    }
}
