/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.Test;

class GwtServerUtilCollectionTest {
    @Test void legacyScalarDefaultsAndSecretContainerFlagsRemainDistinct() {
        AD legacy = mock(AD.class, CALLS_REAL_METHODS);
        when(legacy.getId()).thenReturn("field"); when(legacy.getType()).thenReturn(Scalar.STRING);
        for (int cardinality : new int[] {0, 1, -1}) {
            when(legacy.getCardinality()).thenReturn(cardinality);
            var parameter = GwtServerUtil.toGwtConfigParameter(legacy, " spaced ");
            assertFalse(parameter.isMultiValued()); assertEquals(" spaced ", parameter.getValue());
            assertEquals(" spaced ", GwtServerUtil.getUserDefinedObject(parameter, " spaced "));
        }
        var secret = GwtServerUtil.toGwtConfigParameter(attribute(Scalar.PASSWORD, -1),
                new ArrayList<>(List.of(new Password("secret"))));
        assertTrue(secret.isMultiValued()); assertTrue(new GwtConfigParameter(secret).isMultiValued());
        assertNull(secret.getValue()); assertArrayEquals(new String[]{GwtServerUtil.PASSWORD_PLACEHOLDER}, secret.getValues());
    }
    @Test void oneElementContainersNeverBecomeObjectIdentifiersOrScalars() {
        var array = GwtServerUtil.toGwtConfigParameter(attribute(Scalar.INTEGER, 1), new int[] {7});
        assertNull(array.getValue());
        assertArrayEquals(new String[] {"7"}, array.getValues());
        assertArrayEquals(new int[] {7}, (int[]) GwtServerUtil.getUserDefinedObject(array, new int[] {7}));
        var list = GwtServerUtil.toGwtConfigParameter(attribute(Scalar.STRING, -1), new ArrayList<>(List.of(" spaced ")));
        assertNull(list.getValue());
        assertArrayEquals(new String[] {" spaced "}, list.getValues());
        assertEquals(List.of(" spaced "), GwtServerUtil.getUserDefinedObject(list, new ArrayList<>(List.of(" spaced "))));
    }
    AD attribute(Scalar type, int cardinality) {
        AD ad=mock(AD.class);when(ad.getId()).thenReturn("items");when(ad.getName()).thenReturn("Items");
        when(ad.getType()).thenReturn(type);when(ad.getCardinality()).thenReturn(cardinality);return ad;
    }
    @Test void collectionsAndPrimitiveArraysHaveIndividualDisplayValues() {
        var list=GwtServerUtil.toGwtConfigParameter(attribute(Scalar.LONG,-4),new ArrayList<>(List.of(Long.MAX_VALUE,2L)));
        assertArrayEquals(new String[]{"9223372036854775807","2"},list.getValues());
        var primitive=GwtServerUtil.toGwtConfigParameter(attribute(Scalar.INTEGER,4),new int[]{1,2});
        assertArrayEquals(new String[]{"1","2"},primitive.getValues());
    }
    @Test void actualComponentDetailsUseTheSameCollectionProjectionIncludingValuesBeyondTenRows() throws Exception {
        var ad=attribute(Scalar.STRING,-16);var definition=mock(org.eclipse.kura.configuration.metatype.OCD.class);
        when(definition.getId()).thenReturn("shared.definition");when(definition.getName()).thenReturn("Component");
        when(definition.getAD()).thenReturn(List.of(ad));
        var component=mock(org.eclipse.kura.configuration.ComponentConfiguration.class);
        when(component.getPid()).thenReturn("component");when(component.getDefinition()).thenReturn(definition);
        var values=new ArrayList<String>();for(int i=0;i<12;i++){values.add("item-"+i);}
        when(component.getConfigurationProperties()).thenReturn(Map.of("items",values));
        var result=GwtServerUtil.toGwtConfigComponent(component,null);
        var parameter=result.getParameters().stream().filter(p->"items".equals(p.getId())).findFirst().orElseThrow();
        assertArrayEquals(values.toArray(new String[0]),parameter.getValues());
        when(component.getLocalizedDefinition(anyString())).thenReturn(definition);
        var method=GwtComponentServiceInternal.class.getDeclaredMethod("getADProperties",org.eclipse.kura.configuration.ComponentConfiguration.class);
        method.setAccessible(true);
        var rpcParameters=(List<GwtConfigParameter>)method.invoke(null,component);
        assertArrayEquals(values.toArray(new String[0]),rpcParameters.get(0).getValues());
    }
    @Test void passwordCollectionsMaskEachElementAndPreserveUnchangedWhitespaceAndEmptySecrets() {
        var current=new ArrayList<>(List.of(new Password(" secret "),new Password("")));
        var parameter=GwtServerUtil.toGwtConfigParameter(attribute(Scalar.PASSWORD,-4),current);
        assertArrayEquals(new String[]{GwtServerUtil.PASSWORD_PLACEHOLDER,GwtServerUtil.PASSWORD_PLACEHOLDER},parameter.getValues());
        Object result=GwtServerUtil.getUserDefinedObject(parameter,current);assertInstanceOf(Collection.class,result);
        var values=new ArrayList<>((Collection<?>)result);assertEquals(2,values.size());
        assertEquals(" secret ",values.get(0).toString());assertEquals("",values.get(1).toString());
        assertEquals(GwtServerUtil.PASSWORD_PLACEHOLDER,parameter.getValues()[0]);
    }
    @Test void negativeCardinalityWritesACollectionAndCannotPersistUnresolvedPasswordPlaceholders() {
        var parameter=new GwtConfigParameter();parameter.setId("items");parameter.setType(GwtConfigParameterType.STRING);
        parameter.setCardinality(-4);parameter.setValues(new String[]{"a","b"});
        assertEquals(List.of("a","b"),new ArrayList<>((Collection<?>)GwtServerUtil.getUserDefinedObject(parameter,new ArrayList<>())));
        parameter.setType(GwtConfigParameterType.PASSWORD);parameter.setValues(new String[]{GwtServerUtil.PASSWORD_PLACEHOLDER});
        assertNull(GwtServerUtil.getUserDefinedObject(parameter,null));
    }

