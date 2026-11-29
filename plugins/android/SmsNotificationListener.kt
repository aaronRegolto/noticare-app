package __NOTICARE_PACKAGE__.bridge

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

data class PendingThreat(
  val token: String,
  val notificationKey: String,
  val sender: String?,
  val message: String,
  val sourcePackage: String,
  val detectedIn: String,
  val postedAt: Long,
  val result: ThreatResult,
  val ownerScope: String,
  val recordId: String?,
  // A repeat of a message the user already blocked: the warning only explains the score and has
  // no Block & Report / Ignore choice.
  val reviewOnly: Boolean = false,
)

object ThreatDecisionCoordinator {
  private const val maxPending = 32
  private val pending = LinkedHashMap<String, PendingThreat>()
  @Volatile private var listener: SmsNotificationListener? = null

  @Synchronized fun attach(service: SmsNotificationListener) { listener = service }
  @Synchronized fun detach(service: SmsNotificationListener) { if (listener === service) listener = null }
  @Synchronized fun add(threat: PendingThreat) {
    pending[threat.token] = threat
    while (pending.size > maxPending) pending.remove(pending.entries.first().key)
  }
  @Synchronized fun get(token: String): PendingThreat? = pending[token]
  @Synchronized fun dismiss(token: String) { pending.remove(token) }
  @Synchronized fun decide(token: String, block: Boolean, reportToCommunity: Boolean): Boolean {
    val threat = pending.remove(token) ?: return false
    // Already blocked and reported once; never block, report, or count it again.
    if (threat.reviewOnly) return false
    val service = listener ?: return false
    service.applyDecision(threat, block, reportToCommunity)
    return true
  }
}

/**
 * Android invokes this service even while the React Native UI is closed. The
 * default-SMS package comparison intentionally happens before notification
 * extras are accessed, so unrelated application notifications are not read.
 */
class SmsNotificationListener : NotificationListenerService() {
  private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val logTag = "NotiCareListener"

  override fun onCreate() {
    super.onCreate()
    NotiCareNotifications.ensureChannels(this)
    ThreatDecisionCoordinator.attach(this)
  }

  override fun onListenerConnected() {
    super.onListenerConnected()
    Log.i(logTag, "notification listener connected")
  }

  override fun onListenerDisconnected() {
    super.onListenerDisconnected()
    Log.w(logTag, "notification listener disconnected; requesting rebind")
    requestRebind(ComponentName(this, SmsNotificationListener::class.java))
  }

  override fun onDestroy() {
    ThreatDecisionCoordinator.detach(this)
    scanScope.cancel()
    super.onDestroy()
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    super.onNotificationPosted(sbn)
    Log.d(logTag, "onNotificationPosted pkg=${sbn.packageName}")
    scanScope.launch { processPostedNotification(sbn) }
  }

  private suspend fun processPostedNotification(sbn: StatusBarNotification) {
    // 1. The persisted switch is checked before package/content processing.
    if (!RealtimeScanPreferences.isScanningEnabled(applicationContext)) {
      Log.d(logTag, "drop: scanning disabled")
      return
    }
    val ownerScope = RealtimeScanPreferences.historyOwnerScope(applicationContext)
    if (ownerScope == null) {
      Log.d(logTag, "drop: no signed-in owner scope")
      return
    }

    // 2. Resolve the device's current default SMS provider for every event.
    // This automatically handles default-Messages-app changes.
    val defaultSmsPackage = ScanRuntime.defaultSmsPackage(applicationContext)
    val sourcePackage = sbn.packageName ?: return

    // 3. Validate the source package and its opt-in before touching notification extras.
    val sourceId = NotificationSource.idForPackage(sourcePackage, defaultSmsPackage)
    if (
      sourceId == null ||
      sourcePackage == packageName ||
      !RealtimeScanPreferences.isSourceEnabled(applicationContext, sourceId)
    ) {
      Log.d(logTag, "drop: source not enabled or unsupported: $sourcePackage")
      return
    }
    val detectedIn = when (sourceId) {
      "sms" -> "messages"
      "messenger" -> "messenger"
      else -> "unknown"
    }

    val notification = sbn.notification ?: return
    if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
      Log.d(logTag, "drop: group summary notification")
      return
    }

