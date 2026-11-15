package org.eclipse.kura.web.client.util;

import java.util.List;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;

/** Selects one paired server view; never attaches a new token to submitted values. */
public final class ConfigurationBaseline {
    private ConfigurationBaseline() { }

    public static GwtConfigComponent select(String pid, List<GwtConfigComponent> views) {
        GwtConfigComponent selected = selectDisplay(pid, views);
        if (selected == null || selected.getConfigurationRevision() == null
                || !selected.getConfigurationRevision().matches("[0-9a-f]{64}")) { return null; }
        return selected;
    }

    /** A read-only view can remain visible without granting a write baseline. */
    public static GwtConfigComponent selectDisplay(String pid, List<GwtConfigComponent> views) {
        if (pid == null || views == null) { return null; }
        GwtConfigComponent selected = null;
        for (GwtConfigComponent view : views) {
            if (view != null && pid.equals(view.getComponentId())) {
                if (selected != null) { return null; }
                selected = view;
            }
        }
        return selected == null ? null : new GwtConfigComponent(selected);
    }
    /** Every version must belong to the actual rendered paired view, including unchanged members. */
    public static boolean matchesRevisions(java.util.Map<String, String> revisions, List<GwtConfigComponent> views) {
        if (revisions == null || revisions.isEmpty() || views == null || revisions.size() != views.size()) { return false; }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (GwtConfigComponent view : views) {
            if (view == null || !seen.add(view.getComponentId())) { return false; }
            GwtConfigComponent paired = select(view.getComponentId(), java.util.Collections.singletonList(view));
            if (paired == null || !paired.getConfigurationRevision().equals(revisions.get(paired.getComponentId()))) { return false; }
        }
        return seen.equals(revisions.keySet());
    }

}
