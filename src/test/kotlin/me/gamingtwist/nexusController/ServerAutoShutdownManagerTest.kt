package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import java.util.concurrent.ScheduledThreadPoolExecutor
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerAutoShutdownManagerTest {
    private val survival = Server(id = "abc", name = "survival", maxMemory = 1024)
    private val manager = ServerManager(FakeServerApi(), ResourceManager(4096), listOf(survival), SilentLogger)
    // Cancelled tasks leave the queue, so its size is the number of pending shutdowns.
    private val scheduler = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val shutdown = ServerAutoShutdownManager(
        scheduler, manager, manager, ServerActivityChecker { false }, SilentLogger, graceMinutes = 10,
    )

    @AfterTest
    fun stopScheduler() {
        scheduler.shutdownNow()
    }

    @Test
    fun `empty server coming online gets a countdown`() {
        shutdown.onServerEvent(ServerOnlineEvent("abc"))
        assertEquals(1, scheduler.queue.size)
    }

    @Test
    fun `stop or a new start cancels a countdown left from before`() {
        shutdown.onPlayerEvent(PlayerLeftServerEvent(survival))
        shutdown.onServerEvent(ServerStoppedEvent("abc"))
        assertEquals(0, scheduler.queue.size)

        shutdown.onPlayerEvent(PlayerLeftServerEvent(survival))
        shutdown.onServerEvent(ServerStartingEvent("abc"))
        assertEquals(0, scheduler.queue.size)
    }

    @Test
    fun `a player joining cancels the countdown`() {
        shutdown.onPlayerEvent(PlayerLeftServerEvent(survival))
        shutdown.onPlayerEvent(PlayerJoinedServerEvent(survival))
        assertEquals(0, scheduler.queue.size)
    }

    @Test
    fun `a held server gets no countdown until released`() {
        survival.status = ServerStatus.ONLINE
        shutdown.onPlayerEvent(PlayerLeftServerEvent(survival))
        shutdown.hold(survival)
        assertEquals(0, scheduler.queue.size)
        shutdown.onServerEvent(ServerOnlineEvent("abc"))
        shutdown.onPlayerEvent(PlayerLeftServerEvent(survival))
        assertEquals(0, scheduler.queue.size)

        shutdown.release(survival)
        assertEquals(1, scheduler.queue.size)
    }
}