    // Extras are intentionally read only after the package guard above.
    val text = runCatching { NotificationTextExtractor.extractText(notification, sourceId) }.getOrNull()
    if (text.isNullOrBlank()) {
      Log.d(logTag, "drop: no readable text extras (hidden/redacted preview?)")
      RealtimeScanPreferences.setLastContentStatus(applicationContext, "content_unavailable")
      return
    }

    val sender = runCatching { NotificationTextExtractor.extractSender(notification) }.getOrNull()
    if (sender.isNullOrBlank()) {
      // Real SMS/RCS notifications always carry a contact name or number as the
      // title. A missing sender means this is an app-status notification (sync,
      // background work, RCS setup, etc.), not an actual message — skip it so it
      // doesn't get scanned and logged to History as an "Unknown sender" message.
      Log.d(logTag, "drop: no sender extracted (likely a non-message status notification)")
      return
    }
    val senderIsBlocked = try {
      BlockedSenderStore.contains(applicationContext, ownerScope, sender, sourcePackage)
    } catch (error: IOException) {
      Log.e(logTag, "blocked sender storage unavailable; skipping notification scan", error)
      return
    }
    if (senderIsBlocked) {
      cancelNotification(sbn.key)
      RealtimeScanPreferences.setLastContentStatus(applicationContext, "processed")
      Log.d(logTag, "drop: sender is blocked")
      return
    }
    // A repeat of a message the user already blocked: hide it and show a quiet banner instead of
    // a second full-screen warning. It isn't counted against the free quota, uploaded, reported,
    // or saved again, so it never shows up twice anywhere. It is re-scored on the phone only, so
    // tapping the banner can show the same warning details in a view-only form.
    // This runs before the duplicate check below: the same scam resent within its two-minute
    // window has the same sender and text, and must still be hidden rather than silently skipped
    // (which would leave it visible). A double-posted notification just replaces the banner.
    val sourceHash = BlockedMessageStore.hash(text, sourcePackage)
    val isRememberedBlock = BlockedMessageStore.contains(applicationContext, ownerScope, sourceHash) ||
      (sourceId == "sms" &&
        BlockedMessageStore.contains(applicationContext, ownerScope, BlockedMessageStore.hash(text)))
    if (isRememberedBlock) {
      val hidden = runCatching {
        cancelNotification(sbn.key)
        true
      }.getOrDefault(false)
      RealtimeScanPreferences.setLastContentStatus(applicationContext, "processed")
      val review = PendingThreat(
        token = UUID.randomUUID().toString(),
        notificationKey = sbn.key,
        sender = sender,
        message = text,
        sourcePackage = sourcePackage,
        detectedIn = detectedIn,
        postedAt = sbn.postTime,
        result = V3RiskEvaluator.evaluate(applicationContext, text),
        ownerScope = ownerScope,
        recordId = null,
        reviewOnly = true,
      )
      ThreatDecisionCoordinator.add(review)
      NotiCareNotifications.showBlockedAgain(applicationContext, hidden, review.token)
      Log.d(logTag, "repeat of a blocked message: hidden=$hidden")
      return
    }
    val fingerprint = fingerprint("$sourcePackage\n${sender.orEmpty()}", text)
    if (NotificationDeduplicator.isDuplicate(sbn.key, fingerprint)) {
      Log.d(logTag, "drop: duplicate of a recently processed notification")
      return
    }
    Log.d(logTag, "processing: textLength=${text.length} hasSender=${sender != null}")

    // Only the free tier's automatic-scan quota gates real-time scanning; Pro
    // remains unlimited, and manual paste-text scanning (a separate code path
    // in NotificationListenerModule.scanText) is never limited.
    val tier = RealtimeScanPreferences.subscriptionTier(applicationContext)
    if (tier == "free" && !RealtimeScanPreferences.checkAndConsumeFreeScanQuota(applicationContext)) {
      Log.d(logTag, "drop: free tier monthly scan quota exceeded")
      if (RealtimeScanPreferences.shouldShowQuotaExceededNotice(applicationContext)) {
        NotiCareNotifications.showQuotaExceeded(applicationContext)
      }
      return
    }

