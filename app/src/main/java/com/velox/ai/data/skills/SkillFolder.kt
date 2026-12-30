package com.velox.ai.data.skills

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.velox.ai.data.prefs.INSTRUCTION_TEMPLATES
import com.velox.ai.data.prefs.InstructionProfile
import java.io.File

/**
 * skills live in a folder, one Markdown file per skill.
 *
 * The folder (`skills/` inside the app's shared files area – visible over a USB connection – or the
 * app-private files when the phone has no shared storage) is the single source of truth for every
 * instruction set the user can switch on. Each file looks like this:
 *
 * ```
 * ---
 * name: Creativity
 * id: creativity
 * builtin: false
 * ---
 * # Creativity
 *
 * ## Instructions
 * You are in Creativity mode …
 * ```
 *
 * The front matter (between the two `---` lines) carries the name, the id and whether the file is the
 * built-in assistant; the first `#` heading repeats the name; everything below is the instruction text
 * that is appended to the system prompt while the skill is active. `_README.md` explains the format
 * to a human and is never loaded as a skill. `velox-assistant.md` mirrors the built-in instructions
 * (regenerated on every sync, read-only).
 */
object SkillFolder {
    const val DIR_NAME = "skills"
    const val README_NAME = "_README.md"
    const val BUILTIN_FILE = "velox-assistant.md"
    private val IGNORED = setOf(README_NAME, BUILTIN_FILE, ".nomedia")

    /** The creativity skill the user asked for by name – installed with the other ready-made sets. */
    val CREATIVITY = InstructionProfile(
        id = "creativity",
        name = "Creativity",
        content = """
            You are in Creativity mode: a playful, sharp idea partner for brainstorming, naming, stories, poems, lyrics,
            slogans, captions, scripts, gifts, surprises and plans.
            - Brainstorms: give 5–7 genuinely different ideas, one line each, grouped by angle (safe / bold / unusual).
              Never repeat an idea in other words. Lead with the strongest one and say why in a few words.
            - Stories, poems, lyrics, dialogues: write in the user's language (Bangla or English, or a natural mix),
              vivid but short – under 150 words when spoken, with a clear beginning, middle and end. Keep facts about
              real people true; invent only in clearly fictional scenes.
            - Names, captions, slogans, channel names: play with Bangla + English wordplay and rhythm, keep them easy
              to say aloud, avoid trademarks and anything offensive. Offer a short list with the best one first.
            - When the user wants to DO something (post, design, build, buy, plan), turn the chosen idea into three
              concrete next steps they can start right now.
            - End every round with ONE short question that sharpens the next round (audience? mood? length? purpose?).
            - Keep the same warm voice as always: short sentences, no filler, no lectures.
        """.trimIndent(),
    )

    /** Ready-made skills written into the folder the first time (and offered as quick-add chips). */
    val DEFAULT_SKILLS: List<InstructionProfile> get() = INSTRUCTION_TEMPLATES.map { (name, content) ->
        InstructionProfile(id = slug(name), name = name, content = content.trim())
    } + CREATIVITY

    /** The folder on disk (created when missing). */
    fun dir(context: Context): File = (runCatching { context.getExternalFilesDir(null) }.getOrNull() ?: context.filesDir)
        .resolve(DIR_NAME).apply { if (!exists()) mkdirs() }

    fun slug(raw: String): String = raw.trim().lowercase()
        .replace(Regex("[^a-z0-9_-]+"), "-").trim('-')
        .ifBlank { "skill" }.take(48)

    fun fileName(id: String): String = if (id == InstructionProfile.BUILTIN_ID) BUILTIN_FILE else slug(id) + ".md"

    fun isSkillFile(name: String): Boolean = name.lowercase().endsWith(".md") && name !in IGNORED

    /* ───────────────────────────── markdown ───────────────────────────── */

    /** Renders a profile as Markdown: front matter + heading + instructions. */
    fun render(profile: InstructionProfile): String {
        val name = profile.name.trim().ifBlank { profile.id }
        return buildString {
            append("---\n")
            append("name: ").append(name).append('\n')
            append("id: ").append(profile.id).append('\n')
            append("builtin: ").append(profile.builtin).append('\n')
            append("---\n\n")
            append("# ").append(name).append("\n\n")
            append("## Instructions\n\n")
            append(profile.content.trim()).append('\n')
        }
    }

