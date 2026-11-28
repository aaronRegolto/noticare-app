package __NOTICARE_PACKAGE__.bridge

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The native warning layout shared by [ThreatWarningActivity] (lock screen / screen off) and
 * [ThreatWarningOverlay] (drawn over whatever app is in use). Works without starting React Native.
 */
object ThreatWarningView {
  val danger = Color.rgb(190, 45, 42)
  private val caution = Color.rgb(178, 103, 0)
  private val signColors = intArrayOf(
    Color.rgb(180, 83, 9),
    Color.rgb(29, 78, 216),
    Color.rgb(109, 40, 217),
    Color.rgb(15, 118, 110),
    Color.rgb(190, 35, 60),
    Color.rgb(77, 124, 15),
    Color.rgb(162, 28, 175),
    Color.rgb(3, 105, 161),
  )
  private val baitEvidenceCodes = setOf(
    "prize-or-reward-bait",
    "refund-bait",
    "parcel-delivery-bait",
    "unpaid-bill-pressure",
    "government-aid-impersonation",
    "advance-fee-request",
  )
  private val combinationEvidenceRequirements = mapOf(
    "credential-link-combination" to listOf(setOf("credential-request"), setOf("url")),
    "account-link-combination" to listOf(setOf("account-warning"), setOf("url")),
    "link-pressure-combination" to listOf(setOf("link-or-reply-pressure"), setOf("url")),
    "bait-link-combination" to listOf(baitEvidenceCodes, setOf("url")),
    "prize-personal-information-combination" to listOf(baitEvidenceCodes, setOf("personal-information-request")),
    "credential-urgency-combination" to listOf(setOf("credential-request"), setOf("urgency-pressure")),
    "account-urgency-combination" to listOf(setOf("account-warning"), setOf("urgency-pressure")),
    "government-coercion-combination" to listOf(setOf("government-authority-threat"), setOf("government-benefit-freeze")),
    "bonus-offer-link-combination" to listOf(setOf("high-value-bonus-offer"), setOf("url")),
  )
  // Matches the Safe badge in the History screen.
  val safe = Color.rgb(8, 118, 83)

