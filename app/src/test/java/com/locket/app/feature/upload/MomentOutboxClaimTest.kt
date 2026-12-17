package com.locket.app.feature.upload

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MomentOutboxClaimTest {
    @Test fun foregroundOwnsAttemptUntilAcknowledged() = runBlocking {
        val owner = "test-owner-send"
        val id = 1L
        val claim = MomentOutboxJob.claim(owner, id)
        try {
            assertSame(claim, MomentOutboxJob.foregroundClaim(owner, id))
            assertFalse(claim.isCompleted)
            MomentOutboxJob.finish(owner, id, MomentSendOutcome.SENT)
            assertEquals(MomentSendOutcome.SENT, claim.await())
            assertNull(MomentOutboxJob.foregroundClaim(owner, id))
        } finally {
            MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
        }
    }

    @Test fun queuedOutcomeReleasesOnlyItsOwnAccountClaim() = runBlocking {
        val first = MomentOutboxJob.claim("test-owner-a", 2L)
        val second = MomentOutboxJob.claim("test-owner-b", 2L)
        try {
            MomentOutboxJob.finish("test-owner-a", 2L, MomentSendOutcome.QUEUED)
            assertEquals(MomentSendOutcome.QUEUED, first.await())
            assertFalse(second.isCompleted)
            assertSame(second, MomentOutboxJob.foregroundClaim("test-owner-b", 2L))
        } finally {
            MomentOutboxJob.finish("test-owner-a", 2L, MomentSendOutcome.QUEUED)
            MomentOutboxJob.finish("test-owner-b", 2L, MomentSendOutcome.QUEUED)
        }
    }
}
