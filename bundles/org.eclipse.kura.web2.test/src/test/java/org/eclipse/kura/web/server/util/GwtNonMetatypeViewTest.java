package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;

import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.Password;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtConfigParameter;
import org.eclipse.kura.web.shared.model.GwtConfigParameter.GwtConfigParameterType;
import org.junit.jupiter.api.Test;

class GwtNonMetatypeViewTest {
    @SuppressWarnings("unchecked")
    private List<GwtConfigParameter> view(Map<String, Object> properties) throws Exception {
        ComponentConfiguration config = mock(ComponentConfiguration.class);
        when(config.getConfigurationProperties()).thenReturn(properties);
        Method method = GwtComponentServiceInternal.class.getDeclaredMethod("getNonMetatypeProperties", ComponentConfiguration.class);
        method.setAccessible(true);
        return (List<GwtConfigParameter>) method.invoke(null, config);
    }

    private GwtConfigParameter parameter(Object value) throws Exception {
        return view(Collections.singletonMap("extra", value)).get(0);
    }

    @Test void scalarTypesAndWhitespaceSurvivePairedConversion() throws Exception {
        Object[] values = {"  text  ", 7L, 2.5d, 1.5f, 7, (byte) 4, 'x', ' ', true, (short) 3};
        for (Object value : values) {
            GwtConfigParameter param = parameter(value);
            assertNotNull(param.getType(), value.getClass().getName());
            assertEquals(value, GwtServerUtil.getUserDefinedObject(param, value));
            assertFalse(param.isMultiValued());
        }
    }

    @Test void primitiveAndEmptyReferenceArraysKeepShape() throws Exception {
        int[] value = {7, 8}; GwtConfigParameter param = parameter(value);
        assertEquals(GwtConfigParameterType.INTEGER, param.getType());
        assertTrue(param.isMultiValued());
        assertArrayEquals(value, (int[]) GwtServerUtil.getUserDefinedObject(param, value));
        String[] empty = {}; param = parameter(empty);
        assertEquals(GwtConfigParameterType.STRING, param.getType());
        assertArrayEquals(empty, (String[]) GwtServerUtil.getUserDefinedObject(param, empty));
    }

    @Test void collectionsKeepContainerAndEmptyStringElements() throws Exception {
        List<String> value = new ArrayList<>(Arrays.asList("", "  text  "));
        GwtConfigParameter param = parameter(value);
        assertTrue(param.getCardinality() < 0);
        assertEquals(value, GwtServerUtil.getUserDefinedObject(param, value));
        Vector<Integer> vector = new Vector<>(Arrays.asList(1, 2));
        Object converted = GwtServerUtil.getUserDefinedObject(parameter(vector), vector);
        assertInstanceOf(Vector.class, converted); assertEquals(vector, converted);
    }

    @Test void passwordsAreMaskedAndResolveFromTheCurrentValue() throws Exception {
        Password value = new Password("  secret  "); GwtConfigParameter param = parameter(value);
        assertEquals(GwtConfigParameterType.PASSWORD, param.getType());
        assertEquals(GwtServerUtil.PASSWORD_PLACEHOLDER, param.getValue());
        assertArrayEquals(value.getPassword(), ((Password) GwtServerUtil.getUserDefinedObject(param, value)).getPassword());
        Password[] passwords = {value, new Password("other")}; param = parameter(passwords);
        assertArrayEquals(new String[] {GwtServerUtil.PASSWORD_PLACEHOLDER, GwtServerUtil.PASSWORD_PLACEHOLDER}, param.getValues());
        Password[] result = (Password[]) GwtServerUtil.getUserDefinedObject(param, passwords);
        assertArrayEquals(value.getPassword(), result[0].getPassword());
        assertArrayEquals(passwords[1].getPassword(), result[1].getPassword());
    }

    @Test void ambiguousOrNonPortableValuesFailInsteadOfGuessingAString() {
        Object[] invalid = {null, new Object(), Arrays.asList(1, "two"), Collections.emptyList(), new Object[0], new String[] {null}};
        for (Object value : invalid) {
            InvocationTargetException error = assertThrows(InvocationTargetException.class, () -> parameter(value));
            assertInstanceOf(IllegalArgumentException.class, error.getCause());
        }
    }

