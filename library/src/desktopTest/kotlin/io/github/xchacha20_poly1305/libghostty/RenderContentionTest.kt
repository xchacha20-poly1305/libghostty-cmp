package io.github.xchacha20_poly1305.libghostty

import java.awt.EventQueue
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** Time a second PTY chunk arriving as a terminal update starts. Run with GHOSTTY_PERF=1. */
class RenderContentionTest {
    @Test
    fun outputDuringFullRefresh() {
        if (System.getenv("GHOSTTY_PERF") != "1") return
        val writer = Executors.newSingleThreadExecutor()
        val csv = StringBuilder("round,frame,feedOutputNs,lockHoldNs,refreshNs\n")
        val allFeed = ArrayList<Long>(1500)
        val allLockHold = ArrayList<Long>(1500)
        val allRefresh = ArrayList<Long>(1500)
        try {
            EventQueue.invokeAndWait {
                val session = GhosttyTerminalSession(GhosttyTerminalSession.Options(columns = 240, rows = 80))
                val render = GhosttyRenderState()
                val screen = ("\u001b[H" + "x".repeat(240 * 80)).encodeToByteArray()
                val marker = "\u001b[1;1HZ".encodeToByteArray()
                try {
                    repeat(6) { round ->
                        val feedTimes = LongArray(300)
                        val lockHoldTimes = LongArray(300)
                        val refreshTimes = LongArray(300)
                        repeat(300) { index ->
                            // 1. Measure lock-hold time of beginRenderUpdate directly on a full 240x80 refresh.
                            session.feedOutput(screen)
                            val lockHold = measureTime {
                                val capture = session.beginRenderUpdate(full = false)
                                assertTrue(capture != null)
                            }.inWholeNanoseconds
                            assertTrue(render.update(session) || render.rowText(0)[0] == 'x')

                            // 2. Measure feedOutput() contention while render.update(session) runs.
                            session.feedOutput(screen)
                            val write = writer.submit<Long> {
                                measureTime { session.feedOutput(marker) }.inWholeNanoseconds
                            }
                            val refresh = measureTime {
                                assertTrue(render.update(session))
                            }.inWholeNanoseconds
                            val feed = write.get(5, TimeUnit.SECONDS)
                            val firstChar = render.rowText(0)[0]
                            assertTrue(firstChar == 'x' || firstChar == 'Z', "unexpected char: $firstChar")
                            if (firstChar == 'x') {
                                assertTrue(render.update(session))
                                assertEquals('Z', render.rowText(0)[0])
                            }
                            feedTimes[index] = feed
                            lockHoldTimes[index] = lockHold
                            refreshTimes[index] = refresh
                            if (round > 0) {
                                allFeed.add(feed)
                                allLockHold.add(lockHold)
                                allRefresh.add(refresh)
                                csv.appendLine("$round,$index,$feed,$lockHold,$refresh")
                            }
                        }
                        feedTimes.sort()
                        lockHoldTimes.sort()
                        refreshTimes.sort()
                        println(
                            "Round $round ns: " +
                                "feedOutput p50=${feedTimes[149]} p95=${feedTimes[284]} p99=${feedTimes[296]} | " +
                                "lockHold p50=${lockHoldTimes[149]} p95=${lockHoldTimes[284]} p99=${lockHoldTimes[296]} | " +
                                "refresh p50=${refreshTimes[149]} p95=${refreshTimes[284]} p99=${refreshTimes[296]}",
                        )
                    }
                } finally {
                    session.close()
                }
            }
        } finally {
            writer.shutdownNow()
        }
        allFeed.sort()
        allLockHold.sort()
        allRefresh.sort()
        fun summary(name: String, sorted: List<Long>): String {
            val n = sorted.size
            return "$name ns: p50=${sorted[n / 2]} p95=${sorted[(n * 95) / 100]} p99=${sorted[(n * 99) / 100]}"
        }
        println("Warmed (5 rounds, ${allFeed.size} frames):")
        println("  ${summary("feedOutput", allFeed)}")
        println("  ${summary("lockHold", allLockHold)}")
        println("  ${summary("refresh", allRefresh)}")
        File("build/reports/render-contention.csv").apply {
            parentFile.mkdirs()
            writeText(csv.toString())
        }
    }
}
