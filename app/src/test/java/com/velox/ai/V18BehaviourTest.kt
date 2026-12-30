package com.velox.ai

import com.velox.ai.ai.SearchText
import com.velox.ai.ai.VeloxTools
import com.velox.ai.data.prefs.DEFAULT_SYSTEM_PROMPT
import com.velox.ai.service.MascotButton
import com.velox.ai.service.MascotDodge
import com.velox.ai.service.OrbLayout
import com.velox.ai.service.SafetyPolicy
import com.velox.ai.ui.home.DashboardMetrics
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** dashboard lifted, careful screen work (look before every tap, exact search text, app search), orb drag + tidy buttons. */
class V18BehaviourTest {

    /* ───────── exact search text ───────── */

    @Test fun `latin phrases in a Bangla sentence are found`() {
        assertEquals(listOf("Infinity Codex"), SearchText.phrases("টেলিগ্রামে Infinity Codex খুঁজো"))
        assertTrue(SearchText.phrases("open facebook").isEmpty())                     // an app name is never a search phrase
        assertEquals(listOf("Hello World"), SearchText.phrases("Search \"Hello World\" in Telegram"))
        assertEquals(listOf("Infinity Codex", "T-Series"), SearchText.phrases("Infinity Codex আর T-Series চ্যানেল খুলো"))
        assertTrue(SearchText.phrases("scroll down").isEmpty())               // request words only
        assertTrue(SearchText.phrases("গান চালাও").isEmpty())
    }

    @Test fun `a truncated phrase is completed to the full phrase`() {
        assertEquals("Infinity Codex", SearchText.verbatimFix("টেলিগ্রামে Infinity Codex খুঁজো", "Infinity"))
        assertEquals("Infinity Codex", SearchText.verbatimFix("Infinity Codex আর T-Series", "Infinity"))
        assertNull(SearchText.verbatimFix("টেলিগ্রামে Infinity Codex খুঁজো", "Infinity Codex"))      // already faithful
        assertEquals("Infinity Codex", SearchText.verbatimFix("টেলিগ্রামে Infinity Codex খুঁজো", "codex channel"))  // part of it → the whole phrase
    }

    @Test fun `a translated phrase is typed in the original script`() {
        assertEquals("Infinity Codex", SearchText.verbatimFix("টেলিগ্রামে Infinity Codex খুঁজো", "ইনফিনিটি কোডেক্স"))
        assertEquals("Hello World", SearchText.verbatimFix("Search \"Hello World\" in Telegram", "হ্যালো ওয়ার্ল্ড"))
        assertEquals("Shape of You", SearchText.verbatimFix("play Shape of You song", "শেপ অফ ইউ"))
        assertEquals("Coldplay", SearchText.verbatimFix("ইউটিউবে Coldplay খুঁজো", "কোল্ডপ্লে"))
        assertEquals("Shape of You", SearchText.phrases("play Shape of You song").single())        // request words trimmed
        assertNull(SearchText.verbatimFix("Infinity Codex আর T-Series খুলো", "হ্যালো"))               // two phrases, no overlap: ambiguous
        assertNull(SearchText.verbatimFix("গান চালাও", "কিছু একটা"))
    }

    @Test fun `request words never become the phrase`() {
        assertNull(SearchText.verbatimFix("scroll down", "down"))
        assertNull(SearchText.verbatimFix("play song", "song"))
    }

    /* ───────── the orb's action buttons: one tidy column ───────── */

    @Test fun `buttons form one vertical column with a constant gap`() {
        val u = 2.75f
        val face = 92f * u
        val buttons = listOf(MascotButton.STOP, MascotButton.HOME, MascotButton.APP, MascotButton.MIC, MascotButton.TORCH)
        val left = OrbLayout.buttonPositions(face, u, faceOnLeftHalf = true, buttons)
        val (stop, rest) = left.partition { it.first == MascotButton.STOP }
        assertEquals(0f, stop.single().second.cx, 0.01f)                       // × centred above the face
        assertEquals(-(face / 2f + OrbLayout.TOP_GAP_DP * u), stop.single().second.cy, 0.01f)
        assertEquals(4, rest.size)
        assertTrue(rest.all { it.second.cx > 0f })                               // face on the left → column on its right
        assertTrue(rest.map { it.second.cx }.distinct().size == 1)               // one column
        val step = (OrbLayout.BUTTON_DP + OrbLayout.GAP_DP) * u
        val ys = rest.map { it.second.cy }
        for (i in 1 until ys.size) assertEquals(step, ys[i] - ys[i - 1], 0.01f)  // constant gap, order kept
        val right = OrbLayout.buttonPositions(face, u, faceOnLeftHalf = false, buttons)
        assertTrue(right.filter { it.first != MascotButton.STOP }.all { it.second.cx < 0f })
    }

    @Test fun `the control window is tight and fits the column`() {
        val u = 2.75f
        val face = 92f * u
        val (w, h) = OrbLayout.controlWindowSize(face, u, listOf(MascotButton.STOP, MascotButton.HOME, MascotButton.APP))
        assertTrue(w >= face.toInt())
        assertTrue(h > OrbLayout.columnHeightPx(u, 2))
        val (_, h10) = OrbLayout.controlWindowSize(face, u, MascotButton.entries)
        assertTrue(h10 >= OrbLayout.columnHeightPx(u, MascotButton.entries.size - 1).toInt())
    }

