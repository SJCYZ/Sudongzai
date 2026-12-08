package com.endfield.combatassist.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

class EndAxisTimelineTest {

    private fun encodeShareCode(json: String): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bos.toByteArray())
    }

    @Test
    fun `decodes EndaxisProject share code and resolves afterCastId offsets`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_ult",
                  "name": "WithUltimate",
                  "battle": { "simulationRange": { "endFrame": 120 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "c1",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "op1_ult", "action": "ultimate" },
                          "placement": { "startFrame": 0 }
                        },
                        {
                          "id": "c2",
                          "source": { "skillGroupKey": "stanceTermination", "skillKey": "op1_stance", "action": "battleSkill" },
                          "placement": { "afterCastId": "c1" }
                        }
                      ]
                    },
                    null
                  ]
                },
                {
                  "id": "sc_no_ult",
                  "name": "NoUltimate",
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "c3",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op1_skill", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var nowMs = 10_000L
        val tl = EndAxisTimeline(
            blockFramesMap = mapOf("op1_ult" to 30, "op1_stance" to 20, "op1_skill" to 30),
            clockMs = { nowMs },
        )

        val loadRes = tl.setTimelineCode(encodeShareCode(projectJson))
        assertTrue(loadRes.ok)
        assertEquals(2, loadRes.scenarioCount)
        assertTrue(loadRes.hasUltimateFreeScenario)

        // Ultimate not ready for slot 1 -> skips sc_ult and picks sc_no_ult
        val sel1 = tl.selectScenario(
            characterCount = 2,
            characterComboFull = listOf(1, 2),
            endSkillFull = emptyList(),
            skipComboCooldown = false,
        )
        assertTrue(sel1.selected)
        assertEquals("NoUltimate", sel1.scenarioName)
        val firstAction = tl.frontAction()
        assertNotNull(firstAction)
        assertEquals("skill", firstAction?.type)
        tl.popFrontAction()
        assertFalse(tl.isActionFinished()) // must wait until endFrame
        nowMs += 1500L
        assertTrue(tl.isActionFinished())

        // Ultimate ready for slot 1 -> picks sc_ult and resolves afterCastId = 30 frames (30fps) -> +60 (60fps) = 360
        val sel2 = tl.selectScenario(
            characterCount = 2,
            characterComboFull = listOf(1, 2),
            endSkillFull = listOf(1),
            skipComboCooldown = false,
        )
        assertTrue(sel2.selected)
        assertEquals("WithUltimate", sel2.scenarioName)
        val ult = tl.frontAction()
        assertEquals("ultimate", ult?.type)
        tl.popFrontAction()

        // Before 1000ms elapsed, stance skill at +1s is not due yet
        nowMs += 500L
        assertNull(tl.frontAction())
        nowMs += 600L
        val stance = tl.frontAction()
        assertEquals("skill", stance?.type)
        assertTrue(stance?.noEnergyCost == true)
    }

    @Test
    fun `rejects empty json and zero-action project share codes`() {
        val tl = EndAxisTimeline()
        assertFalse(tl.setTimelineCode(encodeShareCode("{}")).ok)
        assertFalse(tl.selectScenario(1, listOf(1), emptyList(), true).selected)

        // Exact Issue #8 payload: gzip("{}") -> "H4sIAAAAAAACA6uuBQBDv6ajAgAAAA"
        val issue8EmptyShareCode = "H4sIAAAAAAACA6uuBQBDv6ajAgAAAA"
        assertFalse(tl.setTimelineCode(issue8EmptyShareCode).ok)
        assertFalse(EndAxisTimeline.inspect(issue8EmptyShareCode).ok)

        val emptyScenariosJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                { "id": "empty", "name": "Empty", "tracks": [ { "skillCasts": [] } ] }
              ]
            }
        """.trimIndent()
        val res = tl.setTimelineCode(encodeShareCode(emptyScenariosJson))
        assertFalse(res.ok)
        assertFalse(tl.selectScenario(1, listOf(1), emptyList(), true).selected)
    }

    @Test
    fun `external pause freezes timeline frame clock with zero drift`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 60,
              "scenarios": [
                {
                  "id": "sc1",
                  "name": "PauseCheck",
                  "battle": { "simulationRange": { "endFrame": 180 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "c1",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "s1", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        },
                        {
                          "id": "c2",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "s2", "action": "enhancedBattleSkill" },
                          "placement": { "startFrame": 60 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var nowMs = 1_000L
        val tl = EndAxisTimeline(clockMs = { nowMs })
        assertTrue(tl.setTimelineCode(encodeShareCode(projectJson)).ok)
        assertTrue(tl.selectScenario(1, listOf(1), emptyList(), false).selected)
        assertEquals("skill", tl.frontAction()?.type)
        tl.popFrontAction()

        // Advance 400ms (24 frames), then pause externally for 5000ms
        nowMs += 400L
        tl.setExternalPaused(true)
        val frameAtPause = tl.currentFrame()
        nowMs += 5_000L
        assertEquals(frameAtPause, tl.currentFrame())
        assertNull(tl.frontAction())

        // Resume: still needs ~600ms before frame 60 becomes due
        tl.setExternalPaused(false)
        nowMs += 400L
        assertNull(tl.frontAction())
        nowMs += 300L
        val second = tl.frontAction()
        assertNotNull(second)
        assertEquals("enhancedBattleSkill in source.action must normalize to skill", "skill", second?.type)
        assertFalse(second?.noEnergyCost == true)
    }

    @Test
    fun `handles circular afterCastId, unknown skillKey fallback, whitespace and standard base64`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_cycle",
                  "name": "CycleSafe",
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "a",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "cycle_a", "action": "battleSkill" },
                          "placement": { "afterCastId": "b" }
                        },
                        {
                          "id": "b",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "cycle_b", "action": "battleSkill" },
                          "placement": { "afterCastId": "a" }
                        },
                        {
                          "id": "root",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "unknown_root", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        },
                        {
                          "id": "d",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "unknown_next", "action": "battleSkill" },
                          "placement": { "afterCastId": "root" }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(projectJson.toByteArray(Charsets.UTF_8)) }
        val stdBase64WithNewlines = Base64.getEncoder().encodeToString(bos.toByteArray())
            .chunked(20)
            .joinToString("\n  ")

        var nowMs = 2_000L
        val tl = EndAxisTimeline(blockFramesMap = emptyMap(), clockMs = { nowMs })
        val res = tl.setTimelineCode(stdBase64WithNewlines)
        assertTrue("Standard base64 with whitespace and cycle must decode safely: ${res.errorMessage}", res.ok)
        assertEquals("Cycle casts a <-> b must be skipped cleanly", 2, res.skippedCastCount)
        assertTrue(tl.selectScenario(1, listOf(1), emptyList(), false).selected)
        // root executes at frame 0; d uses DEFAULT_BLOCK_FRAMES["skill"]=39 (at 30fps -> 1300ms)
        assertEquals("unknown_root", tl.frontAction()?.name)
        tl.popFrontAction()
        nowMs += 1_000L
        assertNull("afterCastId fallback (39f@30fps=1300ms) must not fire at 1000ms", tl.frontAction())
        nowMs += 400L
        assertEquals("unknown_next", tl.frontAction()?.name)
    }

    @Test
    fun `selectScenario enforces party fit and matches ultimates across all tracks`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_track3",
                  "name": "Track3Ult",
                  "tracks": [
                    null,
                    null,
                    {
                      "skillCasts": [
                        {
                          "id": "u3",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "op3_ult", "action": "ultimate" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                },
                {
                  "id": "sc_track2_ult",
                  "name": "Track2Ult",
                  "tracks": [
                    null,
                    {
                      "skillCasts": [
                        {
                          "id": "u2",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "op2_ult", "action": "ultimate" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val tl = EndAxisTimeline()
        assertTrue(tl.setTimelineCode(encodeShareCode(projectJson)).ok)

        // Party of 2 with Op 2 ultimate ready must skip Track3Ult (requires slot 3) and pick Track2Ult
        val sel = tl.selectScenario(
            characterCount = 2,
            characterComboFull = listOf(1, 2),
            endSkillFull = listOf(2),
            skipComboCooldown = false,
        )
        assertTrue(sel.selected)
        assertEquals("Track2Ult", sel.scenarioName)
        assertEquals(1, tl.frontAction()?.trackIdx)
    }

    @Test
    fun `rejects oversized decompressed gzip share code bomb`() {
        val hugeJson = "{" + " ".repeat(5 * 1024 * 1024 + 1024) + "}"
        val tl = EndAxisTimeline()
        val res = tl.setTimelineCode(encodeShareCode(hugeJson))
        assertFalse(res.ok)
        assertTrue(res.errorMessage.orEmpty().contains("超出安全上限") || res.errorMessage.orEmpty().contains("解码失败"))
    }

    @Test
    fun `headWaitDurationMs excludes externalPaused time so resuming from cutscene does not false-skip`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_pause_wait",
                  "name": "PauseWait",
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "s1",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op1_skill", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var nowMs = 5_000L
        val tl = EndAxisTimeline(clockMs = { nowMs })
        assertTrue(tl.setTimelineCode(encodeShareCode(projectJson)).ok)
        assertTrue(tl.selectScenario(1, listOf(1), emptyList(), true).selected)
        assertNotNull(tl.frontAction())

        // Wait 500ms actively, then externally pause for 10s (cutscene/menu)
        nowMs += 500L
        assertEquals(500L, tl.headWaitDurationMs())
        tl.setExternalPaused(true)
        nowMs += 10_000L
        assertEquals("Paused cutscene time must not count toward head stall timeout", 500L, tl.headWaitDurationMs())

        // Resume and wait another 300ms -> total active wait is 800ms, not 10800ms
        tl.setExternalPaused(false)
        nowMs += 300L
        assertEquals(800L, tl.headWaitDurationMs())
    }

    @Test
    fun `inspect extracts rich preview scenarios, operator swimlanes and ultimate requirements`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_burst",
                  "name": "冰队双大招爆发",
                  "battle": { "simulationRange": { "endFrame": 300 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "c1",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "yvonne_ult", "action": "ultimate" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    },
                    null,
                    {
                      "skillCasts": [
                        {
                          "id": "c2",
                          "source": { "skillGroupKey": "stanceTermination", "skillKey": "op3_stance", "action": "stanceTermination" },
                          "placement": { "startFrame": 45 }
                        }
                      ]
                    }
                  ]
                },
                {
                  "id": "sc_fallback",
                  "name": "无大招循环兜底",
                  "battle": { "simulationRange": { "endFrame": 180 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "c3",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "yvonne_skill", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = EndAxisTimeline.inspect(
            code = encodeShareCode(projectJson),
            blockFramesMap = mapOf("yvonne_ult" to 60, "op3_stance" to 30, "yvonne_skill" to 30),
        )
        assertTrue(result.ok)
        assertEquals("EndaxisProject", result.sourceKind)
        assertEquals("冰队双大招爆发", result.suggestedName)
        assertTrue(result.hasUltimateFreeScenario)
        assertEquals(2, result.scenarios.size)

        val sc1 = result.scenarios[0]
        assertEquals(10.0f, sc1.durationSec, 0.01f)
        assertEquals(3, sc1.requiredPartySize)
        assertEquals(listOf(1), sc1.requiredUltimates)
        assertEquals(2, sc1.actions.size)
        assertEquals("ultimate", sc1.actions[0].type)
        assertEquals(1, sc1.actions[0].operatorSlot)
        assertEquals(0.0f, sc1.actions[0].startSec, 0.01f)
        assertEquals(2.0f, sc1.actions[0].durationSec, 0.01f)
        assertEquals("skill", sc1.actions[1].type)
        assertEquals(3, sc1.actions[1].operatorSlot)
        assertTrue(sc1.actions[1].noEnergyCost)
        assertEquals(1.5f, sc1.actions[1].startSec, 0.01f)

        val sc2 = result.scenarios[1]
        assertTrue(sc2.requiredUltimates.isEmpty())
        assertEquals(6.0f, sc2.durationSec, 0.01f)
    }
}
