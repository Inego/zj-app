package inego.zungjunggame.persist

import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.practice.ActRevEvent
import inego.zungjunggame.practice.BidChoice
import inego.zungjunggame.practice.ExerciseErrorKind
import inego.zungjunggame.practice.ExerciseStatus
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeGoals
import inego.zungjunggame.practice.ReactRevEvent
import inego.zungjunggame.practice.RevEvent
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
    override val version: Int = 1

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

            d.writeInt(value.goals.patterns.size)
            for (pattern in value.goals.patterns) writeUtf(d, pattern)
            d.writeInt(value.goals.minimumValueHonors)

            d.writeInt(value.difficultyMin)
            d.writeInt(value.difficultyMax)
            d.writeInt(value.playerSeat)
            d.writeBoolean(value.fastBots)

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

    override fun decode(bytes: ByteArray): PracticeSessionSnapshot? {
        if (bytes.isEmpty()) return null
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { d ->
                if (d.readInt() != MAGIC) return null
                if (d.readInt() != version) return null
                val game = SessionSnapshotSchema.readGameState(d)
                SessionSnapshotSchema.readWallCursor(d, game)

                val wallMode = readUtf(d)
                val dealer = d.readInt()
                val wallLen = d.readInt()
                if (wallLen < 0 || wallLen > 512) return null
                val wall = IntArray(wallLen) { d.readInt() }
                val allowChickenHands = d.readBoolean()
                val deal = PracticeDeal(wallMode, dealer, wall, allowChickenHands)

                val patternCount = d.readInt()
                if (patternCount < 0 || patternCount > 128) return null
                val patterns = LinkedHashSet<String>(patternCount)
                repeat(patternCount) { patterns += readUtf(d) }
                val minValueHonors = d.readInt()
                val goals = PracticeGoals(patterns, minValueHonors)

                val difficultyMin = d.readInt()
                val difficultyMax = d.readInt()
                val playerSeat = d.readInt()
                if (playerSeat !in 0 until NUM_PLAYERS) return null
                val fastBots = d.readBoolean()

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
                    goals = goals,
                    difficultyMin = difficultyMin,
                    difficultyMax = difficultyMax,
                    playerSeat = playerSeat,
                    fastBots = fastBots,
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
