package com.velox.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velox.ai.ui.theme.VeloxTheme

/**
 * Lightweight Markdown renderer for chat replies (headings, bold/italic/strike, inline code,
 * fenced code blocks, bullet / numbered lists, quotes, dividers). Kept dependency-free on
 * purpose so the project builds with just the Compose BOM.
 */
@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseMarkdown(markdown) }
    val ext = VeloxTheme.extended
    val onSurface = MaterialTheme.colorScheme.onSurface
    SelectionContainer {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Heading -> Text(
                        inlineMarkdown(block.text, onSurface, ext.accent),
                        style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        },
                        fontWeight = FontWeight.Bold,
                    )
                    is MdBlock.Paragraph -> Text(inlineMarkdown(block.text, onSurface, ext.accent), style = MaterialTheme.typography.bodyMedium)
                    is MdBlock.Bullet -> Row {
                        Text("•  ", color = ext.accent, style = MaterialTheme.typography.bodyMedium)
                        Text(inlineMarkdown(block.text, onSurface, ext.accent), style = MaterialTheme.typography.bodyMedium)
                    }
                    is MdBlock.Ordered -> Row {
                        Text("${block.index}.  ", color = ext.accent, style = MaterialTheme.typography.bodyMedium)
                        Text(inlineMarkdown(block.text, onSurface, ext.accent), style = MaterialTheme.typography.bodyMedium)
                    }
                    is MdBlock.Code -> Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (ext.dark) Color(0xFF07080C).copy(alpha = 0.85f) else ext.accentAlt.copy(alpha = 0.08f))
                            .padding(10.dp),
                    ) {
                        Text(
                            block.code,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
                                color = if (ext.dark) Color(0xFFD7F7FF) else ext.textPrimary,
                            ),
                        )
                    }
                    is MdBlock.Quote -> Row {
                        Box(Modifier.width(3.dp).height(20.dp).background(ext.accent))
                        Text(
                            inlineMarkdown(block.text, MaterialTheme.colorScheme.onSurfaceVariant, ext.accent),
                            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                    MdBlock.Divider -> HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                }
            }
        }
    }
}

sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Bullet(val text: String) : MdBlock()
    data class Ordered(val index: Int, val text: String) : MdBlock()
    data class Code(val code: String, val language: String?) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data object Divider : MdBlock()
}

private val bulletRegex = Regex("^[-*•] (.*)$")
private val orderedRegex = Regex("^(\\d+)[.)] (.*)$")

/** Block-level parser. Pure function → trivially unit-testable. */
fun parseMarkdown(src: String): List<MdBlock> {
    val lines = src.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MdBlock>()
    val paragraph = StringBuilder()

    fun flush() {
        if (paragraph.isNotBlank()) blocks += MdBlock.Paragraph(paragraph.toString().trim())
        paragraph.clear()
    }

    var i = 0
    while (i < lines.size) {
        val t = lines[i].trim()
        when {
            t.startsWith("```") -> {
                flush()
                val lang = t.removePrefix("```").trim().ifBlank { null }
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) { code.append(lines[i]).append('\n'); i++ }
                blocks += MdBlock.Code(code.toString().trimEnd('\n'), lang)
                i++
                continue
            }
            t.isEmpty() -> flush()
            t.startsWith("#") -> {
                flush()
                val level = t.takeWhile { it == '#' }.length.coerceIn(1, 6)
                blocks += MdBlock.Heading(level, t.dropWhile { it == '#' }.trim())
            }
            t == "---" || t == "***" -> { flush(); blocks += MdBlock.Divider }
            t == ">" || t.startsWith("> ") -> { flush(); blocks += MdBlock.Quote(t.removePrefix(">").trim()) }
            bulletRegex.matches(t) -> { flush(); blocks += MdBlock.Bullet(bulletRegex.matchEntire(t)!!.groupValues[1]) }
            orderedRegex.matches(t) -> {
                flush()
                val m = orderedRegex.matchEntire(t)!!
                blocks += MdBlock.Ordered(m.groupValues[1].toInt(), m.groupValues[2])
            }
            else -> { if (paragraph.isNotEmpty()) paragraph.append(' '); paragraph.append(t) }
        }
        i++
    }
    flush()
    return blocks
}

private val inlineRegex = Regex("(\\*\\*[^*]+\\*\\*)|(`[^`]+`)|(~~[^~]+~~)|(\\*[^*]+\\*)|(_[^_]+_)|(\\[[^]]+]\\([^)]+\\))")

/** Inline parser: bold / italic / strike / inline code / links → [AnnotatedString]. */
fun inlineMarkdown(text: String, baseColor: Color, accent: Color): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (m in inlineRegex.findAll(text)) {
        if (m.range.first > last) append(text.substring(last, m.range.first))
        val tok = m.value
        when {
            tok.startsWith("**") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(tok.removeSurrounding("**")) }
            tok.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = baseColor.copy(alpha = 0.08f), fontSize = 13.sp)) { append(tok.removeSurrounding("`")) }
            tok.startsWith("~~") -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(tok.removeSurrounding("~~")) }
            tok.startsWith("[") -> {
                val label = tok.substring(1, tok.indexOf(']'))
                val url = tok.substring(tok.indexOf('(') + 1, tok.lastIndexOf(')'))
                pushStringAnnotation("URL", url)
                withStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline)) { append(label) }
                pop()
            }
            else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(tok.removeSurrounding("*").removeSurrounding("_")) }
        }
        last = m.range.last + 1
    }
    if (last < text.length) append(text.substring(last))
}
