package com.smartboard.formmonitor

import java.net.URI
import java.util.Locale

/**
 * Conservative Google Forms status detection.
 * A page is considered OPEN only when it is the actual /viewform page and
 * contains both a formResponse submission action and a Google Forms field token.
 */
internal object FormStatusDetector {

    data class Result(val status: String, val details: String)

    fun detect(finalUrl: String, html: String): Result {
        val uri = runCatching { URI(finalUrl) }.getOrNull()
        val path = uri?.path.orEmpty().trimEnd('/').lowercase(Locale.US)
        val host = uri?.host.orEmpty().lowercase(Locale.US)

        val visibleText = html
            .replace(Regex("<script\\b[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style\\b[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("’", "'")
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.US)

        val closedMessages = listOf(
            "this form isn't accepting responses",
            "this form is no longer accepting responses",
            "this form is not accepting responses",
            "this form isn't accepting any responses",
            "this form is not accepting any responses",
            "attendance is closed now"
        )

        if (path.endsWith("/closedform") || closedMessages.any(visibleText::contains)) {
            return Result("CLOSED", "Google Forms reports that responses are closed")
        }

        if (host == "accounts.google.com" ||
            visibleText.contains("sign in to continue") ||
            visibleText.contains("you need permission")
        ) {
            return Result("UNKNOWN", "The form requires sign-in or permission")
        }

        val hasViewFormUrl = path.endsWith("/viewform")
        val hasResponseAction = Regex(
            "<form\\b[^>]*\\baction\\s*=\\s*['\"][^'\"]*formResponse[^'\"]*['\"]",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(html)
        val hasGoogleFormToken = Regex(
            "\\bname\\s*=\\s*['\"](?:fbzx|entry\\.\\d+)['\"]",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(html)

        if (hasViewFormUrl && hasResponseAction && hasGoogleFormToken) {
            return Result("OPEN", "The response form and submission fields are present")
        }

        return Result("UNKNOWN", "The page did not contain enough evidence to determine its status")
    }
}