    @Test void existingEmptyStringsWhitespaceAndPrimitiveShapeSurviveAnUnchangedForm() {
        var strings=GwtServerUtil.toGwtConfigParameter(attribute(Scalar.STRING,-4),new ArrayList<>(List.of(""," spaced ")));
        assertEquals(List.of(""," spaced "),new ArrayList<>((Collection<?>)GwtServerUtil.getUserDefinedObject(strings,new ArrayList<>(List.of(""," spaced ")))));
        var ints=GwtServerUtil.toGwtConfigParameter(attribute(Scalar.INTEGER,4),new int[]{1,2});
        assertArrayEquals(new int[]{1,2},(int[])GwtServerUtil.getUserDefinedObject(ints,new int[]{1,2}));
    }

    @Test void oversizedValuesAndMixedUnresolvedSecretsAreRejectedWithoutChangingInput() {
        var parameter=new GwtConfigParameter();parameter.setId("items");parameter.setType(GwtConfigParameterType.PASSWORD);
        parameter.setCardinality(-4);parameter.setValues(new String[]{GwtServerUtil.PASSWORD_PLACEHOLDER,"new"});
        assertThrows(IllegalArgumentException.class,()->GwtServerUtil.getUserDefinedObject(parameter,null));
        assertEquals(GwtServerUtil.PASSWORD_PLACEHOLDER,parameter.getValues()[0]);
        parameter.setValues(new String[257]);
        assertThrows(IllegalArgumentException.class,()->GwtServerUtil.getUserDefinedObject(parameter,null));
    }
}