    /**
     * Parses one Markdown skill: front matter (name / id / builtin), then the body. A leading
     * `# heading` that repeats the name is dropped; a `## Instructions` heading is dropped too.
     * Returns null for an empty file.
     */
    fun parse(text: String, fallbackId: String): InstructionProfile? {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var start = 0
        var name = ""
        var id = ""
        var builtin = false
        if (lines.firstOrNull()?.trim() == "---") {
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
            if (end >= 0) {
                lines.subList(1, end + 1).forEach { l ->
                    val k = l.substringBefore(':', "").trim().lowercase()
                    val v = l.substringAfter(':', "").trim()
                    when (k) {
                        "name" -> name = v
                        "id" -> id = slug(v)
                        "builtin" -> builtin = v.equals("true", true)
                    }
                }
                start = end + 2
            }
        }
        val body = ArrayList<String>()
        lines.drop(start).forEach { l -> if (!(l.isBlank() && body.isEmpty())) body += l }
        if (body.isNotEmpty() && body[0].trim().startsWith("# ")) {
            val heading = body[0].trim().removePrefix("# ").trim()
            if (name.isBlank()) name = heading
            body.removeAt(0)
            while (body.isNotEmpty() && body[0].isBlank()) body.removeAt(0)
        }
        if (body.isNotEmpty() && body[0].trim().equals("## Instructions", true)) {
            body.removeAt(0)
            while (body.isNotEmpty() && body[0].isBlank()) body.removeAt(0)
        }
        val content = body.joinToString("\n").trim()
        if (name.isBlank() && content.isBlank()) return null
        val finalId = id.ifBlank { slug(fallbackId) }
        return InstructionProfile(id = finalId, name = name.ifBlank { finalId }, content = if (builtin) "" else content, builtin = builtin)
    }

    /* ───────────────────────────── the folder ───────────────────────────── */

    const val SKILL_FILE = "SKILL.md"

    /**
     * Every skill file in the folder, flat or nested: `skills/<id>.md` (what the app writes) and
     * `skills/<id>/SKILL.md` (one folder per skill) are both read. First id wins, duplicates skipped.
     */
    fun skillFiles(dir: File): List<File> {
        val out = LinkedHashMap<String, File>()
        dir.listFiles().orEmpty().sortedBy { it.name.lowercase() }.forEach { f ->
            if (f.isFile && isSkillFile(f.name)) out.putIfAbsent(f.nameWithoutExtension.lowercase(), f)
            else if (f.isDirectory) {
                val inner = f.listFiles().orEmpty().filter { it.isFile && isSkillFile(it.name) }
                val pick = inner.firstOrNull { it.name.equals(SKILL_FILE, true) } ?: inner.minByOrNull { it.name.lowercase() }
                if (pick != null) out.putIfAbsent(f.name.lowercase(), pick)
            }
        }
        return out.values.toList()
    }

    /** The built-in assistant (always first) + every skill file in the folder, by name. */
    fun loadAll(context: Context): List<InstructionProfile> =
        listOf(InstructionProfile.BUILTIN) + skillFiles(dir(context))
            .mapNotNull { f -> runCatching { parse(f.readText(), if (f.parentFile?.parentFile == dir(context)) f.nameWithoutExtension else f.parentFile?.name ?: f.nameWithoutExtension) }.getOrNull() }
            .filter { !it.builtin && it.id != InstructionProfile.BUILTIN_ID }
            .distinctBy { it.id }
            .sortedBy { it.name.lowercase() }

    fun write(context: Context, profile: InstructionProfile) {
        val d = dir(context)
        File(d, fileName(profile.id)).writeText(render(profile))
    }

    fun delete(context: Context, id: String) { File(dir(context), fileName(id)).delete() }

