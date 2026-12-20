package io.github.mockturtlesoup.rewereader.core

import io.github.mockturtlesoup.rewereader.core.sync.LocalBook
import io.github.mockturtlesoup.rewereader.core.sync.Position
import io.github.mockturtlesoup.rewereader.core.sync.ProgressDecision
import io.github.mockturtlesoup.rewereader.core.sync.ProgressMerge
import io.github.mockturtlesoup.rewereader.core.sync.RemoteBook
import io.github.mockturtlesoup.rewereader.core.sync.SyncPlanner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncTest {

    @Test
    fun progressRules() {
        val local = Position(3, 100, 0.3f, savedAt = 1_000)
        assertEquals(ProgressDecision.KeepLocal(upload = true), ProgressMerge.decide(local, null))
        assertEquals(ProgressDecision.KeepLocal(upload = false), ProgressMerge.decide(Position(0, 0, 0f, 0), null))
        assertEquals(ProgressDecision.KeepLocal(upload = false), ProgressMerge.decide(local, local.copy(savedAt = 5_000)))
        // Local saved later: it wins, even if behind.
        assertEquals(ProgressDecision.KeepLocal(upload = true), ProgressMerge.decide(local, Position(5, 0, 0.5f, 900)))
        // Remote newer and further: jump.
        val ahead = Position(4, 0, 0.4f, 2_000)
        assertEquals(ProgressDecision.TakeRemote(ahead), ProgressMerge.decide(local, ahead))
        // Remote newer but behind: ask.
        val behind = Position(3, 50, 0.29f, 2_000)
        assertEquals(ProgressDecision.Ask(behind), ProgressMerge.decide(local, behind))
        // Never read here: take it.
        assertEquals(ProgressDecision.TakeRemote(behind), ProgressMerge.decide(Position(9, 0, 0.9f, 0), behind))
    }

    @Test
    fun planMatchesByMd5AndLinks() {
        val local = listOf(
            LocalBook("a", "m1", null), // same bytes already in Drive
            LocalBook("b", "m2", null), // new here
            LocalBook("c", "m3", "d3"), // already linked
        )
        val remote = listOf(RemoteBook("d1", "A.epub", "m1"), RemoteBook("d3", "C.epub", "m3"), RemoteBook("d4", "D.epub", "m4"))
        val p = SyncPlanner.plan(local, remote)
        assertEquals(mapOf("a" to "d1"), p.link)
        assertEquals(listOf("b"), p.upload.map { it.id })
        assertEquals(listOf("d4"), p.download.map { it.driveId })
        assertTrue(p.removeLocal.isEmpty())
    }

    @Test
    fun planHandlesDeletes() {
        val local = listOf(LocalBook("a", "m1", "d1"), LocalBook("b", "m2", "gone"))
        val remote = listOf(
            RemoteBook("d1", "A.epub", "m1", trashed = true),
            RemoteBook("d5", "E.epub", "m5"),
            RemoteBook("d6", "F.epub", "m6", trashed = true),
        )
        val p = SyncPlanner.plan(local, remote, trashedHere = setOf("d5"))
        assertEquals(listOf("a"), p.removeLocal.map { it.id }) // trashed in Drive: delete here
        assertEquals(listOf("b"), p.upload.map { it.id }) // vanished for good: upload again
        assertTrue(p.download.isEmpty()) // d5 deleted here, d6 trashed
    }

    @Test
    fun duplicatesDownloadOnce() {
        val remote = listOf(RemoteBook("x", "A.epub", "m1"), RemoteBook("y", "A (1).epub", "m1"))
        assertEquals(1, SyncPlanner.plan(emptyList(), remote).download.size)
    }

    @Test
    fun driveNames() {
        assertEquals("Der Process - Franz Kafka.epub", SyncPlanner.driveName("Der Process", "Franz Kafka", "epub"))
        assertEquals("a b.txt", SyncPlanner.driveName("a/b", "", "txt"))
        assertTrue(SyncPlanner.isBookName("X.EPUB"))
    }
}
