package inego.zungjunggame.features.notices

import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.net.MatchHistoryFormat
import inego.zungjunggame.net.NoticeArg
import inego.zungjunggame.net.NoticeEntry

/**
 * Turns a stored notice (template key + ordered arguments) into the reference
 * markup the rich-text engine draws, in the player's locale.
 *
 * A scalar argument is inserted as text; a batch argument repeats its row
 * template once per row, in order, and the run stands in for that one placeholder
 * so a parent template that spells out a pipe-table header renders the rows
 * beneath it. The client owns this expansion: `L10n.format` fills `{0}`, `{1}`, …
 * and `RichMarkupParser` then draws the emphasis, colors, and inline table.
 */
object NoticeMarkup {
    const val LOAD_MORE = "notices.load_more"

    private const val HANDS = "notices.hands."
    private val challengeId = Regex("[A-Z0-9]{4}-?[A-Z0-9]{4}")

    fun handsId(href: String): String? =
        href.takeIf { it.startsWith(HANDS) }?.removePrefix(HANDS)?.takeIf(challengeId::matches)

    /** The visible notices, newest first, or a status line. */
    fun list(
        notices: List<NoticeEntry>,
        loading: Boolean = false,
        error: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = Int.MAX_VALUE,
    ): String {
        if (notices.isEmpty()) {
            return when {
                error != null -> error
                loading -> L10n.get("history.loading")
                else -> L10n.get("notice.empty")
            }
        }
        val body = notices.subList(0, minOf(limit, notices.size)).joinToString("\n\n") { notice(it, nowMs) }
        if (notices.size <= limit) return body
        return "$body\n\n[${L10n.get("history.load_more")}]($LOAD_MORE)"
    }

    /**
     * One notice's body markup, led by the line saying when it was sent.
     *
     * The stamp is the notice's own row line: a `<br/>` keeps it on a line of its
     * own inside the same paragraph, so the body still wraps to the panel width
     * (one line per source row would fight the wrap on a narrow screen). A notice
     * whose [NoticeEntry.createdAt] is missing or unparseable renders body only —
     * a wrong time is worse than no time.
     */
    fun notice(entry: NoticeEntry, nowMs: Long = System.currentTimeMillis()): String {
        val body = format(entry.templateKey, entry.args)
        val sent = MatchHistoryFormat.sentLabel(entry.createdAt, nowMs) ?: return body
        return "[muted]$sent[/]<br/> $body"
    }

    /** Only the challenge column is actionable, even if a player's name resembles an ID. */
    private fun format(key: String, args: List<NoticeArg>): String {
        val challengeIndex = when (key) {
            "notice.later_play" -> 2
            "notice.digest_row" -> 0
            else -> -1
        }
        val values = args.mapIndexed { index, arg ->
            val value = renderArg(arg)
            if (index == challengeIndex && challengeId.matches(value)) "[$value]($HANDS$value)" else value
        }
        return L10n.format(key, *values.toTypedArray())
    }

    /**
     * One argument: text as itself, a count filled into its bundle phrase, a
     * batch as its rows rendered with the row template and joined by newlines.
     */
    private fun renderArg(arg: NoticeArg): String = when (arg) {
        is NoticeArg.Text -> arg.value
        is NoticeArg.Count -> renderCount(arg)
        is NoticeArg.Batch -> arg.rows.joinToString("\n") { row ->
            format(arg.rowTemplateKey, row)
        }
    }

    /** `count.key` with its `{0}` filled by the number; the template carries the noun. */
    private fun renderCount(count: NoticeArg.Count): String =
        L10n.format(count.key, count.count.toString())
}