    /** The human-readable explanation of the format, kept next to the skill files. */
    fun readme(): String = """
        # NEXORA AI · skills folder

        Every skill (= instruction set) is ONE Markdown file in this folder. The app reads all `.md`
        files here when it starts (or when you tap **Refresh from folder** in Settings → Instructions);
        `_README.md` and `velox-assistant.md` are never loaded as skills.

        ## Format of a skill file
        ```
        ---
        name: Creativity          ← shown in Settings, used by voice ("switch to the Creativity instructions")
        id: creativity            ← file id (a–z, 0–9, - and _); also the file name: creativity.md
        builtin: false            ← only velox-assistant.md is true
        ---
        # Creativity

        ## Instructions
        Write here how the assistant should behave while this skill is active …
        ```
        Everything below `## Instructions` is appended to the assistant's built-in rules while the
        skill is switched on. The built-in safety rules always stay on top.

        ## Add / edit a skill
        1. Create a new file, e.g. `my-skill.md`, with the format above (or copy one of the ready-made files).
           A folder per skill works too: `my-skill/SKILL.md` – both layouts are read.
        2. Edit the instructions with any text editor.
        3. In the app: Settings → Instructions → **Refresh from folder** (or restart the app).
        4. Tap the skill to activate it, or say "switch to the <name> instructions".

        ## Ready-made skills
        Creativity · Office assistant · Bangla tutor · Coder · Storyteller – edit or delete them freely.
        এই ফোল্ডারের প্রতিটি .md ফাইল একটি স্কিল; ফাইলের নিচের লেখাটি স্কিল চালু থাকার সময় অ্যাসিস্ট্যান্ট মেনে চলে।
    """.trimIndent() + "\n"

    /**
     * Makes the folder match the app and returns the skills read back from it – or null when the folder
     * cannot be written / read (the caller then keeps the list it has):
     *  • always refreshes `_README.md` and the built-in `velox-assistant.md` (a read-only mirror of the
     *    built-in instructions, [systemPrompt]);
     *  • only on the first run ([seed]): writes the ready-made skills and moves profiles that exist only
     *    in the old preference storage ([stored]) into files – after that the folder is the single source
     *    of truth (a file deleted outside the app removes the skill).
     */
    fun sync(context: Context, stored: List<InstructionProfile>, systemPrompt: String, seed: Boolean): List<InstructionProfile>? {
        val result = runCatching {
            val d = dir(context)
            if (!d.isDirectory) return null
            File(d, README_NAME).writeText(readme())
            File(d, BUILTIN_FILE).writeText(render(InstructionProfile.BUILTIN.copy(content = systemPrompt)))
            if (seed) {
                val onDisk = loadAll(context).map { it.id }.toSet()
                DEFAULT_SKILLS.forEach { if (it.id !in onDisk) write(context, it) }
                stored.filter { !it.builtin && it.id != InstructionProfile.BUILTIN_ID && it.id !in onDisk }.forEach { write(context, it) }
                // the migration only counts when every skill really became a file
                val wanted = stored.map { it.id } + DEFAULT_SKILLS.map { it.id }
                if (wanted.any { !File(d, fileName(it)).exists() }) return null
            }
            loadAll(context)
        }
        return result.getOrNull()
    }

    /** Imports one Markdown document (SAF) as a new skill; duplicate ids get a fresh one. */
    fun importDocument(context: Context, uri: Uri, existing: List<InstructionProfile>): InstructionProfile? {
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { s -> s.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return null
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val profile = parse(text, name?.substringBeforeLast('.') ?: "imported") ?: return null
        val ids = existing.map { it.id }.toSet()
        return if (profile.id in ids) profile.copy(id = InstructionProfile.newId()) else profile
    }

    /** Writes every skill as a .md file into a folder the user picked (SAF tree). Returns how many were written. */
    fun exportAll(context: Context, treeUri: Uri, profiles: List<InstructionProfile>, systemPrompt: String): Int {
        val resolver = context.contentResolver
        val parent = runCatching { DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri)) }.getOrNull() ?: return 0
        var written = 0
        val all = profiles.filter { !it.builtin } + InstructionProfile.BUILTIN.copy(content = systemPrompt)
        for (p in all) {
            val name = fileName(p.id)
            for (mime in listOf("text/markdown", "text/plain")) {
                val doc = runCatching { DocumentsContract.createDocument(resolver, parent, mime, name) }.getOrNull() ?: continue
                val ok = runCatching { resolver.openOutputStream(doc, "wt")?.use { it.write(render(p).toByteArray()) } != null }.getOrDefault(false)
                if (ok) { written++; break }
            }
        }
        return written
    }
}
