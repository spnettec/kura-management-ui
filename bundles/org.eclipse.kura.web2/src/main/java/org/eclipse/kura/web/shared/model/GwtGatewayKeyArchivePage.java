/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class GwtGatewayKeyArchivePage implements Serializable {
    private static final long serialVersionUID = 1L;
    public List<GwtGatewayKeyArchive> records = new ArrayList<>();
    public String nextCursor;
    public GwtGatewayKeyArchivePage() { }
}
