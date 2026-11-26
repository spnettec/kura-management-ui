/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Properties;
import org.eclipse.kura.system.SystemService;
import org.eclipse.kura.web.server.util.ServiceLocator;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

class UploadSizePolicyTest {
    private static final long DEFAULT_LIMIT = 25L * 1024 * 1024;

    private long actual(Properties properties) throws Exception {
        try (MockedStatic<FrameworkUtil> framework = mockStatic(FrameworkUtil.class)) {
            Bundle bundle = mock(Bundle.class);
            when(bundle.getBundleContext()).thenReturn(mock(BundleContext.class));
            framework.when(() -> FrameworkUtil.getBundle(ServiceLocator.class)).thenReturn(bundle);
            try (MockedStatic<ServiceLocator> lookup = mockStatic(ServiceLocator.class)) {
                ServiceLocator locator = mock(ServiceLocator.class);
                SystemService system = mock(SystemService.class);
                lookup.when(ServiceLocator::getInstance).thenReturn(locator);
                when(locator.getService(SystemService.class)).thenReturn(system);
                when(system.getProperties()).thenReturn(properties);
                return FileServlet.getFileUploadSizeMax();
            }
        }
    }

    private Properties properties(String... pairs) {
        Properties result = new Properties();
        for (int i = 0; i < pairs.length; i += 2) {
            result.setProperty(pairs[i], pairs[i + 1]);
        }
        return result;
    }

    @Test void absentSettingUsesBoundedDefault() throws Exception {
        assertEquals(DEFAULT_LIMIT, actual(new Properties()));
    }
    @Test void configuredTransferLimitIsEffective() throws Exception {
        assertEquals(37, actual(properties("file.transfer.size.max", "37")));
    }
    @Test void explicitLegacyPositiveSettingKeepsCompatibility() throws Exception {
        assertEquals(5, actual(properties("file.transfer.size.max", "9", "file.upload.size.max", "5")));
    }
    @Test void explicitLegacyUnlimitedSettingKeepsCompatibility() throws Exception {
        assertEquals(-1, actual(properties("file.transfer.size.max", "9", "file.upload.size.max", "-1")));
    }
    @Test void negativeTransferLimitNormalizesToParserUnlimited() throws Exception {
        assertEquals(-1, actual(properties("file.transfer.size.max", "-9")));
    }
    @Test void malformedTransferSettingUsesBoundedDefault() throws Exception {
        assertEquals(DEFAULT_LIMIT, actual(properties("file.transfer.size.max", "not-a-size")));
    }
    @Test void malformedLegacySettingUsesBoundedDefault() throws Exception {
        assertEquals(DEFAULT_LIMIT, actual(properties("file.upload.size.max", "not-a-size")));
    }
    @Test void zeroRejectsEveryUpload() throws Exception {
        assertEquals(0, actual(properties("file.transfer.size.max", "0")));
    }
    @Test void explicitLargeLimitRetainsLongPrecision() throws Exception {
        assertEquals(Long.MAX_VALUE, actual(properties("file.transfer.size.max", Long.toString(Long.MAX_VALUE))));
    }
}
