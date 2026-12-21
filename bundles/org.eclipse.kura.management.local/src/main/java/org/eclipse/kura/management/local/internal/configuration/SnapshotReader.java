/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import java.util.List;
import java.util.Optional;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationService;

/** The fallback must also load on older Core bundles without the optional projection package. */
interface SnapshotReader {
    boolean handles(ConfigurationService source);
    List<String> pids(long id) throws KuraException;
    Optional<ComponentConfiguration> component(long id, String pid) throws KuraException;
}
