package __NOTICARE_PACKAGE__.bridge

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.flow.first

object BlockedSenderStore {
  private const val maxEntries = 1000

  fun normalize(sender: String): String =
    sender.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

  fun hash(sender: String, sourcePackage: String? = null): String {
    val scoped = sourcePackage?.let { "$it\n${normalize(sender)}" } ?: normalize(sender)
    return MessageDigest.getInstance("SHA-256")
      .digest(scoped.toByteArray(Charsets.UTF_8))
      .joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
  }

  suspend fun contains(context: Context, ownerScope: String, sender: String, sourcePackage: String): Boolean =
    matchesSender(read(context, ownerScope), sender, sourcePackage)

  suspend fun block(context: Context, ownerScope: String, sender: String, sourcePackage: String) {
    val scopedHash = hash(sender, sourcePackage)
    val senderHash = hash(sender)
    val hashesKey = hashesKey(ownerScope)
    val labelsKey = labelsKey(ownerScope)
    preferencesStore(context).edit { preferences ->
      val hashes = parseHashes(preferences[hashesKey]).filter { it != scopedHash }.toMutableList()
      hashes += scopedHash
      hashes += senderHash
      preferences[hashesKey] = hashes.distinct().takeLast(maxEntries).joinToString(",")

      val labels = parseLabels(preferences[labelsKey]).toMutableMap()
      labels[scopedHash] = normalize(sender)
      labels[senderHash] = normalize(sender)
      preferences[labelsKey] = encodeLabels(labels)
    }
  }

  suspend fun unblock(context: Context, ownerScope: String, senderHash: String) {
    val hashesKey = hashesKey(ownerScope)
    val labelsKey = labelsKey(ownerScope)
    preferencesStore(context).edit { preferences ->
      val hashes = parseHashes(preferences[hashesKey])
      val labels = parseLabels(preferences[labelsKey]).toMutableMap()
      val hashesToRemove = hashesForSender(senderHash, hashes, labels)
      preferences[hashesKey] = hashes.filterNot(hashesToRemove::contains).joinToString(",")
      hashesToRemove.forEach(labels::remove)
      preferences[labelsKey] = encodeLabels(labels)
    }
  }

  suspend fun list(context: Context, ownerScope: String): List<String> {
    val preferences = preferencesStore(context).data.first()
    val senderLabels = parseLabels(preferences[labelsKey(ownerScope)])
    val entries = parseHashes(preferences[hashesKey(ownerScope)]).filter { it.length == 64 }.distinct()
      .mapNotNull { senderHash -> senderLabels[senderHash]?.let { senderHash to it } }
    return distinctBySender(entries).map { (senderHash, sender) -> "$senderHash|$sender" }
  }

  internal fun matchesSender(hashes: Collection<String>, sender: String, sourcePackage: String): Boolean =
    hash(sender, sourcePackage) in hashes || hash(sender) in hashes

  internal fun distinctBySender(entries: List<Pair<String, String>>): List<Pair<String, String>> =
    entries.distinctBy { normalize(it.second) }

  internal fun hashesForSender(
    senderHash: String,
    hashes: List<String>,
    senderLabels: Map<String, String>,
  ): Set<String> {
    val sender = senderLabels[senderHash]?.let(::normalize) ?: return setOf(senderHash)
    return hashes.filter { hash -> senderLabels[hash]?.let(::normalize) == sender }.toSet() + senderHash
  }

  private suspend fun read(context: Context, ownerScope: String): List<String> =
    parseHashes(preferencesStore(context).data.first()[hashesKey(ownerScope)])

  private fun hashesKey(ownerScope: String) = stringPreferencesKey("sender-hashes.$ownerScope")
  private fun labelsKey(ownerScope: String) = stringPreferencesKey("sender-labels.$ownerScope")
  private fun parseHashes(value: String?): List<String> = value?.split(',')?.filter { it.isNotBlank() } ?: emptyList()

  private fun parseLabels(value: String?): Map<String, String> =
    value?.split(';')?.mapNotNull { entry ->
      val parts = entry.split('=', limit = 2)
      if (parts.size == 2) parts[0] to parts[1] else null
    }?.toMap() ?: emptyMap()

  private fun encodeLabels(labels: Map<String, String>): String =
    labels.entries.joinToString(";") { "${it.key}=${it.value.replace(";", " ").replace("=", " ")}" }
}
