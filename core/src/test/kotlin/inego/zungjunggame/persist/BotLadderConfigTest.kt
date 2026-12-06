package inego.zungjunggame.persist

import inego.zungjunggame.engine.BotLevel
import inego.zungjunggame.engine.GameConfig
import inego.zungjunggame.engine.HintMode
import inego.zungjunggame.engine.LocalGameConfig
import inego.zungjunggame.engines.DefaultEngine
import inego.zungjunggame.engines.DefaultEngineConfig
import inego.zungjunggame.engines.EngineBattle
import inego.zungjunggame.engines.PairHunterConfig
import inego.zungjunggame.features.local.SetupCardCodec
import inego.zungjunggame.features.local.SetupCardState
import inego.zungjunggame.state.DefaultStateStore
import inego.zungjunggame.state.InMemoryStateBackend
import inego.zungjunggame.state.RecordWriter
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BotLadderConfigTest {

    @Test
    fun defaultBotLevelIsBeginnerWhileHintsDefaultToStandard() {
        val config = LocalGameConfig()
        assertEquals(BotLevel.BEGINNER, BotLevel.DEFAULT)
        assertEquals(BotLevel.BEGINNER, config.botLevel)
        assertEquals(HintMode.STANDARD_BOT, config.hintMode)
    }

    @Test
    fun intermediateRoundTripsThroughConfigAndSetupCardCodecs() {
        val config = LocalGameConfig(
            rules = GameConfig(rounds = 4, allowChickenHands = true),
            botLevel = BotLevel.INTERMEDIATE,
            hintMode = HintMode.INTERMEDIATE,
            fastBots = true,
        )
        val decoded = assertNotNull(LocalGameConfigSchema.decode(LocalGameConfigSchema.encode(config)))
        assertEquals(config, decoded)

        val card = SetupCardState(draft = config, scroll = 12f)
        val decodedCard = assertNotNull(SetupCardCodec.decode(SetupCardCodec.encode(card)))
        assertEquals(card, decodedCard)
    }

    @Test
    fun legacyMigrationsStayPinnedToStandard() {
        val backend = InMemoryStateBackend()
        val store = DefaultStateStore(backend)
        val v1Payload = RecordWriter()
            .field("4")
            .boolean(true)
            .build()
        val framedV1 = ByteBuffer.allocate(4 + v1Payload.size)
            .putInt(1)
            .put(v1Payload)
            .array()
        backend.put(LocalGameConfigKey.fullName, framedV1)

        val migrated = assertNotNull(store.read(LocalGameConfigKey))
        assertEquals(BotLevel.STANDARD, migrated.botLevel)
        assertEquals(HintMode.STANDARD_BOT, migrated.hintMode)

        val legacyCard = assertNotNull(SetupCardCodec.decode("v1:4:true:0.0"))
        assertEquals(BotLevel.STANDARD, legacyCard.draft.botLevel)
    }

    @Test
    fun noviceAndIntermediateEngineConfigsMatchLadderDesign() {
        val noviceCfg = PairHunterConfig.defaults()
        assertTrue(noviceCfg.honourKeep > 0)
        assertTrue(noviceCfg.terminalKeep > 0)

        val interCfg = DefaultEngineConfig.intermediate()
        assertEquals(0, interCfg.acceptanceWeight)
        assertEquals(0, interCfg.honorWeight)
        assertEquals(0, interCfg.patternWeight)
        assertNotNull(EngineBattle.resolveEngine("intermediate"))
        assertTrue(DefaultEngine(interCfg).name().startsWith("default:"))
    }
}
