package com.zoo.island

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * Tiny inline-markdown renderer for chat bubbles: `**bold**`,
 * `__bold__`, `*italic*`, `_italic_`, `***bold italic***`, and
 * `` `code` ``. Unmatched markers render literally, and `_` only
 * opens italics at a word boundary so snake_case names survive.
 * Streaming text re-parses per frame; an unclosed marker simply
 * shows until its closing marker arrives in a later delta.
 */
internal fun parseChatMarkdown(input: String): AnnotatedString {
    val builder = AnnotatedString.Builder()
    var i = 0
    while (i < input.length) {
        val rest = input.substring(i)
        when {
            rest.startsWith("***") -> {
                val end = input.indexOf("***", i + 3)
                if (end > i + 3) {
                    builder.withStyle(
                        SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic),
                    ) {
                        append(input.substring(i + 3, end))
                    }
                    i = end + 3
                } else {
                    builder.append("*")
                    i++
                }
            }
            rest.startsWith("**") -> {
                val end = input.indexOf("**", i + 2)
                if (end > i + 2) {
                    builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(input.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    builder.append("*")
                    i++
                }
            }
            rest.startsWith("__") -> {
                val end = input.indexOf("__", i + 2)
                if (end > i + 2) {
                    builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(input.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    builder.append("_")
                    i++
                }
            }
            rest.startsWith("`") -> {
                val end = input.indexOf("`", i + 1)
                if (end > i + 1) {
                    builder.withStyle(
                        SpanStyle(
                            fontFamily = IslandMono,
                            background = Color.White.copy(alpha = 0.12f),
                        ),
                    ) {
                        append(input.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    builder.append("`")
                    i++
                }
            }
            rest.startsWith("*") -> {
                val end = input.indexOf("*", i + 1)
                if (end > i + 1 && !input.substring(i + 1, end).contains("\n")) {
                    builder.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(input.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    builder.append("*")
                    i++
                }
            }
            rest.startsWith("_") && (i == 0 || !input[i - 1].isLetterOrDigit()) -> {
                val end = input.indexOf("_", i + 1)
                val closingOk = end >= 0 &&
                    (end + 1 >= input.length || !input[end + 1].isLetterOrDigit())
                if (end > i + 1 && closingOk && !input.substring(i + 1, end).contains("\n")) {
                    builder.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(input.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    builder.append("_")
                    i++
                }
            }
            else -> {
                builder.append(input[i])
                i++
            }
        }
    }
    return builder.toAnnotatedString()
}
