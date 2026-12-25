package inego.zungjunggame.persist

import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.practice.ActRevEvent
import inego.zungjunggame.practice.BidChoice
import inego.zungjunggame.practice.ExerciseErrorKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeDifficulty
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.PracticeTask
import inego.zungjunggame.practice.ReactRevEvent
import inego.zungjunggame.practice.RevEvent
import inego.zungjunggame.state.Migration
import inego.zungjunggame.state.MigrationResult
import inego.zungjunggame.state.Schema
import inego.zungjunggame.state.StateKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

/**
 * Versioned binary codec for [PracticeSessionSnapshot], the `session.practice`
 * key.
 *
 * Pure JVM (no libGDX). Game-state field order reuses [SessionSnapshotSchema] so
 * board restore matches free-play and tutorial hydrate.
 */
object PracticeSessionSnapshotSchema : Schema<PracticeSessionSnapshot> {
    override val version: Int = 2
    override val migrations = listOf(
        Migration { from, bytes ->
            decodeOf(bytes, from)?.let { MigrationResult.Migrated(encode(it)) } ?: MigrationResult.Drop
        },
    )

    private const val MAGIC: Int = 0x5A4A5031 // "ZJP1"
    private const val EVENT_ACT: Int = 1
    private const val EVENT_REACT: Int = 2

    override fun encode(value: PracticeSessionSnapshot): ByteArray {
        val out = ByteArrayOutputStream(4096)
        DataOutputStream(out).use { d ->
            d.writeInt(MAGIC)
            d.writeInt(version)
            SessionSnapshotSchema.writeGameState(d, value.game)
            SessionSnapshotSchema.writeWallCursor(d, value.game)

            writeUtf(d, value.deal.wallMode)
            d.writeInt(value.deal.dealer)
            d.writeInt(value.deal.wall.size)
            for (tile in value.deal.wall) d.writeInt(tile)
            d.writeBoolean(value.deal.allowChickenHands)

            val task = value.task
            d.writeInt(task.combos.size)
            d.writeInt(value.comboIndex)
            for (goals in task.combos) {
                d.writeInt(goals.patterns.size)
                for (pattern in goals.patterns) writeUtf(d, pattern)
                d.writeInt(goals.minimumValueHonors)
            }

            d.writeInt(task.difficulty.liveRange.first)
            d.writeInt(task.difficulty.liveRange.last)
            d.writeInt(task.playerSeat)
            d.writeBoolean(task.fastBots)

            d.writeInt(value.referenceEvents.size)
            for (ev in value.referenceEvents) {
                when (ev) {
                    is ActRevEvent -> {
                        d.writeByte(EVENT_ACT)
                        d.writeInt(ev.seat)
                        writeUtf(d, ev.choiceKind)
                        d.writeInt(ev.payload)
                        writeUtf(d, ev.origin)
                    }
                    is ReactRevEvent -> {
                        d.writeByte(EVENT_REACT)
                        for (seat in 0 until NUM_PLAYERS) {
                            val bid = ev.bids.getOrNull(seat)
                            if (bid == null) {
                                d.writeBoolean(false)
                            } else {
                                d.writeBoolean(true)
                                writeUtf(d, bid.kind)
                                d.writeInt(bid.payload)
                            }
                        }
                    }
                }
            }

            d.writeInt(value.refIndex)
            d.writeBoolean(value.onLine)
            d.writeInt(value.status.ordinal)
            d.writeInt(value.playerMoves)
            d.writeInt(value.errorCount)
            d.writeBoolean(value.goalBroken)
            d.writeInt(value.lastErrorKind?.ordinal ?: -1)
            writeNullableUtf(d, value.lastErrorMessage)
        }
        return out.toByteArray()
    }

    override fun decode(bytes: ByteArray): PracticeSessionSnapshot? = decodeOf(bytes, version)

