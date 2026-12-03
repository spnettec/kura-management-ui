/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import org.eclipse.kura.web.server.util.AssetConfigValidator.InvalidCsvException;
import org.eclipse.kura.web.shared.FileUploadErrors;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

class AssetCsvImportTest {

    @Test
    void reportsTheFailingRecordAfterAValidRecord() {
        BundleContext context = mock(BundleContext.class);
        Bundle bundle = mock(Bundle.class);
        when(bundle.getBundleContext()).thenReturn(context);
        try (MockedStatic<FrameworkUtil> framework = mockStatic(FrameworkUtil.class)) {
            framework.when(() -> FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            String csv = "name,type,value.type\nvalid,READ_WRITE,INTEGER\nmalformed,READ";

            InvalidCsvException invalid = assertThrows(InvalidCsvException.class,
                    () -> AssetConfigValidator.get().validateCsv(csv, "test-driver", false));

            assertEquals(3, invalid.getRecordNumber());
            String response = "<pre>" + FileUploadErrors.invalidChannelCsv(invalid.getRecordNumber()) + "</pre>";
            assertEquals(3, FileUploadErrors.parseInvalidChannelCsv(response));
        }
    }

    @Test
    void refusesUnterminatedQuotesAndHeaderOnlyFilesBeforeLookingUpTheDriver() {
        AssetConfigValidator validator = AssetConfigValidator.get();
        InvalidCsvException malformed = assertThrows(InvalidCsvException.class,
                () -> validator.validateCsv("name,type\n\"unterminated", "test-driver", false));
        InvalidCsvException empty = assertThrows(InvalidCsvException.class,
                () -> validator.validateCsv("name,type", "test-driver", false));

        assertEquals(0, malformed.getRecordNumber());
        assertEquals(0, empty.getRecordNumber());
        assertEquals(-1, FileUploadErrors.parseInvalidChannelCsv(FileUploadErrors.uploadAlreadyInProgress()));
    }
}
