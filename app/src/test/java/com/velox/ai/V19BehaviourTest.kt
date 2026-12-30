package com.velox.ai

import com.velox.ai.data.prefs.DEFAULT_SYSTEM_PROMPT
import com.velox.ai.data.prefs.InstructionProfile
import com.velox.ai.data.prefs.InstructionProfiles
import com.velox.ai.data.skills.SkillFolder
import com.velox.ai.service.MascotButton
import com.velox.ai.service.OrbLayout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** voice page rows never break, the face's buttons are never cut, the face stays fully on the screen, skills live as .md files. */
class V19BehaviourTest {

    /* ───────── the floating face: every button completely inside its window ───────── */

    @Test fun `every button fits the control window for every button count and both sides`() {
        val all = MascotButton.entries
        for (u in listOf(1f, 2.75f, 3.5f)) {
            val face = 92f * u
            for (n in 1..all.size) {
                val buttons = all.take(n)
                val window = OrbLayout.controlWindowSize(face, u, buttons)
                for (onLeft in listOf(true, false)) for (below in listOf(false, true)) {
                    val positions = OrbLayout.buttonPositions(face, u, onLeft, buttons, below)
                    assertEquals(buttons.size, positions.size)
                    positions.forEach { (b, p) ->
                        assertTrue("u=$u n=$n left=$onLeft below=$below $b at ${p.cx},${p.cy} outside $window", OrbLayout.fitsWindow(p, u, window))
                    }
                }
            }
        }
    }

    @Test fun `the column keeps its constant gap and the stop button flips below when the top is near`() {
        val u = 2.75f; val face = 92f * u
        val buttons = listOf(MascotButton.STOP, MascotButton.HOME, MascotButton.APP, MascotButton.MIC)
        val top = OrbLayout.buttonPositions(face, u, true, buttons, stopBelow = false)
        val bottom = OrbLayout.buttonPositions(face, u, true, buttons, stopBelow = true)
        val stopTop = top.first { it.first == MascotButton.STOP }.second
        val stopBelow = bottom.first { it.first == MascotButton.STOP }.second
        assertTrue(stopTop.cy < 0f && stopBelow.cy > 0f)
        assertEquals(-stopTop.cy, stopBelow.cy, 0.01f)
        val step = (OrbLayout.BUTTON_DP + OrbLayout.GAP_DP) * u
        val ys = top.filter { it.first != MascotButton.STOP }.map { it.second.cy }
        for (i in 1 until ys.size) assertEquals(step, ys[i] - ys[i - 1], 0.01f)
        assertTrue(OrbLayout.stopWouldClip(faceTopY = 0, facePx = face, u = u))
        assertTrue(OrbLayout.stopWouldClip(faceTopY = (20 * u).toInt(), facePx = face, u = u))
        assertFalse(OrbLayout.stopWouldClip(faceTopY = (300 * u).toInt(), facePx = face, u = u))
    }

    @Test fun `the face never hangs half off the screen and snaps fully visible`() {
        val u = 2.75f; val width = (112 * u).toInt(); val screenW = 1080; val screenH = 2400
        val range = OrbLayout.xRange(screenW, width, u)
        assertEquals((OrbLayout.EDGE_MARGIN_DP * u).toInt(), range.first)
        assertEquals(screenW - width - (OrbLayout.EDGE_MARGIN_DP * u).toInt(), range.last)
        assertEquals(range.first, OrbLayout.clampX(-500, screenW, width, u))
        assertEquals(range.last, OrbLayout.clampX(9_999, screenW, width, u))
        assertEquals((OrbLayout.DOCK_MARGIN_DP * u).toInt(), OrbLayout.dockX(dockLeft = true, screenW = screenW, width = width, u = u))
        assertEquals(screenW - width - (OrbLayout.DOCK_MARGIN_DP * u).toInt(), OrbLayout.dockX(dockLeft = false, screenW = screenW, width = width, u = u))
        // the vertical range reaches the real bottom
        assertEquals(screenH - width - (OrbLayout.BOTTOM_MARGIN_DP * u).toInt(), OrbLayout.yRange(screenH, width, u).last)
    }

    /* ───────── skills as .md files ───────── */

    @Test fun `a skill renders to markdown and parses back unchanged`() {
        val p = InstructionProfile(id = "bangla-tutor", name = "Bangla tutor", content = "Explain in simple Bangla first.\n\nThen the English term in brackets.")
        val text = SkillFolder.render(p)
        assertTrue(text.startsWith("---\nname: Bangla tutor\nid: bangla-tutor\nbuiltin: false\n---\n"))
        assertTrue(text.contains("# Bangla tutor\n\n## Instructions\n\nExplain in simple Bangla first."))
        val back = SkillFolder.parse(text, "whatever")
        assertNotNull(back)
        assertEquals(p.id, back!!.id); assertEquals(p.name, back.name); assertEquals(p.content, back.content); assertFalse(back.builtin)
    }

