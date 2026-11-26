/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.kura.web.shared.FileUploadErrors;
import org.junit.jupiter.api.Test;

class UploadGuardTest {
    static final class Body extends ServletInputStream {
        final ByteArrayInputStream input;
        Body(byte[] bytes) { this.input = new ByteArrayInputStream(bytes); }
        @Override public int read() { return this.input.read(); }
        @Override public boolean isFinished() { return this.input.available() == 0; }
        @Override public boolean isReady() { return true; }
        @Override public void setReadListener(ReadListener listener) { }
    }
    static final class Exchange {
        final HttpServletRequest request = mock(HttpServletRequest.class);
        final HttpServletResponse response = mock(HttpServletResponse.class);
        final StringWriter output = new StringWriter();
        Exchange() throws IOException {
            when(this.request.getInputStream()).thenReturn(new Body(new byte[0]));
            when(this.response.getWriter()).thenReturn(new PrintWriter(this.output));
        }
    }

    @Test void pendingInstallationBlocksAnotherUploadUntilItsActualCompletion() throws Exception {
        UploadGuard guard = new UploadGuard();
        Exchange first = new Exchange(), blocked = new Exchange(), next = new Exchange();
        CompletableFuture<Void> installation = new CompletableFuture<>();
        guard.handleAsync(first.request, first.response, () -> installation);
        AtomicInteger writes = new AtomicInteger();
        guard.handle(blocked.request, blocked.response, writes::incrementAndGet);
        assertEquals(0, writes.get());
        verify(blocked.response).setStatus(429);
        assertTrue(FileUploadErrors.isUploadAlreadyInProgress(blocked.output.toString()));
        installation.complete(null);
        guard.handle(next.request, next.response, writes::incrementAndGet);
        assertEquals(1, writes.get());
    }

    @Test void failedAsyncCompletionReleasesExactlyOnePermit() throws Exception {
        UploadGuard guard = new UploadGuard();
        Exchange first = new Exchange(), second = new Exchange(), blocked = new Exchange();
        CompletableFuture<Void> failed = new CompletableFuture<>(), pending = new CompletableFuture<>();
        guard.handleAsync(first.request, first.response, () -> failed);
        failed.completeExceptionally(new IOException("owned failure"));
        assertFalse(failed.complete(null));
        guard.handleAsync(second.request, second.response, () -> pending);
        guard.handle(blocked.request, blocked.response, () -> fail("extra permit"));
        verify(blocked.response).setStatus(429);
        pending.complete(null);
    }

    @Test void synchronousFailureDoesNotLeaveAllFutureUploadsBlocked() throws Exception {
        UploadGuard guard = new UploadGuard();
        Exchange first = new Exchange(), next = new Exchange();
        assertThrows(ServletException.class, () -> guard.handle(first.request, first.response,
                () -> { throw new ServletException("owned failure"); }));
        AtomicInteger entered = new AtomicInteger();
        guard.handle(next.request, next.response, entered::incrementAndGet);
        assertEquals(1, entered.get());
    }

    @Test void sizeRefusalReturnsTheActualLimitAndKeepsTheNextAdmissionAvailable() throws Exception {
        UploadGuard guard = new UploadGuard();
        Exchange first = new Exchange(), next = new Exchange();
        guard.handle(first.request, first.response,
                () -> { throw new UploadSizeLimitExceededException(37, new IOException("owned limit")); });
        verify(first.response).setStatus(413);
        assertEquals(37, FileUploadErrors.parseSizeLimitExceeded(first.output.toString()));
        AtomicInteger entered = new AtomicInteger();
        guard.handle(next.request, next.response, entered::incrementAndGet);
        assertEquals(1, entered.get());
    }

    @Test void aNullCompletionMeansNoRemainingAsynchronousWork() throws Exception {
        UploadGuard guard = new UploadGuard();
        Exchange first = new Exchange(), next = new Exchange();
        guard.handleAsync(first.request, first.response, () -> null);
        AtomicInteger entered = new AtomicInteger();
        guard.handle(next.request, next.response, entered::incrementAndGet);
        assertEquals(1, entered.get());
    }
}
