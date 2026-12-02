/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.eclipse.kura.core.configuration.ConfigurationChangeEvent;
import org.eclipse.kura.web.server.util.GwtServerUtil;
import org.junit.jupiter.api.Test;

class GwtEventServiceImplTest {

    @Test
    void filtersOnlyThePollingSessionsChanges() {
        var servlet = new PollingServlet();
        var alice = session("alice");
        var bob = session("bob");
        servlet.change(bob, "first");
        servlet.change(alice, "second");
        servlet.change(bob, "third");

        assertEquals(List.of("first", "third"), servlet.poll(alice));
        assertEquals(List.of("second"), servlet.poll(bob));
    }

    private static HttpSession session(String id) {
        var session = mock(HttpSession.class);
        when(session.getId()).thenReturn(id);
        return session;
    }

    private static final class PollingServlet extends GwtEventServiceImpl {
        void change(HttpSession session, String pid) {
            handleEvent(new ConfigurationChangeEvent(Map.of(ConfigurationChangeEvent.CONF_CHANGE_EVENT_SESSION_PROP,
                    GwtServerUtil.getSessionIdHash(session), ConfigurationChangeEvent.CONF_CHANGE_EVENT_PID_PROP, pid)));
        }

        List<String> poll(HttpSession session) {
            var request = mock(HttpServletRequest.class);
            when(request.getSession(false)).thenReturn(session);
            this.perThreadRequest = new ThreadLocal<>();
            this.perThreadRequest.set(request);
            try {
                return getNextEvents("0").stream().map(event -> (String) event.get(ConfigurationChangeEvent.CONF_CHANGE_EVENT_PID_PROP))
                        .collect(Collectors.toList());
            } finally {
                this.perThreadRequest.remove();
            }
        }
    }
}
