// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.plan.PlanExecutor
import gg.neighbor.musedive.core.plan.PlanText
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/** Told when Muse starts and ends a command, for the working and finished cues. */
interface CommandListener {
    fun started(command: String) {}
    fun finished(command: String, ok: Boolean) {}

    object None : CommandListener
}

/**
 * Carries out Muse's `phone.*`, `camera.capture` and `device.health` calls on [phone], one at a time in arrival
 * order, and answers with the iPhone's result shapes. `device.guide` is answered by the session itself.
 */
class PhoneDispatcher(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val owner: () -> OwnerPolicy = { OwnerPolicy() },
    museConnected: () -> Boolean = { true },
    upload: suspend (ByteArray) -> String? = { null },
    private val listener: CommandListener = CommandListener.None,
    val trace: CommandTrace = CommandTrace(),
) {
    private val gate = CommandGate()
    private val lock = Any()
    @Volatile private var generation = 0L
    @Volatile private var activeGeneration = -1L
    @Volatile private var activeCommand: String? = null
    private val guarded = GuardedPhone(phone)
    private val results = ActionResults(guarded, clock, owner)
    private val actions = ActionCommands(guarded, clock, results, owner)
    private val typing = TypeCommand(guarded, clock, results, actions)
    private val screens = ScreenCommands(guarded, results, owner, museConnected, upload)
    @Volatile private var running: Deferred<JsonObject>? = null
    @Volatile private var stopping = false

    /** Re-checked immediately before every real input action, not only at command start. */
    private inner class GuardedPhone(private val delegate: PhoneActions) : PhoneActions by delegate {
        private fun allowed(leaving: Boolean = false): Boolean {
            if (activeGeneration != generation) return false
            val policy = owner()
            if (policy.paused) return false
            val leaves = leaving || activeCommand in setOf("phone.home", "phone.back", "phone.open")
            return leaves || !policy.blocksAny(delegate.visiblePackages())
        }
        override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?) =
            if (allowed()) delegate.tap(x, y, kind, target) else null
        override suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long) =
            allowed() && delegate.swipe(fromX, fromY, toX, toY, durationMs)
        override suspend fun global(action: GlobalAction) =
            allowed(action == GlobalAction.BACK || action == GlobalAction.HOME) && delegate.global(action)
        override suspend fun scroll(forward: Boolean) = allowed() && delegate.scroll(forward)
        override suspend fun launch(app: LauncherApp): Boolean {
            if (activeGeneration != generation || owner().paused) return false
            if (app.packageName in owner().blockedPackages) return false
            return delegate.launch(app)
        }
        override suspend fun setText(field: TextField, value: String, caret: Int) =
            allowed() && delegate.setText(field, value, caret)
        override suspend fun paste(field: TextField, text: String, replaceAll: Boolean) =
            allowed() && delegate.paste(field, text, replaceAll)
        override suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean) =
            allowed() && delegate.imeCommit(field, text, replaceAll)
        override suspend fun enter(field: TextField) = if (allowed()) delegate.enter(field) else null
        override suspend fun key(action: KeyAction, field: TextField?) =
            if (allowed()) delegate.key(action, field) else null
    }

    suspend fun handle(command: String, params: JsonObject): JsonObject {
        if (command == "device.health") return screens.health()
        if (command !in GadgetTools.names) return fail("unknown command: $command")
        val arrived = clock.nowMs()
        val ticket = gate.reserve(CommandLimits.queueLimitMs(GadgetTools.timeoutSeconds(command), command))
        listener.started(command)
        if (!gate.enter(ticket)) {
            return done(command, arrived, fail("another phone action is still running (queue timeout)"))
        }
        val gen = synchronized(lock) { generation }
        val result = try {
            notAllowed(command) ?: stoppable(command, gen) { perform(command, Params(params), arrived) }
        } finally {
            gate.leave()
        }
        return done(command, arrived, result)
    }

    /** The owner pressed Stop: the running command ends and the waiting ones are dropped. */
    fun stopAll() {
        val job = synchronized(lock) {
            stopping = true
            generation++
            running
        }
        gate.expireAll()
        job?.cancel()
    }

    /** Muse went away: what waits in line would run for no one. */
    fun museGone() = gate.expireAll()

    private fun done(command: String, arrived: Long, result: JsonObject): JsonObject {
        val ok = result["ok"]?.jsonPrimitive?.boolean == true
        val error = (result["error"] as? JsonPrimitive)?.content
        trace.note(CommandTrace.Entry(command, ok, CommandTrace.code(if (ok) null else error), clock.nowMs() - arrived, arrived))
        listener.finished(command, ok)
        return result
    }

    private fun notAllowed(command: String): JsonObject? {
        if (!phone.readiness().accessibility) return fail(NOT_READY)
        val policy = owner()
        if (policy.paused) return fail("paused by the owner")
        // Leaving a blocked app is allowed; its screen is still never read (ActionResults.readable).
        val leaves = command == "phone.home" || command == "phone.back" || command == "phone.open"
        if (!leaves && policy.blocksAny(phone.visiblePackages())) return fail(ActionCommands.BLOCKED)
        return null
    }

    private suspend fun stoppable(command: String, gen: Long, work: suspend () -> JsonObject): JsonObject = coroutineScope {
        // Registration and the Stop check are atomic: a Stop pressed after the
        // policy check but before registration still bumps the generation, so
        // this command is refused instead of starting after Stop.
        val job = synchronized(lock) {
            if (gen != generation) return@coroutineScope fail("stopped by the owner")
            stopping = false
            activeGeneration = gen
            activeCommand = command
            async { work() }.also { running = it }
        }
        try {
            job.await()
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive || gen == generation) throw e
            fail("stopped by the owner")
        } finally {
            synchronized(lock) {
                if (running === job) running = null
                if (activeGeneration == gen) { activeGeneration = -1L; activeCommand = null }
            }
        }
    }

    private suspend fun perform(command: String, p: Params, arrived: Long): JsonObject = when (command) {
        "phone.screen" -> screens.screen(p)
        "camera.capture" -> screens.capture(p)
        "phone.tap" -> actions.tap(p)
        "phone.type" -> typing.run(p)
        "phone.key" -> actions.key(p)
        "phone.swipe" -> actions.swipe(p)
        "phone.back" -> actions.back()
        "phone.home" -> actions.home()
        "phone.open" -> actions.open(p)
        "phone.run" -> runPlan(p, arrived)
        else -> fail("unknown command: $command")
    }

    private suspend fun runPlan(p: Params, arrived: Long): JsonObject {
        val text = p.string("plan") ?: return fail("phone.run requires plan")
        val plan = try {
            PlanText.parse(text)
        } catch (e: PlanText.ParseError) {
            return fail("invalid plan: ${e.message}")
        }
        val limit = CommandLimits.planLimitMs(GadgetTools.timeoutSeconds("phone.run") ?: 120.0, clock.nowMs() - arrived)
        val start = clock.nowMs()
        val executor = PlanExecutor(guarded, clock, owner)
        val report = try {
            executor.run(plan, start + limit)
        } catch (e: CancellationException) {
            executor.cancel()
            throw e
        }
        val fields = mapOf(
            "outcome" to JsonPrimitive(report.outcome.wire),
            "reason" to JsonPrimitive(report.reason.wire),
            "failed_step" to (report.failedStep?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        return results.finish(start, null, fields, verified = report.outcome.wire == "verified",
            error = report.failureText(plan.steps.size))
    }

    companion object {
        const val NOT_READY = "Android not ready: turn on MuseDive in Settings > Accessibility"
    }
}
