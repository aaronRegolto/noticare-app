package __NOTICARE_PACKAGE__.bridge

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * The current [UrlChecker]: a hard-coded blocklist plus a handful of simple,
 * explainable heuristics. No network access and no on-device ML yet — both
 * can be added later as additional [UrlChecker] implementations without
 * touching [LinkHandlerActivity].
 */
class RuleBasedUrlChecker : UrlChecker {

    override fun check(rawUrl: String): UrlCheckResult = check(rawUrl, emptySet(), 0)

    private fun check(rawUrl: String, visited: Set<String>, depth: Int): UrlCheckResult {
        val normalized = UrlNormalizer.normalize(rawUrl)
        val host = normalized.host
            ?: return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNREADABLE, effectiveUrl = rawUrl)
        val canonicalUrl = rawUrl.trim()
        if (canonicalUrl in visited) {
            return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNREADABLE, effectiveUrl = rawUrl)
        }

        val directResult = checkHost(rawUrl, normalized, host)
        val redirects = RedirectUrlExtractor.extract(rawUrl, host)
        if (redirects.unreadable) {
            return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNREADABLE, effectiveUrl = rawUrl)
        }
        if (redirects.urls.isEmpty()) return directResult
        if (depth >= MAX_REDIRECT_DEPTH) {
            return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNREADABLE, effectiveUrl = rawUrl)
        }

        val nextVisited = visited + canonicalUrl
        val nestedResults = redirects.urls.map { target -> target to check(target, nextVisited, depth + 1) }
        val (nestedUrl, nestedResult) = nestedResults.maxBy { severity(it.second.verdict) }
        val effectiveUrl = nestedResult.effectiveUrl ?: nestedUrl
        return if (severity(nestedResult.verdict) > 0 && severity(nestedResult.verdict) >= severity(directResult.verdict)) {
            nestedResult.copy(effectiveUrl = effectiveUrl)
        } else {
            directResult.copy(effectiveUrl = effectiveUrl)
        }
    }

    private fun checkHost(rawUrl: String, normalized: NormalizedUrl, host: String): UrlCheckResult {
        if (DANGEROUS_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return UrlCheckResult(UrlVerdict.DANGEROUS, UrlReason.KNOWN_DANGEROUS)
        }
        if (normalized.hasAtInAuthority) return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.HIDDEN_DESTINATION)
        URL_SHORTENERS.firstOrNull { host == it || host.endsWith(".$it") }?.let {
            return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.SHORTENER, it)
        }
        if (isRawIpAddress(host)) return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.RAW_IP, host)
        unusualTldSuffix(host)?.let { tld -> return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.UNUSUAL_TLD, tld) }
        lookalikeBrand(host)?.let { brand ->
            return UrlCheckResult(UrlVerdict.SUSPICIOUS, UrlReason.LOOKALIKE_BRAND, BRAND_NAMES[brand] ?: brand)
        }
        return UrlCheckResult(UrlVerdict.SAFE, UrlReason.NONE)
    }

    private fun severity(verdict: UrlVerdict): Int = when (verdict) {
        UrlVerdict.SAFE -> 0
        UrlVerdict.SUSPICIOUS -> 1
        UrlVerdict.DANGEROUS -> 2
    }

    private fun isRawIpAddress(host: String): Boolean {
        return IPV4_PATTERN.matches(host) || (host.startsWith("[") && host.endsWith("]"))
    }

    private fun unusualTldSuffix(host: String): String? =
        UNUSUAL_TLDS.firstOrNull { tld -> host.endsWith(tld) }

    /** Returns the brand name being imitated, or null if [host] is safe or is an official domain. */
    private fun lookalikeBrand(host: String): String? {
        for ((brand, officialDomains) in PH_BRAND_OFFICIAL_DOMAINS) {
            val isOfficial = officialDomains.any { official -> host == official || host.endsWith(".$official") }
            if (isOfficial) continue
            if (host.contains(brand)) return brand
        }
        return null
    }

    companion object {
        private const val MAX_REDIRECT_DEPTH = 5

        private val IPV4_PATTERN = Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")

        // Fake domains reserved for testing the flow end-to-end (see the app's testing
        // instructions for the matching `adb` commands). None of these resolve to a real site.
        private val DANGEROUS_HOSTS = setOf(
            "test-dangerous-site.xyz",
            "noticare-test-dangerous.com",
            "fake-phishing-test.click",
        )

        private val URL_SHORTENERS = setOf(
            "bit.ly",
            "tinyurl.com",
            "t.co",
            "goo.gl",
            "is.gd",
            "ow.ly",
            "buff.ly",
            "rebrand.ly",
            "cutt.ly",
            "shorturl.at",
        )

        private val UNUSUAL_TLDS = setOf(
            ".xyz",
            ".top",
            ".icu",
            ".tk",
            ".gq",
            ".cf",
            ".ml",
            ".work",
            ".click",
            ".country",
            ".loan",
            ".men",
        )

        // Brand name to substring-match against a host, mapped to that brand's real
        // domains. A host that mentions the brand but doesn't match (or belong to a
        // subdomain of) one of these is flagged as a possible lookalike.
        // How each brand is written in a warning ("GCash", not the matched "gcash").
        private val BRAND_NAMES = mapOf(
            "gcash" to "GCash",
            "maya" to "Maya",
            "bdo" to "BDO",
            "bpi" to "BPI",
            "lazada" to "Lazada",
            "shopee" to "Shopee",
            "lbc" to "LBC",
        )

        private val PH_BRAND_OFFICIAL_DOMAINS = mapOf(
            "gcash" to setOf("gcash.com"),
            "maya" to setOf("maya.ph", "paymaya.com"),
            "bdo" to setOf("bdo.com.ph"),
            "bpi" to setOf("bpi.com.ph", "bpiexpressonline.com"),
            "lazada" to setOf("lazada.com.ph", "lazada.com"),
            "shopee" to setOf("shopee.ph", "shopee.com"),
            "lbc" to setOf("lbcexpress.com"),
        )
    }
}

