package com.example

import com.example.domain.TwoSourceMergeResult
import com.example.network.LmsSessionClient
import com.example.network.LmsSyncResult
import com.example.network.WebViewSessionPrepResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLHandshakeException
import javax.xml.parsers.DocumentBuilderFactory

class SslErrorAndSecurityConfigStage5Test {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("../$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate project file: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length
        }
        return count
    }

    @Test
    fun `SSL exceptions map to simple Persian message with isSslError true and zero raw Java text`() {
        val certPath = CertPathValidatorException("Trust anchor for certification path not found.")
        val handshake = SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.").apply {
            initCause(certPath)
        }
        val wrappedIo = IOException("wrapper io error", handshake)
        val certEx = CertificateException("Unacceptable certificate")

        listOf(handshake, wrappedIo, certPath, certEx).forEach { ex ->
            val mapped = LmsSessionClient.mapNetworkException("تقویم", ex)
            assertTrue("Expected isSslError=true for ${ex.javaClass.simpleName}", mapped.isSslError)
            assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, mapped.messageFa)
            assertFalse(mapped.messageFa.contains("CertPathValidatorException"))
            assertFalse(mapped.messageFa.contains("SSLHandshakeException"))
            assertFalse(mapped.messageFa.contains("Trust anchor"))
            assertFalse(mapped.messageFa.contains("خطای شبکه در مرحله"))
            assertTrue("Technical detail must be preserved in diagnosticSummary", mapped.diagnosticSummary.isNotBlank())
        }

        // Non-SSL IOException must keep isSslError=false and no stage prefix in messageFa
        val plainIo = LmsSessionClient.mapNetworkException("تقویم", IOException("Connection reset by peer"))
        assertFalse(plainIo.isSslError)
        assertFalse(plainIo.messageFa.contains("Connection reset"))
        assertFalse(plainIo.messageFa.contains("خطای شبکه در مرحله"))
        assertFalse(plainIo.messageFa.contains("تقویم"))
        assertTrue(plainIo.diagnosticSummary.contains("IOException"))
    }

    @Test
    fun `SSLException is caught before IOException and no auto-retry on SSL vs at most one on non-SSL`() = runTest {
        val source = resolveProjectFile("app/src/main/java/com/example/network/LmsSessionClient.kt").readText()
        val sslCatchIdx = source.indexOf("catch (e: SSLException)")
        val ioCatchIdx = source.indexOf("catch (e: IOException)")
        assertTrue("SSLException catch must exist", sslCatchIdx >= 0)
        assertTrue("IOException catch must exist", ioCatchIdx >= 0)
        assertTrue("SSLException MUST be caught before IOException", sslCatchIdx < ioCatchIdx)

        val client = LmsSessionClient()

        // SSL error -> ZERO automatic retry (exactly 1 attempt total)
        var sslAttempts = 0
        val sslResult = client.fetchAndParseCalendarWith(hasCredentials = true) {
            sslAttempts++
            LmsSessionClient.mapNetworkException("لاگین", SSLHandshakeException("CertPathValidatorException"))
        }
        assertEquals(1, sslAttempts)
        assertTrue(sslResult is LmsSyncResult.NetworkError && sslResult.isSslError)
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, (sslResult as LmsSyncResult.NetworkError).messageFa)
        assertFalse(LmsSessionClient.shouldAutoRetry(sslResult))

        // Non-SSL transient error -> AT MOST ONE automatic retry (exactly 2 attempts total)
        var transientAttempts = 0
        val transientResult = client.fetchAndParseCalendarWith(hasCredentials = true) {
            transientAttempts++
            LmsSessionClient.mapNetworkException("تقویم", IOException("temporary glitch"))
        }
        assertEquals(2, transientAttempts)
        assertTrue(transientResult is LmsSyncResult.NetworkError && !transientResult.isSslError)
        assertTrue(LmsSessionClient.shouldAutoRetry(transientResult))

        // Two-source merge & WebView prep paths must also suppress raw SSL text
        val mergeSsl = client.fetchAndParseMergedScheduleWith {
            throw SSLHandshakeException("CertPathValidatorException: Trust anchor not found")
        }
        assertTrue(mergeSsl is TwoSourceMergeResult.PartialFailure)
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, (mergeSsl as TwoSourceMergeResult.PartialFailure).reasonFa)
        assertFalse(mergeSsl.reasonFa.contains("CertPathValidatorException"))

        val prepSsl = client.ensureSessionForWebViewWith {
            throw SSLHandshakeException("CertPathValidatorException: Trust anchor not found")
        }
        assertTrue(prepSsl is WebViewSessionPrepResult.Failed)
        assertTrue((prepSsl as WebViewSessionPrepResult.Failed).isSslError)
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, prepSsl.reasonFa)
        assertFalse(prepSsl.reasonFa.contains("CertPathValidatorException"))
    }

    @Test
    fun `stage prefix appears exactly once and background SSL log uses exact SSL message`() {
        val stage = "خواندن تقویم"

        val sslErr = LmsSessionClient.mapNetworkException(stage, SSLHandshakeException("CertPathValidatorException"))
        val sslLog = LmsSessionClient.formatNetworkErrorLog(sslErr.stepFa, sslErr.messageFa, sslErr.isSslError)
        assertEquals("مرحله «$stage»: ${LmsSessionClient.SSL_ERROR_MESSAGE_FA}", sslLog)
        assertEquals(1, countOccurrences(sslLog, stage))
        assertEquals(0, countOccurrences(sslLog, "خطای شبکه در مرحله"))
        assertTrue(sslLog.contains(LmsSessionClient.SSL_ERROR_MESSAGE_FA))

        val netErr = LmsSessionClient.mapNetworkException(stage, IOException("reset"))
        val netLog = LmsSessionClient.formatNetworkErrorLog(netErr.stepFa, netErr.messageFa, netErr.isSslError)
        assertEquals(1, countOccurrences(netLog, stage))
        assertEquals(1, countOccurrences(netLog, "خطای شبکه در مرحله"))

        // Verify background sync in LmsAssistantApp uses formatNetworkErrorLog with isSslError
        val appSource = resolveProjectFile("app/src/main/java/com/example/LmsAssistantApp.kt").readText()
        assertTrue(appSource.contains("LmsSessionClient.formatNetworkErrorLog("))
        assertTrue(appSource.contains("خطای گواهی امنیتی (SSL)"))

        // Verify MainViewModel uses formatNetworkErrorLog and never duplicates the prefix
        val vmSource = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(vmSource.contains("formatNetworkErrorLog("))
        assertFalse(vmSource.contains("\"خطای شبکه در مرحله «\${result.stepFa}»: \${result.messageFa}\""))
    }

    @Test
    fun `network_security_config and AndroidManifest match strict TLS policy`() {
        val nscFile = resolveProjectFile("app/src/main/res/xml/network_security_config.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(nscFile)
        doc.documentElement.normalize()

        // base-config: cleartext false and ONLY system trust anchor
        val baseNodes = doc.getElementsByTagName("base-config")
        assertEquals(1, baseNodes.length)
        val baseElem = baseNodes.item(0) as org.w3c.dom.Element
        assertEquals("false", baseElem.getAttribute("cleartextTrafficPermitted"))
        val baseCerts = baseElem.getElementsByTagName("certificates")
        assertEquals(1, baseCerts.length)
        assertEquals("system", (baseCerts.item(0) as org.w3c.dom.Element).getAttribute("src"))

        // domain-config: ui.ac.ir including subdomains with system AND @raw/ui_lms_ca
        val domainConfigs = doc.getElementsByTagName("domain-config")
        assertEquals(1, domainConfigs.length)
        val dcElem = domainConfigs.item(0) as org.w3c.dom.Element
        assertEquals("false", dcElem.getAttribute("cleartextTrafficPermitted"))
        val domainElem = dcElem.getElementsByTagName("domain").item(0) as org.w3c.dom.Element
        assertEquals("true", domainElem.getAttribute("includeSubdomains"))
        assertEquals("ui.ac.ir", domainElem.textContent.trim())
        val dcCerts = dcElem.getElementsByTagName("certificates")
        val certSrcs = (0 until dcCerts.length).map { (dcCerts.item(it) as org.w3c.dom.Element).getAttribute("src") }.toSet()
        assertEquals(setOf("system", "@raw/ui_lms_ca"), certSrcs)

        // AndroidManifest references @xml/network_security_config and disables cleartext
        val manifest = resolveProjectFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
        assertTrue(manifest.contains("""android:usesCleartextTraffic="false""""))
    }

    @Test
    fun `ui_lms_ca PEM is valid Certum DV TLS G2 R39 CA and codebase has zero insecure SSL bypass`() {
        val pemFile = resolveProjectFile("app/src/main/res/raw/ui_lms_ca.pem")
        assertTrue(pemFile.exists())
        val pemText = pemFile.readText(Charsets.US_ASCII)
        assertTrue(pemText.contains("-----BEGIN CERTIFICATE-----"))
        assertTrue(pemText.contains("-----END CERTIFICATE-----"))

        // Must parse cleanly as X.509 intermediate CA (not leaf domain cert)
        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = pemFile.inputStream().use { certFactory.generateCertificate(it) as X509Certificate }
        val subjectDn = cert.subjectX500Principal.name
        assertTrue("Expected Certum DV TLS G2 R39 CA, got: $subjectDn", subjectDn.contains("Certum DV TLS G2 R39 CA"))
        assertTrue("Expected CA basicConstraints >= 0", cert.basicConstraints >= 0)
        assertTrue("Certificate must be valid well beyond 2026", cert.notAfter.time > 2_100_000_000_000L)

        // Scan all main Kotlin sources to guarantee zero TrustAll / SSL bypass / proceed()
        val mainSrcDir = resolveProjectFile("app/src/main/java")
        val forbiddenPatterns = listOf(
            "TrustAll",
            "X509TrustManager",
            "ALLOW_ALL_HOSTNAME_VERIFIER",
            "setDefaultHostnameVerifier",
            "hostnameVerifier { _, _ -> true }",
            "handler?.proceed()",
            "handler.proceed()"
        )
        mainSrcDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val content = file.readText()
            forbiddenPatterns.forEach { forbidden ->
                assertFalse(
                    "Forbidden insecure SSL pattern '$forbidden' found in ${file.path}",
                    content.contains(forbidden)
                )
            }
        }

        // SessionActivity must still strictly call handler?.cancel() in onReceivedSslError
        val sessionActivitySource = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        val sslOverrideIdx = sessionActivitySource.indexOf("override fun onReceivedSslError")
        assertTrue(sslOverrideIdx >= 0)
        val sslBlock = sessionActivitySource.substring(sslOverrideIdx, (sslOverrideIdx + 600).coerceAtMost(sessionActivitySource.length))
        assertTrue(sslBlock.contains("handler?.cancel()"))
        assertTrue(sslBlock.contains("SSL_ERROR_MESSAGE_FA"))
        assertFalse(sslBlock.contains("proceed()"))
    }
}
