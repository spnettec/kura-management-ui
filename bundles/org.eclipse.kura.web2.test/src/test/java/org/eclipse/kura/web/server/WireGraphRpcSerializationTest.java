/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtWireGraphService;
import org.junit.jupiter.api.Test;
import com.google.gwt.user.server.rpc.*;

class WireGraphRpcSerializationTest {
    @Test void productionWirePoliciesCarryCompleteRevisionMapsIncludingRemovedComponents() throws Exception {
        Path location=Path.of(GwtWireGraphService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isRegularFile(location),"Run against the completed production web2 JAR");
        int checked=0;
        try(JarFile jar=new JarFile(location.toFile())) {
            var entries=jar.entries();while(entries.hasMoreElements()) {
                JarEntry entry=entries.nextElement();if(!entry.getName().endsWith(".gwt.rpc"))continue;
                SerializationPolicy policy;
                try(var input=jar.getInputStream(entry)){policy=SerializationPolicyLoader.loadFromStream(input,null);}
                if(!policy.shouldDeserializeFields(GwtWireGraphConfiguration.class))continue;
                assertTrue(policy.shouldSerializeFields(GwtWireGraphConfiguration.class));
                var graph=new GwtWireGraphConfiguration();graph.setWireComponentConfigurations(new ArrayList<>());
                graph.setWires(new ArrayList<>());graph.setAdditionalConfigurations(new ArrayList<>());graph.setAllActivePids(new ArrayList<>());
                String token="a".repeat(64);graph.setConfigurationRevisions(Map.of("removed-component",token,"graph-service",token));
                String response=RPC.encodeResponseForSuccess(GwtWireGraphService.class.getMethod("getWiresConfiguration",GwtXSRFToken.class),graph,policy);
                assertTrue(response.startsWith("//OK"));assertTrue(response.contains("removed-component"));assertTrue(response.contains(token));
                String initial=RPC.encodeResponseForSuccess(GwtWireGraphService.class.getMethod("getWireGraph",GwtXSRFToken.class),
                        new GwtWireGraph(new GwtWireComposerStaticInfo(),graph),policy);
                assertTrue(initial.startsWith("//OK"));assertTrue(initial.contains("removed-component"));checked++;
            }
        }
        assertTrue(checked>0,"Actual production WireGraph serialization policies must be checked");
    }
}
