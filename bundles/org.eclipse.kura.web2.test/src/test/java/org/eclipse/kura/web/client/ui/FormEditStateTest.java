/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class FormEditStateTest {

    @Test
    void revertingOneFieldLeavesOtherEditsPending() {
        FormEditState edits = new FormEditState();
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
    void acceptingAWriteUsesTheSavedValuesAsTheNextBaseline() {
        FormEditState edits = new FormEditState();
        AtomicReference<String> address = new AtomicReference<>("original");
        edits.track(address::get);
        address.set("saved");
        edits.acceptValues();
        assertFalse(edits.isDirty());

        address.set("original");
        assertTrue(edits.isDirty());
        address.set("saved");
        assertFalse(edits.isDirty());
    }

    @Test
    void rebuildingFieldsRetainsPendingChangesToTheModel() {
        FormEditState edits = new FormEditState();
        AtomicReference<String> oldField = new AtomicReference<>("original");
        edits.track(oldField::get);
        edits.markModelChanged();
        edits.clearFields();
        edits.track(() -> "new field");
        oldField.set("detached");
        assertTrue(edits.isDirty());

        edits.acceptValues();
        assertFalse(edits.isDirty());
    }
}
