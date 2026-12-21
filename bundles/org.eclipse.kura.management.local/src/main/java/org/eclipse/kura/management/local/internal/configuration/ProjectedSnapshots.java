/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import java.util.List;
import java.util.Optional;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.core.configuration.snapshot.SnapshotQuery;

/** DS loads this adapter only when Core advertises the optional SnapshotQuery service. */
public final class ProjectedSnapshots implements SnapshotReader {
    SnapshotQuery query;

    @Override
    public boolean handles(ConfigurationService source) {
        // Never list snapshots from one provider and fetch values from another.
        return source != null && this.query == source;
    }

    @Override
    public List<String> pids(long id) throws KuraException {
        return this.query.getSnapshotPids(id);
    }

    @Override
    public Optional<ComponentConfiguration> component(long id, String pid) throws KuraException {
        return this.query.getSnapshotComponent(id, pid);
    }
}
