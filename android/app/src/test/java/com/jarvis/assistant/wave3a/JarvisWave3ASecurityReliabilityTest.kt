package com.jarvis.assistant.wave3a

import com.jarvis.assistant.data.SqliteWriteTransaction
import com.jarvis.assistant.privacy.KeystoreCorruptionRecovery
import com.jarvis.assistant.privacy.NetworkUrlPolicy
import com.jarvis.assistant.privacy.SecretLogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException

/**
 * Wave 3A deterministic, zero-Thread.sleep() JVM unit tests locking:
 * 1. WAL-safe, nested-transaction-safe SQLite write transaction coordinator.
 * 2. Secret log redaction (API keys, Bearer tokens, headers, query params).
 * 3. LAN-safe outbound URL/cleartext policy (IPv6 normalization + RFC1918 + public block).
 * 4. Keystore corruption single-retry recovery & truthful fallback.
 * 5. Static release-signing, keystore-removal, backup-rules, and manifest contract checks.
 */
class JarvisWave3ASecurityReliabilityTest {

    private class FakeLockException(msg: String) : RuntimeException(msg)

    private fun resolveRepoFile(relativeFromRoot: String): File {
        val direct = File(relativeFromRoot)
        if (direct.exists()) return direct
        val fromAppModule = File("../../$relativeFromRoot")
        if (fromAppModule.exists()) return fromAppModule
        val fromAndroidDir = File("../$relativeFromRoot")
        if (fromAndroidDir.exists()) return fromAndroidDir
        return direct
    }

    // --- 1. SQLite WAL-safe nested transaction helper ---

    @Test
    fun sqliteTx_usesNonExclusiveWhenWalEnabled_andExclusiveWhenDisabled() {
        var nonExcl = 0
        var excl = 0
        var committed = 0
        var ended = 0
        var inTx = false

        val walResult = SqliteWriteTransaction.execute(
            walEnabled = true,
            alreadyInTransaction = false,
            beginNonExclusive = { nonExcl++; inTx = true },
            beginExclusive = { excl++; inTx = true },
            setSuccessful = { committed++ },
            endTransaction = { ended++; inTx = false },
            stillInTransaction = { inTx },
            isMainThread = { false },
            sleeper = {}
        ) { "wal_ok" }

        assertEquals("wal_ok", walResult)
        assertEquals(1, nonExcl)
        assertEquals(0, excl)
        assertEquals(1, committed)
        assertEquals(1, ended)

        val rollbackResult = SqliteWriteTransaction.execute(
            walEnabled = false,
            alreadyInTransaction = false,
            beginNonExclusive = { nonExcl++; inTx = true },
            beginExclusive = { excl++; inTx = true },
            setSuccessful = { committed++ },
            endTransaction = { ended++; inTx = false },
            stillInTransaction = { inTx },
            isMainThread = { false },
            sleeper = {}
        ) { "rb_ok" }

        assertEquals("rb_ok", rollbackResult)
        assertEquals(1, nonExcl)
        assertEquals(1, excl)
        assertEquals(2, committed)
        assertEquals(2, ended)
    }

    @Test
    fun sqliteTx_retriesBoundedTimesOnLock_andNeverEndsTransactionWhenBeginThrows() {
        var beginCalls = 0
        var endCalls = 0
        var committed = 0
        val sleeps = mutableListOf<Long>()

        val result = SqliteWriteTransaction.execute(
            walEnabled = true,
            alreadyInTransaction = false,
            beginNonExclusive = {
                beginCalls++
                if (beginCalls < 3) throw FakeLockException("database is locked")
            },
            beginExclusive = {},
            setSuccessful = { committed++ },
            endTransaction = { endCalls++ },
            stillInTransaction = { true },
            isLockedException = { it is FakeLockException },
            isMainThread = { false },
            sleeper = { sleeps.add(it) },
            maxAttempts = 3
        ) { 42 }

        assertEquals(42, result)
        assertEquals(3, beginCalls)
        assertEquals(listOf(25L, 75L), sleeps)
        assertEquals(1, committed)
        // endTransaction called ONLY for the 3rd attempt that actually began
        assertEquals(1, endCalls)

        // When ALL attempts fail inside begin*, endTransaction must NEVER be called
        var failBeginCalls = 0
        var failEndCalls = 0
        try {
            SqliteWriteTransaction.execute(
                walEnabled = true,
                alreadyInTransaction = false,
                beginNonExclusive = {
                    failBeginCalls++
                    throw FakeLockException("still locked")
                },
                beginExclusive = {},
                setSuccessful = {},
                endTransaction = { failEndCalls++ },
                stillInTransaction = { true },
                isLockedException = { it is FakeLockException },
                isMainThread = { false },
                sleeper = {},
                maxAttempts = 3
            ) { "never" }
            fail("Expected FakeLockException")
        } catch (_: FakeLockException) {
            // expected
        }
        assertEquals(3, failBeginCalls)
        assertEquals(0, failEndCalls)
    }