    @Test fun `hand-written skill files are understood`() {
        // front matter with only a name → the id comes from the file name; a repeated heading and the Instructions heading are dropped
        val a = SkillFolder.parse("---\nname: Creativity\n---\n# Creativity\n\n## Instructions\nGive 5–7 different ideas.\n", "creativity")!!
        assertEquals("creativity", a.id); assertEquals("Creativity", a.name); assertEquals("Give 5–7 different ideas.", a.content)
        // plain markdown without front matter: the heading is the name
        val b = SkillFolder.parse("# Night mode\nKeep answers very short after 10 pm.", "night-mode")!!
        assertEquals("night-mode", b.id); assertEquals("Night mode", b.name); assertEquals("Keep answers very short after 10 pm.", b.content)
        // Windows line endings and a body that only has a heading
        val c = SkillFolder.parse("---\r\nname: Coder\r\nid: coder\r\n---\r\n# Coder\r\n", "coder")!!
        assertEquals("coder", c.id); assertEquals("Coder", c.name); assertEquals("", c.content)
        // the built-in file is recognised but its text is not loaded (the app owns the built-in rules)
        val d = SkillFolder.parse("---\nname: Velox assistant\nid: builtin\nbuiltin: true\n---\n# Velox assistant\n\n## Instructions\n\nYou are …\n", "velox-assistant")!!
        assertTrue(d.builtin); assertEquals("builtin", d.id); assertEquals("", d.content)
        assertNull(SkillFolder.parse("---\nname: \n---\n\n\n", "empty"))
        assertNull(SkillFolder.parse("", "empty"))
    }

    @Test fun `file names are slugs and the built-in file is special`() {
        assertEquals("bangla-tutor.md", SkillFolder.fileName("Bangla tutor"))
        assertEquals("my_skill.md", SkillFolder.fileName("my_skill"))
        assertEquals("velox-assistant.md", SkillFolder.fileName(InstructionProfile.BUILTIN_ID))
        assertEquals("skill.md", SkillFolder.fileName("***"))
        assertTrue(SkillFolder.isSkillFile("Creativity.MD"))
        assertFalse(SkillFolder.isSkillFile(SkillFolder.README_NAME))
        assertFalse(SkillFolder.isSkillFile(SkillFolder.BUILTIN_FILE))
        assertFalse(SkillFolder.isSkillFile("notes.txt"))
    }

    @Test fun `the ready-made skills include Creativity and are switched on by name`() {
        val names = SkillFolder.DEFAULT_SKILLS.map { it.name }
        assertTrue(names.contains("Creativity"))
        assertEquals(names.size, SkillFolder.DEFAULT_SKILLS.map { it.id }.toSet().size)
        assertTrue(SkillFolder.DEFAULT_SKILLS.all { it.id == SkillFolder.slug(it.id) && it.content.isNotBlank() })
        val creativity = SkillFolder.DEFAULT_SKILLS.first { it.name == "Creativity" }
        assertEquals("creativity", creativity.id)
        assertTrue(creativity.content.contains("5–7"))
        // every default renders and parses back (what the folder sync relies on)
        SkillFolder.DEFAULT_SKILLS.forEach { d ->
            val back = SkillFolder.parse(SkillFolder.render(d), d.id)!!
            assertEquals(d.id, back.id); assertEquals(d.name, back.name); assertEquals(d.content, back.content)
        }
        val list = listOf(InstructionProfile.BUILTIN) + SkillFolder.DEFAULT_SKILLS
        assertEquals("creativity", InstructionProfiles.match(list, "creativity")!!.id)
        assertEquals("Creativity", InstructionProfiles.match(list, "use the Creativity instructions")!!.name)
        assertEquals(InstructionProfile.BUILTIN_ID, InstructionProfiles.match(list, "default")?.id ?: InstructionProfile.BUILTIN_ID)
    }

    @Test fun `the folder is read flat and nested, skipping the readme and the built-in file`() {
        val root = java.io.File("build/test-skills-" + System.nanoTime()).apply { mkdirs() }
        try {
            root.resolve("coder.md").writeText(SkillFolder.render(InstructionProfile("coder", "Coder", "Code first.")))
            root.resolve("a-creativity").mkdirs()                       // one folder per skill: SKILL.md wins over other .md files
            root.resolve("a-creativity").resolve("notes.md").writeText("# Notes\nnot a skill")
            root.resolve("a-creativity").resolve("SKILL.md").writeText("---\nname: Creativity\nid: creativity\n---\n# Creativity\n\n## Instructions\nPlayful ideas.")
            root.resolve("night").mkdirs()                               // a folder with a single differently named .md file
            root.resolve("night").resolve("night-owl.md").writeText("# Night owl\nShort answers.")
            root.resolve(SkillFolder.README_NAME).writeText("ignore me")
            root.resolve(SkillFolder.BUILTIN_FILE).writeText("---\nname: Velox assistant\nid: builtin\nbuiltin: true\n---\n# Velox assistant")
            root.resolve("photo.png").writeBytes(byteArrayOf(1))
            val files = SkillFolder.skillFiles(root).map { it.name }
            assertEquals(listOf("SKILL.md", "coder.md", "night-owl.md"), files)
            val parsed = SkillFolder.skillFiles(root).map { SkillFolder.parse(it.readText(), it.parentFile?.name ?: it.name)!! }
            assertEquals(listOf("creativity", "coder", "night"), parsed.map { it.id })
            assertEquals("Coder", parsed[1].name); assertEquals("Code first.", parsed[1].content)
            assertEquals("Night owl", parsed[2].name); assertEquals("Short answers.", parsed[2].content)
            assertEquals("Playful ideas.", parsed[0].content)
        } finally { root.deleteRecursively() }
    }

    @Test fun `the readme explains the format and the built-in file mirrors the instructions`() {
        val readme = SkillFolder.readme()
        assertTrue(readme.contains("## Instructions"))
        assertTrue(readme.contains("name:"))
        assertTrue(readme.contains(".md"))
        val builtIn = SkillFolder.render(InstructionProfile.BUILTIN.copy(content = DEFAULT_SYSTEM_PROMPT))
        assertTrue(builtIn.startsWith("---\nname: Velox assistant\nid: builtin\nbuiltin: true\n---"))
        assertTrue(builtIn.contains(DEFAULT_SYSTEM_PROMPT.trim().take(200)))
    }
}