    private fun decodeOf(bytes: ByteArray, format: Int): PracticeSessionSnapshot? {
        if (bytes.isEmpty()) return null
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { d ->
                if (d.readInt() != MAGIC) return null
                if (d.readInt() != format) return null
                val game = SessionSnapshotSchema.readGameState(d)
                SessionSnapshotSchema.readWallCursor(d, game)

                val wallMode = readUtf(d)
                val dealer = d.readInt()
                val wallLen = d.readInt()
                if (wallLen < 0 || wallLen > 512) return null
                val wall = IntArray(wallLen) { d.readInt() }
                val allowChickenHands = d.readBoolean()
                val deal = PracticeDeal(wallMode, dealer, wall, allowChickenHands)

                // Version 1 stored a single combo with no count or selection.
                val comboCount = if (format == 1) 1 else d.readInt()
                val comboIndex = if (format == 1) 0 else d.readInt()
                if (comboCount !in 1..(d.available() / 8) || comboIndex !in 0 until comboCount) return null
                val combos = List(comboCount) {
                    val patternCount = d.readInt()
                    if (patternCount !in 0..128) return null
                    val patterns = LinkedHashSet<String>(patternCount)
                    repeat(patternCount) { patterns += readUtf(d) }
                    PracticeGoals(patterns, d.readInt())
                }

                val difficultyMin = d.readInt()
                val difficultyMax = d.readInt()
                val playerSeat = d.readInt()
                if (playerSeat !in 0 until NUM_PLAYERS) return null
                val fastBots = d.readBoolean()
                val task = PracticeTask(
                    combos, PracticeDifficulty(difficultyMin, difficultyMax), playerSeat, allowChickenHands, fastBots,
                )
                if (task.combos.size != comboCount) return null

                val eventCount = d.readInt()
                if (eventCount < 0 || eventCount > 4096) return null
                val events = ArrayList<RevEvent>(eventCount)
                repeat(eventCount) {
                    when (d.readByte().toInt()) {
                        EVENT_ACT -> {
                            val seat = d.readInt()
                            val kind = readUtf(d)
                            val payload = d.readInt()
                            val origin = readUtf(d)
                            events += ActRevEvent(seat, kind, payload, origin)
                        }
                        EVENT_REACT -> {
                            val bids = List(NUM_PLAYERS) {
                                if (d.readBoolean()) BidChoice(readUtf(d), d.readInt()) else null
                            }
                            events += ReactRevEvent(bids)
                        }
                        else -> return null
                    }
                }

                val refIndex = d.readInt()
                val onLine = d.readBoolean()
                val statusOrd = d.readInt()
                val status = ExerciseStatus.entries.getOrNull(statusOrd) ?: return null
                val playerMoves = d.readInt()
                val errorCount = d.readInt()
                val goalBroken = d.readBoolean()
                val errorOrd = d.readInt()
                val lastErrorKind = if (errorOrd == -1) {
                    null
                } else {
                    ExerciseErrorKind.entries.getOrNull(errorOrd) ?: return null
                }
                val lastErrorMessage = readNullableUtf(d)

                PracticeSessionSnapshot(
                    game = game,
                    deal = deal,
                    task = task,
                    comboIndex = comboIndex,
                    referenceEvents = events,
                    refIndex = refIndex,
                    onLine = onLine,
                    status = status,
                    playerMoves = playerMoves,
                    errorCount = errorCount,
                    goalBroken = goalBroken,
                    lastErrorKind = lastErrorKind,
                    lastErrorMessage = lastErrorMessage,
                )
            }
        } catch (_: EOFException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun writeUtf(d: DataOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        d.writeInt(bytes.size)
        d.write(bytes)
    }

    private fun readUtf(d: DataInputStream): String {
        val len = d.readInt()
        if (len < 0 || len > 1_000_000) throw IOException("bad utf length $len")
        val bytes = ByteArray(len)
        d.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun writeNullableUtf(d: DataOutputStream, s: String?) {
        if (s == null) {
            d.writeBoolean(false)
        } else {
            d.writeBoolean(true)
            writeUtf(d, s)
        }
    }

    private fun readNullableUtf(d: DataInputStream): String? =
        if (d.readBoolean()) readUtf(d) else null
}

/** Persisted Pattern Practice session: namespace `session`, name `practice`. */
val PracticeSessionSnapshotKey: StateKey<PracticeSessionSnapshot> = StateKey(
    namespace = "session",
    name = "practice",
    schema = PracticeSessionSnapshotSchema,
    default = { null },
)
