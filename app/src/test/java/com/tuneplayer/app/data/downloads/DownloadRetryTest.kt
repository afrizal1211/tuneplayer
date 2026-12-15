package com.tuneplayer.app.data.downloads

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DownloadRetryTest {

    @Test
    fun `io failures are retryable`() {
        assertTrue(isRetryableDownloadError(IOException("connection reset")))
    }

    @Test
    fun `rate limit and server errors are retryable`() {
        assertTrue(isRetryableDownloadError(IllegalStateException("HTTP 429")))
        assertTrue(isRetryableDownloadError(IllegalStateException("HTTP 503")))
    }

    @Test
    fun `truncated bodies are retryable`() {
        assertTrue(
            isRetryableDownloadError(
                IllegalStateException("Incomplete download: 42 of 100 bytes"),
            ),
        )
    }

    @Test
    fun `permanent http failures are not retryable`() {
        assertFalse(isRetryableDownloadError(IllegalStateException("HTTP 403")))
        assertFalse(isRetryableDownloadError(IllegalStateException("HTTP 404")))
    }

    @Test
    fun `empty download and cancellation are not retryable`() {
        assertFalse(
            isRetryableDownloadError(IllegalStateException("Downloaded file was empty")),
        )
        assertFalse(isRetryableDownloadError(CancellationException()))
    }
}
