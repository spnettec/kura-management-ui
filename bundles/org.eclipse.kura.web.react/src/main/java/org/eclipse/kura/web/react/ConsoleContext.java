// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.web.react;

import org.osgi.service.servlet.context.ServletContextHelper;

/** A separate context wins over Web2's catch-all redirect without intercepting /admin. */
public final class ConsoleContext extends ServletContextHelper {}
