package app.olauncher.data.store

import org.junit.Assert.assertEquals
import org.junit.Test

/** The task filter is unchanged except for the explicit checklist project ids. */
class VikunjaChecklistFilterTest {

    @Test
    fun `no checklist projects keeps today's filter exactly`() {
        assertEquals("done = false || done_at > now-30d", VikunjaApi.TASK_FILTER)
        assertEquals(VikunjaApi.TASK_FILTER, VikunjaApi.taskFilter(emptyList()))
        assertEquals(VikunjaApi.TASK_FILTER, VikunjaApi.taskFilter(listOf(0L, -4L)))
    }

    @Test
    fun `checklist ids are sorted deduplicated and appended`() {
        assertEquals(
            "done = false || done_at > now-30d || project in 12,15",
            VikunjaApi.taskFilter(listOf(15L, 12L, 15L, 0L)),
        )
        assertEquals(
            "done = false || done_at > now-30d || project in 31",
            VikunjaApi.taskFilter(listOf(31L)),
        )
    }
}
