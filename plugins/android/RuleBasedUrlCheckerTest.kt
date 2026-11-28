package __NOTICARE_PACKAGE__.bridge

import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleBasedUrlCheckerTest {
  private val checker = RuleBasedUrlChecker()

  @Test
  fun officialAndOrdinarySitesAreSafe() {
    for (url in listOf("https://www.gcash.com/help", "https://m.maya.ph", "https://www.google.com/search?q=noticare")) {
      assertEquals(url, UrlCheckResult(UrlVerdict.SAFE, UrlReason.NONE), checker.check(url))
    }
  }

  @Test
  fun eachRiskSignHasItsReasonAndDetail() {
    assertEquals(UrlCheckResult(UrlVerdict.DANGEROUS, UrlReason.KNOWN_DANGEROUS), checker.check("https://test-dangerous-site.xyz/login"))
    assertEquals(UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.SHORTENER, "bit.ly"), checker.check("https://bit.ly/abc"))
    assertEquals(UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.RAW_IP, "192.168.1.20"), checker.check("http://192.168.1.20/pay"))
    assertEquals(UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNUSUAL_TLD, ".top"), checker.check("https://claim-reward.top"))
    assertEquals(
      UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.LOOKALIKE_BRAND, "BPI"),
      checker.check("https://bpi-secure-login.com/verify"),
    )
    assertEquals(
      UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.HIDDEN_DESTINATION),
      checker.check("https://www.gcash.com@evil.example/login"),
    )
  }

  @Test
  fun checksTheDestinationInsideGmailAndGoogleRedirectLinks() {
    val result = checker.check(
      "https://www.google.com/url?q=https://bit.ly/cancelbdo&source=gmail&ust=123&usg=abc",
    )

    assertEquals(UrlVerdict.SUSPICIOUS, result.verdict)
    assertEquals(UrlReason.SHORTENER, result.reason)
    assertEquals("bit.ly", result.detail)
    assertEquals("https://bit.ly/cancelbdo", result.effectiveUrl)
  }

  @Test
  fun decodesOutlookSafeLinksAndChecksTheirDestination() {
    val result = checker.check(
      "https://example.safelinks.protection.outlook.com/?url=https%3A%2F%2Fclaim-reward.top%2Fverify&data=abc",
    )

    assertEquals(UrlVerdict.SUSPICIOUS, result.verdict)
    assertEquals(UrlReason.UNUSUAL_TLD, result.reason)
    assertEquals(".top", result.detail)
    assertEquals("https://claim-reward.top/verify", result.effectiveUrl)
  }

  @Test
  fun followsSeveralEncodedRedirectLayers() {
    val outlookLink =
      "https://example.safelinks.protection.outlook.com/?url=https%3A%2F%2Fbit.ly%2Fcancelbdo"
    val googleLink =
      "https://www.google.com/url?q=${URLEncoder.encode(outlookLink, Charsets.UTF_8.name())}"

    val result = checker.check(googleLink)

    assertEquals(UrlVerdict.SUSPICIOUS, result.verdict)
    assertEquals(UrlReason.SHORTENER, result.reason)
    assertEquals("https://bit.ly/cancelbdo", result.effectiveUrl)
  }

  @Test
  fun doesNotTreatOrdinaryGoogleSearchQueriesAsRedirects() {
    assertEquals(
      UrlCheckResult(UrlVerdict.SAFE, UrlReason.NONE),
      checker.check("https://www.google.com/search?q=https://bit.ly/cancelbdo"),
    )
  }

  @Test
  fun knownRedirectWrappersWithoutAReadableTargetAreNotMarkedSafe() {
    val result = checker.check("https://www.google.com/url?source=gmail")

    assertEquals(UrlVerdict.SUSPICIOUS, result.verdict)
    assertEquals(UrlReason.UNREADABLE, result.reason)
  }

  @Test
  fun warningsReadNaturallyInBothLanguages() {
    val lookalike = UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.LOOKALIKE_BRAND, "GCash")
    assertEquals(
      "This link pretends to be GCash, but it isn't one of GCash's official websites.",
      LinkWarningCopy.English.reason(lookalike),
    )
    assertTrue(LinkWarningCopy.Tagalog.reason(lookalike).contains("GCash"))
    for (reason in UrlReason.values()) {
      val result = UrlCheckResult(UrlVerdict.SUSPICIOUS, reason, "x")
      assertTrue(reason.name, LinkWarningCopy.English.reason(result).isNotBlank())
      assertTrue(reason.name, LinkWarningCopy.Tagalog.reason(result).isNotBlank())
    }
  }

  @Test
  fun browserChooserCopyIsAvailableInBothLanguages() {
    assertEquals("Choose a browser", LinkWarningCopy.English.chooseBrowser)
    assertEquals("Open in Chrome", LinkWarningCopy.English.openInBrowser("Chrome"))
    assertEquals("Pumili ng browser", LinkWarningCopy.Tagalog.chooseBrowser)
    assertEquals("Buksan sa Chrome", LinkWarningCopy.Tagalog.openInBrowser("Chrome"))
    assertTrue(LinkWarningCopy.English.safeCaveat.contains("harmful links can still be marked safe"))
    assertTrue(LinkWarningCopy.English.safeCaveat.contains("continue only if you trust"))
    assertTrue(LinkWarningCopy.Tagalog.safeCaveat.contains("mamarkahang ligtas"))
    assertTrue(LinkWarningCopy.Tagalog.safeCaveat.contains("Mag-ingat"))
  }
}
