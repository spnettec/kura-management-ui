/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class GatewayKeyArchivePage implements Serializable {
    private static final long serialVersionUID = 1L;
    public List<GatewayKeyArchive> records = new ArrayList<>();
    public String nextCursor;
    public GatewayKeyArchivePage() { }
}
