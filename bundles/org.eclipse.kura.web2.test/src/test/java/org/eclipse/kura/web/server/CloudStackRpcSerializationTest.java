package org.eclipse.kura.web.server;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.eclipse.kura.web.shared.model.*;
import org.eclipse.kura.web.shared.service.GwtCloudConnectionService;
import org.junit.jupiter.api.Test;
import com.google.gwt.user.server.rpc.*;
class CloudStackRpcSerializationTest {
    @Test void actualProductionPoliciesSerializeCompleteMembershipAndRevisions()throws Exception{
        Path location=Path.of(GwtCloudConnectionService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isRegularFile(location));int checked=0;
        try(JarFile jar=new JarFile(location.toFile())){var entries=jar.entries();while(entries.hasMoreElements()){
            JarEntry entry=entries.nextElement();if(!entry.getName().endsWith(".gwt.rpc"))continue;
            SerializationPolicy policy;try(var input=jar.getInputStream(entry)){policy=SerializationPolicyLoader.loadFromStream(input,null);}
            if(!policy.shouldSerializeFields(GwtCloudStackConfiguration.class))continue;
            var dto=new GwtCloudStackConfiguration();dto.setFactoryPid("factory");dto.setRootPid("root");
            dto.setRevisions(Map.of("root","a".repeat(64),"hidden-native-member","b".repeat(64)));
            var member=new GwtConfigComponent();member.setComponentId("hidden-native-member");member.setParameters(List.of());dto.setConfigurations(List.of(member));
            String result=RPC.encodeResponseForSuccess(GwtCloudConnectionService.class.getMethod("getCloudStackForEditing",String.class,String.class),dto,policy);
            assertTrue(result.startsWith("//OK"));assertTrue(result.contains("hidden-native-member"));assertTrue(result.contains("b".repeat(64)));checked++;
        }}assertTrue(checked>0);
    }
}
