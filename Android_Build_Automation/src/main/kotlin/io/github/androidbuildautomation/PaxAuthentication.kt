package io.github.androidbuildautomation

import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipFile
import java.security.KeyFactory
import javax.crypto.Cipher

class PaxAuthentication(
    private val baseUrl: String,
    private val serverUsername: String,
    private val serverPassword: String,
    private val paxUsername: String,
    private val paxPassword: String
) {

    private val cookies = linkedMapOf<String, String>()

    private val basicAuthHeader: String by lazy {
        val credentials = "$serverUsername:$serverPassword"
        val encoded = Base64.getEncoder().encodeToString(
            credentials.toByteArray(StandardCharsets.UTF_8)
        )
        "Basic $encoded"
    }

    private data class HttpResult(
        val statusCode: Int, val body: String, val location: String?
    )


    private fun request(
        path: String,
        method: String = "GET",
        formData: Map<String, String>? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        multipart: Boolean = false
    ): HttpResult {

        val url = URL(baseUrl.trimEnd('/') + path)
        val connection = PaxSigningClient.openConnection(url.toString())

        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000

            connection.setRequestProperty("Authorization", basicAuthHeader)
            connection.setRequestProperty("Accept", "application/json, text/html, */*")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")

            extraHeaders.forEach { (name, value) ->
                connection.setRequestProperty(name, value)
            }

            if (cookies.isNotEmpty()) {
                connection.setRequestProperty(
                    "Cookie", cookies.entries.joinToString("; ") {
                        "${it.key}=${it.value}"
                    })
            }

            if (formData != null) {
                connection.doOutput = true

                if (multipart) {
                    val boundary = "----PAXBoundary${System.nanoTime()}"

                    connection.setRequestProperty(
                        "Content-Type", "multipart/form-data; boundary=$boundary"
                    )

                    val output = buildString {
                        formData.forEach { (key, value) ->
                            append("--$boundary\r\n")
                            append(
                                "Content-Disposition: form-data; name=\"$key\"\r\n"
                            )
                            append("\r\n")
                            append(value)
                            append("\r\n")
                        }

                        append("--$boundary--\r\n")
                    }

                    connection.outputStream.use {
                        it.write(output.toByteArray(StandardCharsets.UTF_8))
                    }
                } else {
                    connection.setRequestProperty(
                        "Content-Type", "application/x-www-form-urlencoded"
                    )

                    val encodedData = formData.entries.joinToString("&") {
                        "${encode(it.key)}=${encode(it.value)}"
                    }

                    connection.outputStream.use {
                        it.write(encodedData.toByteArray(StandardCharsets.UTF_8))
                    }
                }
            }

            val status = connection.responseCode

            connection.headerFields?.forEach { (header, values) ->
                if (header?.equals("Set-Cookie", ignoreCase = true) == true) {
                    values?.forEach { cookie ->
                        val firstPart = cookie.substringBefore(";")
                        val separator = firstPart.indexOf("=")

                        if (separator > 0) {
                            val name = firstPart.substring(0, separator).trim()
                            val value = firstPart.substring(separator + 1).trim()
                            cookies[name] = value
                        }
                    }
                }
            }

            val stream = if (status >= 400) {
                connection.errorStream
            } else {
                connection.inputStream
            }

            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""

            return HttpResult(
                statusCode = status,
                body = body,
                location = connection.getHeaderField("Location").orEmpty()
            )

        } finally {
            connection.disconnect()
        }
    }

    private fun encryptPaxPassword(password: String): String {

        val publicKeyBase64 =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCaDPx1NwZIPov0B28oNB9paXw6j4/+Co/dKz4r2+o323zb3QaMvwfhlNu6IJzhKesyqixxbeQYCZMcikd17SHdTThHYgDifxElFk3rd9i6iBhd+TQMuYgCvTc+orp+xH7gLVYka4oQK2NW9ytQVrOqd1QULKxf0mle1ADlr8uKNQIDAQAB"

        val keyBytes = Base64.getDecoder().decode(publicKeyBase64)

        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")

        cipher.init(Cipher.ENCRYPT_MODE, publicKey)

        val encrypted = cipher.doFinal(
            password.toByteArray(StandardCharsets.UTF_8)
        )

        return Base64.getEncoder().encodeToString(encrypted)
    }

    private fun extractMetaContent(
        html: String, metaName: String
    ): String {
        val metaTags = Regex(
            """<meta\b[^>]*>""", RegexOption.IGNORE_CASE
        )

        for (match in metaTags.findAll(html)) {
            val tag = match.value

            val name = Regex(
                """\bname\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE
            ).find(tag)?.groupValues?.get(1)

            if (name.equals(metaName, ignoreCase = true)) {
                return Regex(
                    """\bcontent\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE
                ).find(tag)?.groupValues?.get(1).orEmpty()
            }
        }

        return ""
    }


    fun login(): Boolean {

        require(serverUsername.isNotBlank()) {
            "Server Authentication username is required."
        }

        require(serverPassword.isNotBlank()) {
            "Server Authentication password is required."
        }

        require(paxUsername.isNotBlank()) {
            "PAX username is required."
        }

        require(paxPassword.isNotBlank()) {
            "PAX password is required."
        }

        // Step 1: Open login page using HTTP Basic Authentication.
        val loginPage = request("/login")

        if (loginPage.statusCode != 200) {
            throw IllegalStateException(
                "Could not open PAX login page. HTTP ${loginPage.statusCode}"
            )
        }

        // Step 2: Extract CSRF values from meta tags.
        val csrfToken = extractMetaContent(loginPage.body, "_csrf")
        val csrfHeader = extractMetaContent(loginPage.body, "_csrf_header")

        if (csrfToken.isBlank() || csrfHeader.isBlank()) {
            throw IllegalStateException(
                "Could not extract CSRF token or header from PAX login page."
            )
        }

        // Step 3: Encrypt password using the portal's RSA public key.
        val encryptedPassword = encryptPaxPassword(paxPassword)

        // Step 4: Send the same multipart AJAX request used by login.js.
        val loginResponse = request(
            path = "/login", method = "POST", formData = linkedMapOf(
                "username" to paxUsername, "password" to encryptedPassword
            ), extraHeaders = mapOf(
                csrfHeader to csrfToken, "Accept" to "application/json"
            ), multipart = true
        )

        if (loginResponse.statusCode !in 200..299) {
            throw IllegalStateException(
                "PAX login request failed. HTTP ${loginResponse.statusCode}"
            )
        }

        // Step 5: Check JSON success response.
        val success = Regex(
            """"success"\s*:\s*true""", RegexOption.IGNORE_CASE
        ).containsMatchIn(loginResponse.body)

        if (!success) {
            throw IllegalStateException(
                "PAX login rejected. HTTP ${loginResponse.statusCode}. " + "Response: ${
                    loginResponse.body.take(
                        500
                    )
                }"
            )
        }

        // Step 6: Verify authenticated session.
        val verification = request("/index")

        if (verification.statusCode != 200) {
            throw IllegalStateException(
                "PAX login succeeded but session verification failed. " + "HTTP ${verification.statusCode}. " + "Location: ${verification.location}"
            )
        }

        return true
    }


    private fun extractLoginForm(
        html: String
    ): Pair<String, Map<String, String>> {

        val formRegex = Regex(
            "<form\\b([^>]*)>(.*?)</form>", setOf(
                RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL
            )
        )

        val formMatch = formRegex.findAll(html).firstOrNull {
            it.value.contains(
                "name=\"username\"", ignoreCase = true
            ) && it.value.contains("name=\"password\"", ignoreCase = true)
        } ?: throw IllegalStateException(
            "Could not find PAX username/password login form."
        )

        val attributes = formMatch.groupValues[1]
        val content = formMatch.groupValues[2]

        val action = getAttribute(attributes, "action")?.takeIf { it.isNotBlank() } ?: "/login"

        val resolvedAction = if (action.startsWith("http")) {
            action.removePrefix(baseUrl.trimEnd('/'))
        } else {
            if (action.startsWith("/")) action else "/$action"
        }

        val fields = linkedMapOf<String, String>()

        val inputRegex = Regex(
            "<input\\b([^>]*)>", RegexOption.IGNORE_CASE
        )

        inputRegex.findAll(content).forEach { match ->
            val inputAttributes = match.groupValues[1]

            val name = getAttribute(inputAttributes, "name") ?: return@forEach

            val type = getAttribute(inputAttributes, "type") ?: "text"

            if (type.equals("hidden", ignoreCase = true) || name.equals(
                    "viewport", ignoreCase = true
                )
            ) {
                fields[name] = decodeHtml(
                    getAttribute(inputAttributes, "value") ?: ""
                )
            }
        }

        if (!fields.containsKey("_csrf")) {
            throw IllegalStateException(
                "PAX login page did not contain the expected CSRF token."
            )
        }

        return Pair(resolvedAction, fields)
    }

    // Gets the CSRF token from the signing page.
    private fun getSigningCsrfToken(): String {

        val response = request("/operator/signatures")

        if (response.statusCode != 200) {
            throw IllegalStateException(
                "Could not open signing page. HTTP ${response.statusCode}"
            )
        }

        val inputRegex = Regex(
            "<input\\b([^>]*)>", RegexOption.IGNORE_CASE
        )

        val csrfToken = inputRegex.findAll(response.body).mapNotNull { match ->
            val attributes = match.groupValues[1]

            if (getAttribute(attributes, "name") == "_csrf") {
                getAttribute(attributes, "value")?.let {
                    decodeHtml(it)
                }
            } else {
                null
            }
        }.firstOrNull { it.isNotBlank() }

        return csrfToken ?: throw IllegalStateException("Signing CSRF token not found.")
    }

    // Sends the APK to PAX for signing and returns its signing ID.
    fun submitSignature(apkFile: File): Long {

        require(apkFile.exists() && apkFile.isFile) {
            "APK file does not exist."
        }

        val csrf = getSigningCsrfToken()
        val boundary = "----PaxBoundary${UUID.randomUUID()}"

        val connection = PaxSigningClient.openConnection(
            "${baseUrl.trimEnd('/')}/operator/signatures"
        )

        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000

            connection.setRequestProperty("Authorization", basicAuthHeader)

            if (cookies.isNotEmpty()) {
                connection.setRequestProperty(
                    "Cookie", cookies.entries.joinToString("; ") {
                        "${it.key}=${it.value}"
                    })
            }

            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty(
                "Content-Type", "multipart/form-data; boundary=$boundary"
            )

            connection.outputStream.use { output ->

                fun writeText(value: String) {
                    output.write(
                        value.toByteArray(StandardCharsets.UTF_8)
                    )
                }

                fun writeField(name: String, value: String) {
                    writeText("--$boundary\r\n")
                    writeText(
                        "Content-Disposition: form-data; name=\"$name\"\r\n\r\n"
                    )
                    writeText("$value\r\n")
                }

                writeField("_csrf", csrf)
                writeField("kmmId", "836")
                writeField("signFileTypeId", "1")
                writeField("osName", "PaxMe")
                writeField("remark", "")

                writeText("--$boundary\r\n")
                writeText(
                    "Content-Disposition: form-data; " + "name=\"file\"; filename=\"${apkFile.name}\"\r\n"
                )
                writeText(
                    "Content-Type: application/vnd.android.package-archive\r\n\r\n"
                )

                apkFile.inputStream().use {
                    it.copyTo(output)
                }

                writeText("\r\n--$boundary--\r\n")
            }

            val status = connection.responseCode

            val stream = if (status >= 400) {
                connection.errorStream
            } else {
                connection.inputStream
            }

            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""

            if (status !in 200..299) {
                throw IllegalStateException(
                    "PAX signing failed: HTTP $status"
                )
            }

            if (!Regex("\"success\"\\s*:\\s*true").containsMatchIn(body)) {
                throw IllegalStateException(
                    "PAX rejected signing request: $body"
                )
            }

            return Regex("\"data\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toLongOrNull()
                ?: throw IllegalStateException("Signing ID not found.")

        } finally {
            connection.disconnect()
        }
    }

    // Downloads the signed APK and validates it before saving.
    fun downloadSignedApk(
        signId: Long, originalApk: File
    ): File {

        require(signId > 0) {
            "Invalid signing ID."
        }

        val parent =
            originalApk.parentFile ?: throw IllegalStateException("APK parent folder not found.")

        val outputFile = File(
            parent, "${originalApk.nameWithoutExtension}-signed.apk"
        )

        val tempFile = File(
            parent, ".${outputFile.name}.tmp"
        )

        val connection = PaxSigningClient.openConnection(
            "${baseUrl.trimEnd('/')}/operator/logs/apps/download/$signId/signed"
        )

        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000

            connection.setRequestProperty("Authorization", basicAuthHeader)

            if (cookies.isNotEmpty()) {
                connection.setRequestProperty(
                    "Cookie", cookies.entries.joinToString("; ") {
                        "${it.key}=${it.value}"
                    })
            }

            val status = connection.responseCode

            if (status != 200) {
                throw IllegalStateException(
                    "Signed APK download failed: HTTP $status"
                )
            }

            connection.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }

            val valid = try {
                ZipFile(tempFile).use {
                    it.getEntry("AndroidManifest.xml") != null
                }
            } catch (_: Exception) {
                false
            }

            if (!valid) {
                throw IllegalStateException(
                    "Downloaded file is not a valid APK."
                )
            }

            Files.move(
                tempFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING
            )

            return outputFile

        } finally {
            connection.disconnect()
            tempFile.delete()
        }
    }

    private fun getAttribute(
        attributes: String, name: String
    ): String? {

        val regex = Regex(
            """(?:^|\s)${Regex.escape(name)}\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE
        )

        return regex.find(attributes)?.groupValues?.get(1)
    }

    private fun decodeHtml(value: String): String {
        return value.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">")
    }

    private fun encode(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
    }
}
