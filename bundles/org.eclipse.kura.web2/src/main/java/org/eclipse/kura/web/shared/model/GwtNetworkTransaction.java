/*******************************************************************************
 * Copyright (c) 2026 YOFC and/or its affiliates and others
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.web.shared.model;

/** Browser-safe transaction projection. Confirmation tokens remain in the HTTP session. */
public class GwtNetworkTransaction extends GwtBaseModel {
    private static final long serialVersionUID = 1L;
    public String getId() { return get("id"); }
    public String getState() { return get("state"); }
    public int getRemainingSeconds() { Integer value = get("remainingSeconds"); return value == null ? 0 : value; }
    public boolean isControllable() { return Boolean.TRUE.equals(get("controllable")); }
}