    val evaluated = V3RiskEvaluator.evaluate(applicationContext, text)
    val result = RepeatSenderScorer.escalate(
      result = evaluated,
      sourceId = sourceId,
      sender = sender,
      sourcePackage = sourcePackage,
      history = EncryptedHistoryStore.list(applicationContext, ownerScope),
      now = sbn.postTime,
    )
    // Do not attribute an in-flight scan to a newly signed-in profile.
    if (RealtimeScanPreferences.historyOwnerScope(applicationContext) != ownerScope) {
      Log.d(logTag, "drop: owner scope changed mid-scan")
      return
    }
    if (!RealtimeScanPreferences.isScanningEnabled(applicationContext)) {
      Log.d(logTag, "drop: scanning turned off mid-scan")
      return
    }
    Log.d(logTag, "evaluated: level=${result.level} score=${result.score}")
    if (!result.level.shouldRetainInHistory()) {
      RealtimeScanPreferences.setLastContentStatus(applicationContext, "processed")
      Log.d(logTag, "safe message checked in memory and discarded")
      return
    }
    val saved = EncryptedHistoryStore.saveScanned(
      context = applicationContext,
      ownerScope = ownerScope,
      sender = sender,
      receivedAt = sbn.postTime,
      score = result.score,
      message = text,
      reasons = result.reasons,
      urls = result.urls,
      highlights = result.highlights,
      sourcePackage = sourcePackage,
      ruleVersion = result.ruleVersion,
      level = result.level,
      retentionLimit = EncryptedHistoryStore.retentionLimitPerAccount(tier),
    )
    val recordId = (saved as? EncryptedHistoryStore.SaveResult.Saved)?.id
    RealtimeScanPreferences.setLastContentStatus(applicationContext, "processed")
    Log.d(logTag, "saved=${saved::class.simpleName} recordId=${recordId != null}")