    @Test
    fun sqliteTx_doesNotRetryWhenNestedOrOnMainThread_andRollsBackOnBodyError() {
        var nestedAttempts = 0
        var nestedEnds = 0
        val nestedSleeps = mutableListOf<Long>()
        try {
            SqliteWriteTransaction.execute(
                walEnabled = true,
                alreadyInTransaction = true,
                beginNonExclusive = {
                    nestedAttempts++
                    throw FakeLockException("nested busy")
                },
                beginExclusive = {},
                setSuccessful = {},
                endTransaction = { nestedEnds++ },
                stillInTransaction = { true },
                isLockedException = { it is FakeLockException },
                isMainThread = { false },
                sleeper = { nestedSleeps.add(it) }
            ) { Unit }
            fail("Expected FakeLockException")
        } catch (_: FakeLockException) {
            // expected
        }
        assertEquals(1, nestedAttempts)
        assertEquals(0, nestedEnds)
        assertTrue(nestedSleeps.isEmpty())

        var mainAttempts = 0
        try {
            SqliteWriteTransaction.execute(
                walEnabled = true,
                alreadyInTransaction = false,
                beginNonExclusive = {
                    mainAttempts++
                    throw FakeLockException("main busy")
                },
                beginExclusive = {},
                setSuccessful = {},
                endTransaction = {},
                stillInTransaction = { true },
                isLockedException = { it is FakeLockException },
                isMainThread = { true },
                sleeper = { fail("Must not sleep on Main thread") }
            ) { Unit }
            fail("Expected FakeLockException")
        } catch (_: FakeLockException) {
            // expected
        }
        assertEquals(1, mainAttempts)

        var committed = 0
        var ended = 0
        var inTx = false
        try {
            SqliteWriteTransaction.execute(
                walEnabled = true,
                alreadyInTransaction = false,
                beginNonExclusive = { inTx = true },
                beginExclusive = {},
                setSuccessful = { committed++ },
                endTransaction = { ended++; inTx = false },
                stillInTransaction = { inTx },
                isMainThread = { false },
                sleeper = {}
            ) { throw IllegalStateException("body boom") }
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // expected
        }
        assertEquals(0, committed)
        assertEquals(1, ended)
    }

    // --- 2. Secret log redaction ---

