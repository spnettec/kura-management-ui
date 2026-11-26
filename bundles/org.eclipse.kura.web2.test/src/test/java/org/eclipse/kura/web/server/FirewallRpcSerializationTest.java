package org.eclipse.kura.web.server;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import com.google.gwt.user.server.rpc.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtNetworkService;

class FirewallRpcSerializationTest {
    @Test void everyProductionFirewallPolicyAcceptsBothRequestDtosAndSafeResponseShapes() throws Exception {
        Path location=Path.of(GwtNetworkService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isRegularFile(location),"Run against the completed production web2 JAR");
        int checked=0;
        try(JarFile jar=new JarFile(location.toFile())) {
            var entries=jar.entries();while(entries.hasMoreElements()) {
                JarEntry entry=entries.nextElement();if(!entry.getName().endsWith(".gwt.rpc"))continue;
                var failures=new ArrayList<ClassNotFoundException>();SerializationPolicy policy;
                try(var in=jar.getInputStream(entry)){policy=SerializationPolicyLoader.loadFromStream(in,failures);}
                if(!policy.shouldDeserializeFields(GwtFirewallChange.class))continue;
                assertTrue(policy.shouldSerializeFields(GwtFirewallEdit.class));
                assertTrue(policy.shouldDeserializeFields(GwtFirewallNatEntry.class));
                GwtFirewallEdit edit=new GwtFirewallEdit();edit.setEditId("opaque-edit-id");edit.setRevision("9007199254740993");edit.setProjectable(true);edit.setWritable(true);
                GwtFirewallNatEntry nat=new GwtFirewallNatEntry();nat.setInInterface("lan0");nat.setOutInterface("wan0");nat.setProtocol(null);nat.setAgentRuleKey("0");nat.setMasquerade("yes");edit.setNat4(new ArrayList<>(List.of(nat)));
                var find=GwtNetworkService.class.getMethod("findFirewallEdit",GwtXSRFToken.class);
                String response=RPC.encodeResponseForSuccess(find,edit,policy);assertTrue(response.startsWith("//OK"));assertTrue(response.contains("9007199254740993"));
                GwtNetworkTransaction result=new GwtNetworkTransaction();result.set("id","transaction");result.set("state","UNKNOWN");result.set("requestId","original");result.set("controllable",false);result.set("canRollback",false);
                String status=RPC.encodeResponseForSuccess(GwtNetworkService.class.getMethod("findFirewallTransaction",String.class),result,policy);
                assertTrue(status.startsWith("//OK"));assertFalse(status.contains("confirmationToken"));assertFalse(status.contains("ownerKey"));checked++;
            }
        }
        assertTrue(checked>0,"Actual production serialization policies must cover the new RPCs");
    }
}