    when (result.level) {
      ThreatLevel.SAFE -> Unit
      ThreatLevel.SUSPICIOUS -> {
        handleActionableNotification(sbn, sender, text, sourcePackage, detectedIn, result, ownerScope, recordId)
      }
      ThreatLevel.DANGEROUS -> handleActionableNotification(
        sbn,
        sender,
        text,
        sourcePackage,
        detectedIn,
        result,
        ownerScope,
        recordId,
      )
    }
  }

  private suspend fun handleActionableNotification(
    sbn: StatusBarNotification,
    sender: String?,
    text: String,
    sourcePackage: String,
    detectedIn: String,
    result: ThreatResult,
    ownerScope: String,
    recordId: String?,
  ) {
    val pending = PendingThreat(
      token = UUID.randomUUID().toString(),
      notificationKey = sbn.key,
      sender = sender,
      message = text,
      sourcePackage = sourcePackage,
      detectedIn = detectedIn,
      postedAt = sbn.postTime,
      result = result,
      ownerScope = ownerScope,
      recordId = recordId,
    )
    ThreatDecisionCoordinator.add(pending)
    // Full-screen warnings are a Pro feature. Re-checking the tier here (rather
    // than trusting the stored preference alone) covers a stale preference left
    // over from a downgrade, or a client that skipped the Settings-screen gate.
    val fullScreen = RealtimeScanPreferences.useFullScreenWarnings(applicationContext) &&
      RealtimeScanPreferences.subscriptionTier(applicationContext) == "pro"
    // While the phone is in use, draw the warning over the current app; the notification stays
    // as the fallback (without its full-screen intent, so the warning doesn't open twice). When
    // locked or dark, or without the overlay permission, the full-screen intent takes over.
    val overlayShown = fullScreen && ThreatWarningOverlay.show(applicationContext, pending) {
      NotiCareNotifications.showDangerChoice(applicationContext, pending, true)
    }
    NotiCareNotifications.showDangerChoice(applicationContext, pending, fullScreen && !overlayShown)
  }

  fun applyDecision(pending: PendingThreat, block: Boolean, reportToCommunity: Boolean) {
    scanScope.launch {
      NotiCareNotifications.dismissDangerChoice(applicationContext, pending.token)
      if (RealtimeScanPreferences.historyOwnerScope(applicationContext) != pending.ownerScope) return@launch
      if (!block) {
        EncryptedTelemetryQueue.enqueue(applicationContext, pending.result, false, pending.postedAt)
        return@launch
      }
      val shouldReportToCommunity = block && reportToCommunity

      val suppressionAccepted = runCatching {
        cancelNotification(pending.notificationKey)
        true
      }.getOrDefault(false)
      if (!suppressionAccepted) {
        EncryptedTelemetryQueue.enqueue(applicationContext, pending.result, false, pending.postedAt)
        NotiCareNotifications.showCaution(applicationContext, pending.result.score)
        return@launch
      }

      EncryptedTelemetryQueue.enqueue(applicationContext, pending.result, true, pending.postedAt)
      BlockedMessageStore.remember(
        applicationContext,
        pending.ownerScope,
        BlockedMessageStore.hash(pending.message, pending.sourcePackage),
      )
      val historySaved = pending.recordId?.let { id ->
        runCatching { EncryptedHistoryStore.markBlocked(applicationContext, id, pending.ownerScope) }
          .getOrDefault(false)
      } ?: false
      if (shouldReportToCommunity) {
        EncryptedCommunityReportQueue.enqueue(
          applicationContext,
          pending.message,
          pending.sender,
          pending.postedAt,
          pending.detectedIn,
          pending.result.reasons.map(ThreatReason::code),
          pending.result.ruleVersion,
          pending.result.score,
        )
      }
      NotiCareNotifications.showBlocked(
        applicationContext,
        pending.recordId.takeIf { historySaved },
        pending.result.score,
        historySaved,
        pending.result.level.wireValue,
        reported = shouldReportToCommunity,
      )
    }
  }

  private fun fingerprint(sourcePackage: String, text: String): String {
    val bytes = MessageDigest.getInstance("SHA-256")
      .digest("$sourcePackage\n$text".toByteArray(Charsets.UTF_8))
    return bytes.joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
  }

}

private object NotificationTextExtractor {
  fun extractText(notification: Notification, sourceId: String? = null): String? {
    val extras = notification.extras ?: return null
    val messages = messagingStyleMessages(extras)
    return NotificationInput.select(
      hasMessages = messages.isNotEmpty(),
      latestMessage = messages.asReversed().maxByOrNull { it.timestamp }?.text?.toString(),
      bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
      text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
      lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map(CharSequence::toString) ?: emptyList(),
      sourceId = sourceId,
    )
  }

  @Suppress("DEPRECATION")
  private fun messagingStyleMessages(extras: android.os.Bundle): List<Notification.MessagingStyle.Message> {
    val bundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
    return Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles)
  }

  @Suppress("DEPRECATION")
  fun extractSender(notification: Notification): String? {
    val extras = notification.extras ?: return null
    return NotificationInput.selectSender(
      isGroupConversation = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION),
      messagingStyleSender = messagingStyleMessages(extras).asReversed().maxByOrNull { it.timestamp }?.sender?.toString(),
      titleBig = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
      title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
      conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
    )
  }
}

internal object NotificationDeduplicator {
  private const val dedupeWindowMs = 2 * 60 * 1000L
  private const val maxEntries = 256
  private val recent = LinkedHashMap<String, Long>()

  @Synchronized
  fun isDuplicate(notificationKey: String, contentFingerprint: String, now: Long = System.currentTimeMillis()): Boolean {
    recent.entries.removeAll { (_, timestamp) -> now - timestamp > dedupeWindowMs }
    // A conversation notification can be updated with a new incoming message.
    // Only skip a repeat of the same content on that notification.
    val keyEntry = "notification:$notificationKey:$contentFingerprint"
    if (recent.containsKey(keyEntry)) return true
    recent[keyEntry] = now
    while (recent.size > maxEntries) recent.remove(recent.entries.first().key)
    return false
  }
}