    @Test void oversizeContainersFailBeforeReturningAnEditableView() {
        InvocationTargetException error = assertThrows(InvocationTargetException.class, () -> parameter(new int[257]));
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
    }

    @Test void fullViewKeepsDeclaredDefaultsReadOnlyAndWireIdentity() throws Exception {
        GwtConfigParameter declared = new GwtConfigParameter(); declared.setId("declared");
        declared.setType(GwtConfigParameterType.INTEGER); declared.setDefault("12"); declared.setMin("5"); declared.setMax("5");
        GwtConfigComponent base = new GwtConfigComponent(); base.setComponentId("pid"); base.setIsWireComponent(true);
        base.setParameters(Collections.singletonList(declared));
        ComponentConfiguration config = mock(ComponentConfiguration.class);
        when(config.getLocalizedDefinition(anyString())).thenReturn(mock(OCD.class));
        when(config.getConfigurationProperties()).thenReturn(Map.of("extra", 7, "declared", 5));
        Method method = GwtComponentServiceInternal.class.getDeclaredMethod("addNonMetatypeProperties", GwtConfigComponent.class, ComponentConfiguration.class);
        method.setAccessible(true); GwtConfigComponent result = (GwtConfigComponent) method.invoke(null, base, config);
        assertEquals(2, result.getParameters().size());
        GwtConfigParameter field = result.getParameters().stream().filter(p -> "declared".equals(p.getId())).findFirst().orElseThrow();
        assertEquals("12", field.getDefault()); assertEquals("5", field.getMin()); assertEquals("5", field.getMax());
        assertEquals(base.isWireComponent(), result.isWireComponent());
    }
    @Test void fullPairedViewSubmitsTypedExtraFieldsWithTheDisplayedRevisionExactlyOnce() throws Exception {
        try (var fixture = new GwtComponentConditionalContractTest.Fixture()) {
            var config = fixture.current("fresh");
            var properties = new HashMap<String, Object>(); properties.put("name", "fresh");
            properties.put("extra", 7); properties.put("array", new int[] {1, 2});
            properties.put("password", new Password("private secret"));
            when(config.getConfigurationProperties()).thenReturn(properties);
            when(fixture.cs.getComponentConfiguration(GwtComponentConditionalContractTest.PID)).thenReturn(config);
            when(fixture.revisions.readRevisionView(GwtComponentConditionalContractTest.PID))
                    .thenReturn(new org.eclipse.kura.configuration.ConfigurationRevisionService.ReadView() {
                        public ComponentConfiguration configuration() { return config; }
                        public String revision() { return GwtComponentConditionalContractTest.TOKEN; }
                    });
            var view = GwtComponentServiceInternal.createEditableGwtComponentConfiguration(fixture.current("stale"), true);
            assertEquals(GwtComponentConditionalContractTest.TOKEN, view.getConfigurationRevision());
            view.getParameter("extra").setValue("12");
            GwtComponentServiceInternal.updateComponentConfiguration(view);
            verify(fixture.revisions, times(1)).updateConfigurationsIfUnchanged(argThat(configs -> {
                var submitted = configs.get(0).getConfigurationProperties();
                return configs.size() == 1 && Integer.valueOf(12).equals(submitted.get("extra"))
                        && Arrays.equals(new int[] {1, 2}, (int[]) submitted.get("array"))
                        && Arrays.equals("private secret".toCharArray(), ((Password) submitted.get("password")).getPassword());
            }), eq(Map.of(GwtComponentConditionalContractTest.PID, GwtComponentConditionalContractTest.TOKEN)));
            verify(fixture.cs, never()).updateConfiguration(anyString(), anyMap());
        }
    }

    @Test void newPasswordAndCharacterValuesPreserveSignificantWhitespace() throws Exception {
        GwtConfigParameter password = parameter(new Password("old")); password.setValue("  new secret  ");
        assertArrayEquals("  new secret  ".toCharArray(), ((Password) GwtServerUtil.getUserDefinedObject(password, new Password("old"))).getPassword());
        char[] characters = {' ', 'x'}; GwtConfigParameter chars = parameter(characters);
        assertArrayEquals(characters, (char[]) GwtServerUtil.getUserDefinedObject(chars, characters));
        chars.setValues(new String[] {"xx"});
        assertThrows(IllegalArgumentException.class, () -> GwtServerUtil.getUserDefinedObject(chars, characters));
    }

}
