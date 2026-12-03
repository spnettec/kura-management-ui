/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import java.util.function.Supplier;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormEditStateTest {

    @TempDir
    static Path compilerOutput;

    private static URLClassLoader loader;
    private static Class<?> editStateClass;

    @BeforeAll
    static void compileGwtSource() throws Exception {
        Path source = Path.of("../org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/client/ui/FormEditState.java");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "--release", "11",
                "-d", compilerOutput.toString(), source.toString()));
        loader = new URLClassLoader(new URL[] { compilerOutput.toUri().toURL() },
                FormEditStateTest.class.getClassLoader());
        editStateClass = loader.loadClass("org.eclipse.kura.web.client.ui.FormEditState");
    }

    @AfterAll
    static void closeCompilerOutput() throws Exception {
        if (loader != null) {
            loader.close();
        }
    }

    private static final class Editor {
        private final Object state;

        Editor() throws Exception {
            Constructor<?> constructor = editStateClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            this.state = constructor.newInstance();
        }

        void track(Supplier<?> value) throws Exception {
            Method method = editStateClass.getDeclaredMethod("track", Supplier.class);
            method.setAccessible(true);
            method.invoke(this.state, value);
        }

        boolean isDirty() throws Exception {
            return (Boolean) invoke("isDirty");
        }

        Object invoke(String action) throws Exception {
            Method method = editStateClass.getDeclaredMethod(action);
            method.setAccessible(true);
            return method.invoke(this.state);
        }
    }


    @Test
    void revertingOneFieldLeavesOtherEditsPending() throws Exception {
        Editor edits = new Editor();
        AtomicReference<String> address = new AtomicReference<>("original");
        AtomicReference<String> client = new AtomicReference<>("client");
        AtomicBoolean cleanSession = new AtomicBoolean(true);
        edits.track(address::get);
        edits.track(client::get);
        edits.track(cleanSession::get);

        address.set("new");
        client.set("temporary");
        client.set("client");
        assertTrue(edits.isDirty());

        cleanSession.set(false);
        address.set("original");
        assertTrue(edits.isDirty());

        cleanSession.set(true);
        assertFalse(edits.isDirty());
    }

    @Test
    void acceptingAWriteUsesTheSavedValuesAsTheNextBaseline() throws Exception {
        Editor edits = new Editor();
        AtomicReference<String> address = new AtomicReference<>("original");
        edits.track(address::get);
        address.set("saved");
        edits.invoke("acceptValues");
        assertFalse(edits.isDirty());

        address.set("original");
        assertTrue(edits.isDirty());
        address.set("saved");
        assertFalse(edits.isDirty());
    }

    @Test
    void rebuildingFieldsRetainsPendingChangesToTheModel() throws Exception {
        Editor edits = new Editor();
        AtomicReference<String> oldField = new AtomicReference<>("original");
        edits.track(oldField::get);
        edits.invoke("markModelChanged");
        edits.invoke("clearFields");
        edits.track(() -> "new field");
        oldField.set("detached");
        assertTrue(edits.isDirty());

        edits.invoke("acceptValues");
        assertFalse(edits.isDirty());
    }
}
