/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

final class FormEditState {

    private final List<Field> fields = new ArrayList<>();
    private boolean modelChanged;

    void track(Supplier<?> value) {
        this.fields.add(new Field(value));
    }

    void clearFields() {
        this.fields.clear();
    }

    void markModelChanged() {
        this.modelChanged = true;
    }

    void acceptValues() {
        this.modelChanged = false;
        this.fields.forEach(Field::acceptValue);
    }

    boolean isDirty() {
        return this.modelChanged || this.fields.stream().anyMatch(Field::isDirty);
    }

    private static final class Field {
        private final Supplier<?> value;
        private Object acceptedValue;

        Field(Supplier<?> value) {
            this.value = value;
            acceptValue();
        }

        void acceptValue() {
            this.acceptedValue = this.value.get();
        }

        boolean isDirty() {
            return !Objects.equals(this.acceptedValue, this.value.get());
        }
    }
}
