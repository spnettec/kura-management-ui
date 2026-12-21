/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.SslResource.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

class SslResourceTest {
    private static final String ID = target("SSLKeystore");
    private static final Choices CHOICES = new Choices(Set.of("ssl"),Set.of("main"),Map.of(ID,"SSLKeystore"),
            Set.of("TLSv1.2","TLSv1.3"), Set.of("ONE","TWO"),
            Map.of("TLSv1.2",Set.of("ONE"),"TLSv1.3",Set.of("TWO")));
    private static JsonObject form() {
        var fields = new Gson().toJsonTree(DEFAULTS).getAsJsonObject();
        fields.addProperty(KEY,ID);
        return fields;
    }

    @Test void projectOnlyKnownPropertiesAndKeepOriginalTypes() {
        var safe = settings(Map.of(HOST,false, CHECK,true,"store.password","unrelated","file","unused"));
        assertEquals(DEFAULTS.keySet(),safe.keySet());
        assertEquals(false,safe.get(HOST));
        assertEquals(true,safe.get(CHECK));
        assertThrows(ChangePlan.Invalid.class,() -> settings(Map.of(HOST,"true")));
        assertEquals("(kura.service.pid=Store\\(a\\)\\*\\\\)",target("Store(a)*\\"));
    }

    @Test void changedBindingsMustResolveToAnActualStoreButAnUnchangedSelectorIsPreserved() {
        var values = form();
        var created = changes(values,Map.of(),CHOICES);
        assertEquals(DEFAULTS.size(),created.size());
        assertEquals(UNBOUND,created.get(TRUST));
        assertEquals(ID,created.get(KEY));
        assertTrue(changes(values,created,CHOICES).isEmpty());
        var old = new TreeMap<>(created);
        old.put(TRUST,"(old.filter=value)");
        values.addProperty(TRUST,"(old.filter=value)");
        values.addProperty(HOST,false);
        assertEquals(Map.of(HOST,false),changes(values,old,CHOICES));
        assertThrows(ChangePlan.Invalid.class,() -> changes(values,created,CHOICES));
        values.addProperty(KEY,UNBOUND);
        assertThrows(ChangePlan.Invalid.class,() -> changes(values,Map.of(),CHOICES));
    }

    @Test void rejectUnknownOrMissingFieldsCoercionsAndUnreviewedChanges() {
        var invalid = form();
        invalid.addProperty("extra","x");
        assertThrows(ChangePlan.Invalid.class,() -> changes(invalid,Map.of(),CHOICES));
        invalid.remove("extra");
        invalid.remove(KEY);
        assertThrows(ChangePlan.Invalid.class,() -> changes(invalid,Map.of(),CHOICES));
        for (var invalidValue : Map.of(HOST,"true",PROTOCOL,"unsupported",KEY,"(kura.service.pid=*)",MODE,"bad",
                CIPHERS,"ONE,ONE",CHECK,"true").entrySet()) {
            var fields = form();
            fields.addProperty(invalidValue.getKey(),invalidValue.getValue());
            assertThrows(ChangePlan.Invalid.class,() -> changes(fields,Map.of(),CHOICES));
        }
    }

    @Test void requireCommonEnabledCipherOnlyWhenChangingProtocolOrSuites() {
        var values = form();
        values.addProperty(CIPHERS,"ONE , TWO");
        assertEquals("ONE,TWO",changes(values,Map.of(),CHOICES).get(CIPHERS));
        values.addProperty(CIPHERS,"TWO");
        assertEquals("CIPHER_PROTOCOL_MISMATCH",assertThrows(ChangePlan.Invalid.class,
                () -> changes(values,Map.of(),CHOICES)).code);
        values.addProperty(PROTOCOL,"TLSv1.3");
        var base = changes(values,Map.of(),CHOICES);
        assertEquals("TWO",base.get(CIPHERS));
        values.addProperty(PROTOCOL,"TLSv1.2");
        assertThrows(ChangePlan.Invalid.class,() -> changes(values,base,CHOICES));
        values.addProperty(CIPHERS,"");
        assertEquals("",changes(values,base,CHOICES).get(CIPHERS));
    }
}
