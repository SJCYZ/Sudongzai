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
}