    @Test
    fun secretLogRedactor_masksApiKeysBearerHeadersAndQueryParams_preservingDiagnostics() {
        val raw = "HTTP 400 calling https://generativelanguage.googleapis.com/v1beta/models?key=AIzaSyD-EXAMPLEKEY1234567890ABCDE " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig x-goog-api-key: SECRETVAL123 pairing_token=abcdef123456 " +
            "reason=invalid_argument"
        val sanitized = SecretLogRedactor.redact(raw)

        assertFalse(sanitized.contains("AIzaSyD-EXAMPLEKEY1234567890ABCDE"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9.secret.sig"))
        assertFalse(sanitized.contains("SECRETVAL123"))
        assertFalse(sanitized.contains("abcdef123456"))
        assertTrue(sanitized.contains("HTTP 400"))
        assertTrue(sanitized.contains("Bearer [REDACTED]"))
        assertTrue(sanitized.contains("reason=invalid_argument"))
        assertTrue(sanitized.contains("x-goog-api-key: [REDACTED]"))
    }

    // --- 3. Network URL / cleartext policy ---

    @Test
    fun networkUrlPolicy_enforcesHttpsForInternet_andAllowsCleartextOnlyForLoopbackAndRfc1918() {
        // Encrypted always allowed
        assertTrue(NetworkUrlPolicy.isAllowedUrl("https://generativelanguage.googleapis.com/v1beta/models"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("wss://generativelanguage.googleapis.com/ws"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("https://example.com/api"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("wss://192.168.1.50:8765/ws"))

        // Loopback & RFC1918 cleartext allowed (including bracketed IPv6)
        assertTrue(NetworkUrlPolicy.isAllowedUrl("http://127.0.0.1:8080/health"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("ws://localhost:8765/ws"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("http://[::1]:8080/status"))
        assertTrue(NetworkUrlPolicy.isLoopbackOrPrivateLanHost("::1"))
        assertTrue(NetworkUrlPolicy.isLoopbackOrPrivateLanHost("[::1]"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("http://192.168.1.50:9000/ping"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("ws://10.0.0.5:8765/ws"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("http://172.16.0.2:8080/api"))
        assertTrue(NetworkUrlPolicy.isAllowedUrl("http://172.31.255.254:8080/api"))

        // Public cleartext & invalid schemes strictly rejected
        assertFalse(NetworkUrlPolicy.isAllowedUrl("http://example.com/login"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("ws://example.com/socket"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("http://172.32.0.1:8080/leak"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("http://172.15.255.255:8080/leak"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("http://8.8.8.8/dns"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("http://100.64.0.5/cgnat"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("ftp://192.168.1.50/file"))
        assertFalse(NetworkUrlPolicy.isAllowedUrl("javascript:alert(1)"))

        try {
            NetworkUrlPolicy.requireAllowedUrl("http://example.com/insecure")
            fail("Expected IOException for public cleartext URL")
        } catch (_: IOException) {
            // expected
        }
    }

    // --- 4. Keystore corruption recovery state machine ---

    @Test
    fun keystoreRecovery_recoversOnceForCryptoIoAndProviderFailures_andFallsBackWithoutLooping() {
        val recoverableErrors = listOf<Throwable>(
            GeneralSecurityException("AEADBadTagException"),
            ProviderException("keystore daemon unavailable"),
            IOException("corrupt protobuf payload")
        )
        for (err in recoverableErrors) {
            var attempts = 0
            var clearedPrefs = 0
            var deletedAlias = 0
            val res = KeystoreCorruptionRecovery.initializeWithRecovery(
                initializer = {
                    attempts++
                    if (attempts == 1) throw err else "recovered_store"
                },
                deleteCorruptedPrefs = { clearedPrefs++ },
                deleteKeystoreAlias = { deletedAlias++ },
                fallback = { "fallback_store" }
            )
            assertEquals("recovered_store", res.value)
            assertTrue(res.recoveredFromCorruption)
            assertFalse(res.usedFallback)
            assertEquals(2, attempts)
            assertEquals(1, clearedPrefs)
            assertEquals(1, deletedAlias)
        }

        // Permanent failure falls back truthfully after exactly ONE retry
        var permAttempts = 0
        var permClears = 0
        val fallbackRes = KeystoreCorruptionRecovery.initializeWithRecovery(
            initializer = {
                permAttempts++
                throw GeneralSecurityException("permanent failure")
            },
            deleteCorruptedPrefs = { permClears++ },
            deleteKeystoreAlias = {},
            fallback = { "safe_fallback" }
        )
        assertEquals("safe_fallback", fallbackRes.value)
        assertFalse(fallbackRes.recoveredFromCorruption)
        assertTrue(fallbackRes.usedFallback)
        assertEquals(2, permAttempts)
        assertEquals(1, permClears)

        // Non-crypto errors MUST propagate rather than being swallowed
        try {
            KeystoreCorruptionRecovery.initializeWithRecovery(
                initializer = { throw IllegalArgumentException("bug") },
                deleteCorruptedPrefs = { fail("must not wipe prefs for non-crypto bug") },
                deleteKeystoreAlias = { fail("must not delete alias for non-crypto bug") },
                fallback = { "never" }
            )
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // --- 5. Static security contract checks ---

    @Test
    fun staticContract_noHardcodedSigningPasswords_noCommittedKeystores_backupAndManifestProtected() {
        val buildGradle = resolveRepoFile("android/app/build.gradle")
        if (buildGradle.exists()) {
            val content = buildGradle.readText()
            assertFalse("Hardcoded store/key password found!", content.contains("\"jarvisandroid\""))
            assertFalse("Hardcoded key alias found!", content.contains("\"jarviskey\""))
            assertTrue(content.contains("JARVIS_KEYSTORE_PATH"))
            assertTrue(content.contains("JARVIS_KEYSTORE_PASSWORD"))
            assertTrue(content.contains("JARVIS_KEY_ALIAS"))
            assertTrue(content.contains("JARVIS_KEY_PASSWORD"))
            assertTrue(content.contains("verifyReleaseSigningSecrets"))
        }

        assertFalse(
            "Binary keystore must NOT be committed in repo",
            resolveRepoFile("android/app/jarvis-signing.keystore").exists()
        )
        assertFalse(
            "Base64 keystore must NOT be committed in repo",
            resolveRepoFile("android/app/jarvis-signing.keystore.base64").exists()
        )

        val backupRules = resolveRepoFile("android/app/src/main/res/xml/backup_rules.xml")
        if (backupRules.exists()) {
            val xml = backupRules.readText()
            assertTrue(xml.contains("<exclude domain=\"sharedpref\" path=\".\" />"))
            assertTrue(xml.contains("<exclude domain=\"database\" path=\".\" />"))
        }

        val dataExtraction = resolveRepoFile("android/app/src/main/res/xml/data_extraction_rules.xml")
        if (dataExtraction.exists()) {
            val xml = dataExtraction.readText()
            val cloudSection = xml.substringAfter("<cloud-backup>").substringBefore("</cloud-backup>")
            val transferSection = xml.substringAfter("<device-transfer>").substringBefore("</device-transfer>")
            assertTrue(cloudSection.contains("<exclude domain=\"sharedpref\" path=\".\" />"))
            assertTrue(cloudSection.contains("<exclude domain=\"database\" path=\".\" />"))
            assertTrue(transferSection.contains("<exclude domain=\"sharedpref\" path=\".\" />"))
            assertTrue(transferSection.contains("<exclude domain=\"database\" path=\".\" />"))
        }

        val manifest = resolveRepoFile("android/app/src/main/AndroidManifest.xml")
        if (manifest.exists()) {
            val xml = manifest.readText()
            assertTrue(xml.contains("android:allowBackup=\"false\""))
            assertFalse(xml.contains("android:usesCleartextTraffic=\"true\""))
            assertTrue(xml.contains("android:name=\".autoreply.JarvisInternalActionReceiver\""))
        }
    }
}