  fun build(
    context: Context,
    threat: PendingThreat,
    onDecide: (block: Boolean, reportToCommunity: Boolean) -> Unit,
    isOverlay: Boolean = false,
  ): ScrollView {
    val copy = WarningCopy.forContext(context)
    val dangerous = threat.result.level == ThreatLevel.DANGEROUS
    // Only reachable for a view-only re-scan of a message the user already blocked, which can now
    // come back Safe (for example after a rule update). Safe always shows 0 and no points.
    val isSafe = threat.result.level == ThreatLevel.SAFE
    val accent = when {
      dangerous -> danger
      isSafe -> safe
      else -> caution
    }
    val colorsByReason: MutableMap<String, Int> = if (isSafe) {
      mutableMapOf()
    } else {
      threat.result.reasons.mapIndexed { index, reason ->
        reason.code to signColors[index % signColors.size]
      }.toMap().toMutableMap()
    }
    if (!isSafe) {
      val urlCombinationColor = threat.result.reasons.firstOrNull { reason ->
        combinationEvidenceRequirements[reason.code]?.any { "url" in it } == true
      }?.let { colorsByReason[it.code] }
      val urlIndicatorColor = threat.result.reasons.firstOrNull { reason ->
        reason.code.startsWith("url-") || reason.code == "brand-with-unrelated-url"
      }?.let { colorsByReason[it.code] }
      val urlColor = urlIndicatorColor ?: urlCombinationColor
      if (urlColor != null) colorsByReason["url"] = urlColor
    }
    val scroll = ScrollView(context).apply {
      setBackgroundColor(Color.rgb(248, 249, 252))
      isFillViewport = true
    }
    val root = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(24), context.dp(38), context.dp(24), context.dp(28))
    }

    root.addView(TextView(context).apply {
      text = if (isSafe) "✓" else "!"
      textSize = 38f
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      typeface = Typeface.DEFAULT_BOLD
      background = context.rounded(accent, 40f)
    }, LinearLayout.LayoutParams(context.dp(80), context.dp(80)))
    val reviewOnly = threat.reviewOnly
    val title = when {
      reviewOnly -> copy.titleAlreadyBlocked
      dangerous -> copy.titleDangerous
      else -> copy.titleSuspicious
    }
    val subtitle = when {
      reviewOnly && isSafe -> copy.subtitleReviewSafe
      reviewOnly -> copy.subtitleReview
      dangerous -> copy.subtitleDangerous
      else -> copy.subtitleSuspicious
    }
    root.addView(context.label(title, 27f, Color.rgb(25, 38, 57), true).withTop(context, 22))
    root.addView(context.label(subtitle, 16f, Color.rgb(82, 99, 122), false).withTop(context, 10))

    if (threat.result.highlights.isNotEmpty()) {
      val highlights = addCombinationEvidenceSpans(threat.result.highlights, threat.result.reasons)
      val highlighted = buildHighlightedMessage(threat.message, highlights, colorsByReason, accent)
      val messageCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
        background = context.rounded(Color.WHITE, 14f, Color.rgb(225, 230, 238))
        addView(context.label(copy.highlightedMessage, 14f, Color.rgb(38, 59, 84), true))
        addView(TextView(context).apply {
          text = highlighted
          textSize = 14f
          setTextColor(Color.rgb(38, 59, 84))
          setLineSpacing(context.dp(2).toFloat(), 1f)
        }.withTop(context, 8))
      }
      root.addView(messageCard, context.matchWidth(top = 18))
    }

    val risk = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(18), context.dp(16), context.dp(18), context.dp(16))
      background = context.rounded(
        when {
          dangerous -> Color.rgb(255, 236, 235)
          isSafe -> Color.rgb(229, 246, 238)
          else -> Color.rgb(255, 246, 225)
        },
        18f,
      )
      val badge = when {
        dangerous -> copy.badgeHighRisk
        isSafe -> copy.badgeSafe
        else -> copy.badgeCaution
      }
      addView(context.label("$badge · ${threat.result.score}/100", 14f, accent, true))
      addView(
        context.label(
          if (isSafe) copy.adviceSafe else copy.adviceRisky,
          15f,
          if (isSafe) Color.rgb(38, 59, 84) else Color.rgb(101, 35, 32),
          false,
        ).withTop(context, 6),
      )
    }
    root.addView(risk, context.matchWidth(top = 24))

    root.addView(context.label(copy.howScoreCalculated, 18f, Color.rgb(25, 38, 57), true).withTop(context, 26))

    // Safe shows no points at all: its score is always 0.
    val scoredReasons = if (isSafe) emptyList() else threat.result.reasons
    if (isSafe) {
      root.addView(context.label(copy.noSignificantSigns, 14f, Color.rgb(91, 108, 130), false).withTop(context, 10))
    }
    // Every sign is listed (not just the first few) so the points always add up to the score.
    scoredReasons.forEach { reason ->
      val reasonColor = colorsByReason[reason.code] ?: accent
      val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
        background = context.rounded(Color.WHITE, 14f, Color.rgb(225, 230, 238))
        val header = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(
            context.label(copy.reasonLabel(reason), 15f, reasonColor, true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
          )
          addView(context.label("+${reason.weight}", 15f, reasonColor, true).apply { gravity = Gravity.END })
        }
        addView(header)
        addView(context.label(copy.reasonDescription(reason), 14f, Color.rgb(91, 108, 130), false).apply { gravity = Gravity.START }.withTop(context, 4))
      }
      root.addView(card, context.matchWidth(top = 10))
    }

    val rawTotal = scoredReasons.sumOf { it.weight }
    if (scoredReasons.isNotEmpty()) {
      val weights = scoredReasons.map { it.weight }
      val sum = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16), context.dp(12), context.dp(16), 0)
        addView(
          context.label(
            if (weights.size > 1) "${copy.total} (${weights.joinToString(" + ")})" else copy.total,
            14f,
            Color.rgb(82, 99, 122),
            true,
          ).apply { gravity = Gravity.START },
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(context.label("$rawTotal", 15f, Color.rgb(25, 38, 57), true).apply { gravity = Gravity.END })
      }
      root.addView(sum, context.matchWidth(top = 6))
    }
    val total = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
      addView(
        context.label(copy.riskScore, 15f, Color.rgb(25, 38, 57), true).apply { gravity = Gravity.START },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
      )
      addView(context.label("${threat.result.score}/100", 17f, accent, true).apply { gravity = Gravity.END })
    }
    root.addView(total, context.matchWidth(top = 6))
    if (rawTotal > 100) {
      root.addView(context.label(copy.cappedNote(rawTotal), 12f, Color.rgb(92, 107, 127), false))
    }
    root.addView(
      context.label(
        copy.legend,
        13f,
        Color.rgb(92, 107, 127),
        false,
      ).withTop(context, 4),
    )

    val domains = threat.result.urls.mapNotNull { it.normalizedDomain }.distinct().take(3)
    if (domains.isNotEmpty() && !isSafe) {
      root.addView(context.label(copy.suspiciousDomains(domains), 14f, accent, true).withTop(context, 16))
    }
    if (reviewOnly) {
      root.addView(context.label(copy.reviewOnlyNote, 13f, Color.rgb(92, 107, 127), false).withTop(context, 22))
      root.addView(Button(context).apply {
        text = copy.close
        textSize = 16f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        background = context.rounded(accent, 14f)
        setOnClickListener { onDecide(false, false) }
      }, context.matchWidth(height = 56, top = 24))
      scroll.addView(root)
      return scroll
    }
    root.addView(context.label(copy.actionsExplained, 13f, Color.rgb(92, 107, 127), false).withTop(context, 22))

    root.addView(Button(context).apply {
      text = copy.blockAndReport
      textSize = 16f
      setTextColor(Color.WHITE)
      typeface = Typeface.DEFAULT_BOLD
      isAllCaps = false
      background = context.rounded(accent, 14f)
      setOnClickListener {
        val dialog = AlertDialog.Builder(context)
          .setTitle(copy.reportConsentTitle)
          .setMessage(copy.reportConsentMessage(threat.message))
          .setPositiveButton(copy.blockAndReport) { _, _ -> onDecide(true, true) }
          .setNegativeButton(copy.blockOnly) { _, _ -> onDecide(true, false) }
          .setNeutralButton(copy.reportConsentCancel, null)
          .create()
        if (isOverlay) dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
      }
    }, context.matchWidth(height = 56, top = 24))
    root.addView(Button(context).apply {
      text = copy.ignoreAndKeepVisible
      textSize = 16f
      setTextColor(Color.rgb(47, 67, 91))
      typeface = Typeface.DEFAULT_BOLD
      isAllCaps = false
      background = context.rounded(Color.WHITE, 14f, Color.rgb(205, 214, 225))
      setOnClickListener { onDecide(false, false) }
    }, context.matchWidth(height = 56, top = 12))
    scroll.addView(root)
    return scroll
  }

  private fun buildHighlightedMessage(
    message: String,
    highlights: List<EvidenceSpan>,
    colorsByReason: Map<String, Int>,
    fallbackColor: Int,
  ): SpannableString {
    val text = SpannableString(message)
    val evidenceSpans = highlights.filterNot { isCombinationReasonCode(it.reasonCode) }
    highlights.filter { isCombinationReasonCode(it.reasonCode) }.forEach { span ->
      val start = span.start.coerceIn(0, message.length)
      val end = span.end.coerceIn(start, message.length)
      if (start >= end) return@forEach
      val color = colorsByReason[span.reasonCode] ?: fallbackColor
      val evidenceRanges = evidenceSpans.mapNotNull { evidence ->
        val evidenceStart = evidence.start.coerceIn(0, message.length)
        val evidenceEnd = evidence.end.coerceIn(evidenceStart, message.length)
        if (evidenceStart < end && evidenceEnd > start) {
          maxOf(start, evidenceStart) to minOf(end, evidenceEnd)
        } else {
          null
        }
      }.sortedBy { it.first }
      var cursor = start
      evidenceRanges.forEach { (evidenceStart, evidenceEnd) ->
        if (cursor < evidenceStart) {
          text.setSpan(
            BackgroundColorSpan(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))),
            cursor,
            evidenceStart,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
          )
        }
        cursor = maxOf(cursor, evidenceEnd)
      }
      if (cursor < end) {
        text.setSpan(
          BackgroundColorSpan(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))),
          cursor,
          end,
          Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
      }
    }
    evidenceSpans.forEach { span ->
      val start = span.start.coerceIn(0, message.length)
      val end = span.end.coerceIn(start, message.length)
      if (start >= end) return@forEach
      var color = fallbackColor
      for (code in span.reasonCode.split(',')) {
        val matchedColor = colorsByReason[code]
        if (matchedColor != null) {
          color = matchedColor
          break
        }
      }
      text.setSpan(
        BackgroundColorSpan(Color.argb(62, Color.red(color), Color.green(color), Color.blue(color))),
        start,
        end,
        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
      )
      text.setSpan(UnderlineSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
      text.setSpan(ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return text
  }

  private fun addCombinationEvidenceSpans(
    highlights: List<EvidenceSpan>,
    reasons: List<ThreatReason>,
  ): List<EvidenceSpan> {
    val additions = reasons.mapNotNull { reason ->
      val requirements = combinationEvidenceRequirements[reason.code] ?: return@mapNotNull null
      val supporting = requirements.map { group ->
        highlights.firstOrNull { span -> span.reasonCode.split(',').any { it in group } }
      }
      if (supporting.any { it == null }) return@mapNotNull null
      val spans = supporting.filterNotNull()
      EvidenceSpan(spans.minOf { it.start }, spans.maxOf { it.end }, reason.code)
    }
    return highlights + additions
  }

  private fun isCombinationReasonCode(reasonCode: String) =
    reasonCode.split(',').any { it in combinationEvidenceRequirements }

  private fun Context.label(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    gravity = Gravity.CENTER_HORIZONTAL
    if (bold) typeface = Typeface.DEFAULT_BOLD
  }

  private fun TextView.withTop(context: Context, top: Int) = apply { layoutParams = context.matchWidth(top = top) }

  private fun Context.matchWidth(height: Int = LinearLayout.LayoutParams.WRAP_CONTENT, top: Int = 0) =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (height > 0) dp(height) else height).apply {
      topMargin = dp(top)
    }

  private fun Context.rounded(fill: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius.toInt()).toFloat()
    if (stroke != null) setStroke(dp(1), stroke)
  }

  private fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