    @Test fun `the face can be dragged down to the real bottom and stays inside`() {
        val u = 2.75f
        val range = OrbLayout.yRange(screenH = 2400, width = 300, u = u)
        assertEquals((OrbLayout.TOP_MARGIN_DP * u).toInt(), range.first)
        assertEquals(2400 - 300 - (OrbLayout.BOTTOM_MARGIN_DP * u).toInt(), range.last)
        assertEquals(range.last, OrbLayout.clampY(9_999, 2400, 300, u))
        assertEquals(range.first, OrbLayout.clampY(-500, 2400, 300, u))
        assertEquals(1_200, OrbLayout.clampY(1_200, 2400, 300, u))
    }

    @Test fun `a user placement wins over the video dodge`() {
        assertTrue(MascotDodge.shouldDodge(playing = true, dodging = false, hiddenByUser = false, expanded = false, userPlacedDuringPlayback = false, shown = true))
        assertFalse(MascotDodge.shouldDodge(playing = true, dodging = false, hiddenByUser = false, expanded = false, userPlacedDuringPlayback = true, shown = true))
        assertFalse(MascotDodge.shouldDodge(playing = true, dodging = true, hiddenByUser = false, expanded = false, userPlacedDuringPlayback = false, shown = true))
        assertFalse(MascotDodge.shouldDodge(playing = true, dodging = false, hiddenByUser = true, expanded = false, userPlacedDuringPlayback = false, shown = true))
        assertFalse(MascotDodge.shouldDodge(playing = true, dodging = false, hiddenByUser = false, expanded = true, userPlacedDuringPlayback = false, shown = true))
        assertFalse(MascotDodge.shouldDodge(playing = false, dodging = false, hiddenByUser = false, expanded = false, userPlacedDuringPlayback = false, shown = true))
        // the lock stays while the video plays and lifts only after 3 s of quiet
        assertTrue(MascotDodge.placementLocks(userPlaced = true, playing = true, quietLongEnough = true))
        assertTrue(MascotDodge.placementLocks(userPlaced = true, playing = false, quietLongEnough = false))
        assertFalse(MascotDodge.placementLocks(userPlaced = true, playing = false, quietLongEnough = true))
        assertTrue(MascotDodge.quietLongEnough(3_000))
        assertFalse(MascotDodge.quietLongEnough(2_999))
    }

    @Test fun `orb buttons are fully configurable and each has a short label`() {
        assertEquals(10, MascotButton.entries.size)
        assertEquals(MascotButton.entries.size, MascotButton.entries.map { it.id }.distinct().size)
        assertTrue(MascotButton.entries.all { it.short.isNotBlank() && it.label.isNotBlank() })
        assertEquals(listOf(MascotButton.TORCH, MascotButton.LOCK), MascotButton.fromIds("torch,lock"))
        assertEquals(MascotButton.DEFAULT.size, MascotButton.fromIds(null).size)
        assertTrue(MascotButton.fromIds(null).all { it.id in MascotButton.DEFAULT })
        assertEquals(listOf(MascotButton.STOP, MascotButton.HOME), MascotButton.fromIds("bogus"))
    }

    /* ───────── dashboard: orb a little higher, block below follows ───────── */

    @Test fun `the orb sits a little higher than in V14`() {
        val centre = DashboardMetrics.orbCentreFraction(800f)
        assertTrue("centre $centre", centre in 0.33f..0.38f)
        assertTrue(centre < 0.40f)
        assertEquals(290, DashboardMetrics.orbSize(800f))
        assertEquals(250, DashboardMetrics.orbSize(640f))
        assertTrue(DashboardMetrics.orbLift(640f) >= 8f)
        assertEquals(150f, DashboardMetrics.orbLift(2400f), 0.01f)
        assertTrue(DashboardMetrics.BEFORE_WEATHER_DP < 18 && DashboardMetrics.BEFORE_CARDS_DP < 14)
    }

    @Test fun `searchInApp is declared, described and never needs a confirmation`() {
        val fn = VeloxTools.declarations.firstOrNull { it.name == VeloxTools.SEARCH_IN_APP }
        assertTrue(fn != null)
        assertEquals(listOf("appName", "query"), fn!!.parameters!!.required)
        assertTrue(fn.description!!.contains("EXACTLY"))
        val args = buildJsonObject { put("appName", JsonPrimitive("Telegram")); put("query", JsonPrimitive("Infinity Codex")) }
        assertEquals("Searching Infinity Codex in Telegram", VeloxTools.describe(VeloxTools.SEARCH_IN_APP, args))
        assertNull(SafetyPolicy.needsConfirmation(VeloxTools.SEARCH_IN_APP, args, "টেলিগ্রামে Infinity Codex খুঁজো"))
        val play = VeloxTools.declarations.first { it.name == VeloxTools.PLAY_MEDIA }
        assertTrue(play.description!!.contains("profile icon") && play.description!!.contains("OFFICIAL"))
    }

    @Test fun `prompt v16 demands careful screen work and exact text`() {
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("LOOK BEFORE EVERY TAP"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("TYPE EXACTLY WHAT WAS SAID"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("Never tap the profile / avatar / account icon"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("Infinity Codex"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("searchInApp"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("best-matching OFFICIAL title"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("steady medium pace"))
        assertFalse(DEFAULT_SYSTEM_PROMPT.contains("## Screen control"))
    }
}
