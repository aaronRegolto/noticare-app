package __NOTICARE_PACKAGE__.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedSenderStoreTest {
  @Test
  fun senderBlockMatchesAcrossSourcesUsingTheNormalizedName() {
    val hashes = listOf(
      BlockedSenderStore.hash("Tung Sahur", "com.android.messaging"),
      BlockedSenderStore.hash("Tung Sahur"),
    )

    assertTrue(BlockedSenderStore.matchesSender(hashes, " tung   sahur ", "com.facebook.orca"))
    assertFalse(BlockedSenderStore.matchesSender(hashes, "Different sender", "com.facebook.orca"))
  }

  @Test
  fun listCollapsesScopedAndUnscopedHashesForTheSameSender() {
    val entries = listOf(
      "scoped-hash" to "Tung Sahur",
      "legacy-hash" to "tung   sahur",
    )

    assertEquals(
      listOf("scoped-hash" to "Tung Sahur"),
      BlockedSenderStore.distinctBySender(entries),
    )
  }

  @Test
  fun unblockingASenderRemovesAllHashesForThatNormalizedName() {
    val labels = mapOf(
      "scoped-hash" to "Tung Sahur",
      "legacy-hash" to "tung   sahur",
      "other-hash" to "Different sender",
    )

    assertEquals(
      setOf("scoped-hash", "legacy-hash"),
      BlockedSenderStore.hashesForSender("scoped-hash", labels.keys.toList(), labels),
    )
  }
}