private data class RedirectExtraction(val urls: List<String>, val unreadable: Boolean)

private object RedirectUrlExtractor {
    private val redirectParameters = setOf(
        "url",
        "u",
        "target",
        "dest",
        "destination",
        "redirect",
        "redirect_url",
        "redirect_uri",
        "continue",
        "next",
        "link",
        "adurl",
        "out",
        "external_url",
        "click_url",
    )
    private val nestedUrlPattern = Regex("""(?i)(?:https?://|//)[^\s<>"'`]+""")
    private val schemePattern = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")

    fun extract(rawUrl: String, host: String): RedirectExtraction {
        val trimmed = rawUrl.trim().replace("&amp;", "&")
        val withScheme = if (schemePattern.containsMatchIn(trimmed)) trimmed else "http://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull()
        val path = uri?.rawPath.orEmpty()
        val isGoogleRedirect = (host == "google.com" || host.endsWith(".google.com")) &&
            (path.equals("/url", ignoreCase = true) || path.startsWith("/url/", ignoreCase = true))
        val isKnownWrapper = isGoogleRedirect ||
            host == "safelinks.protection.outlook.com" ||
            host.endsWith(".safelinks.protection.outlook.com") ||
            host == "urldefense.proofpoint.com" ||
            host.endsWith(".urldefense.com")

        if (uri == null) return RedirectExtraction(emptyList(), unreadable = isKnownWrapper)

        val urls = uri.rawQuery.orEmpty()
            .split('&')
            .flatMap { parameter ->
                val rawName = parameter.substringBefore('=')
                val name = decodeRepeatedly(rawName).lowercase(Locale.ROOT).replace('-', '_')
                val isRedirectParameter = name in redirectParameters || (isGoogleRedirect && name == "q")
                if (!isRedirectParameter) return@flatMap emptyList()

                val rawValue = parameter.substringAfter('=', missingDelimiterValue = "")
                val decodedValue = decodeRepeatedly(rawValue).replace("&amp;", "&")
                nestedUrlPattern.findAll(decodedValue)
                    .mapNotNull { match ->
                        match.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '}')
                            .takeIf(String::isNotBlank)
                            ?.let { if (it.startsWith("//")) "https:$it" else it }
                    }
                    .toList()
            }
            .filter { it.isNotBlank() }
            .distinct()

        return RedirectExtraction(urls, unreadable = isKnownWrapper && urls.isEmpty())
    }

    private fun decodeRepeatedly(value: String): String {
        var decoded = value
        repeat(MAX_DECODE_PASSES) {
            val next = runCatching { URLDecoder.decode(decoded, Charsets.UTF_8.name()) }.getOrNull() ?: return decoded
            if (next == decoded) return decoded
            decoded = next
        }
        return decoded
    }

    private const val MAX_DECODE_PASSES = 3
}
