package com.danyal.vaultgallery

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.danyal.vaultgallery.security.SecureVault
import com.danyal.vaultgallery.security.SecureStoragePolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.KeyStore
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultRecoveryKeyInstrumentedTest {
    @Test fun acceptedPinRebuildsUnreadableCatalogWithoutChangingOriginals() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val namespace = "unreadable-catalog-${System.nanoTime()}"
        val root = File(context.cacheDir, namespace)
        val vault = SecureVault(context, root, namespace)
        val pin = "4816".toCharArray()
        val key = vault.setup(pin)
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest("${root.absolutePath}|$namespace".toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }
        val dbName = "secure-gallery-metadata-$fingerprint.db"
        val primary = context.getDatabasePath(dbName)
        val prefs = context.getSharedPreferences(namespace, android.content.Context.MODE_PRIVATE)
        try {
            val source = File(root, "generated.bin").apply { writeBytes(byteArrayOf(52, 17, 8)) }
            val item = vault.importGeneratedFile(key, source, "fixture.jpg", "image/jpeg", "Test album", 1, 1,
                storagePolicy = SecureStoragePolicy.LOCKED_ONLY)
            vault.setFavourite(key, item, true)
            vault.closeMetadata()

            val unreadable = ByteArray(8192) { 7 }
            primary.writeBytes(unreadable)
            val header = File(root, "vault-auth.vga")
            val index = File(root, "index.vgi")
            val savedHeader = header.readBytes()
            val savedIndex = index.readBytes()
            val oldPayload = vault.storageFile(item).readBytes()

            assertTrue(runCatching { vault.unlock("0000".toCharArray()) }.exceptionOrNull()
                is com.danyal.vaultgallery.security.IncorrectVaultCredential)
            assertTrue(!prefs.contains("active_recovery_catalog"))

            // Never use locked-only reconstruction for a vault with encrypted payloads.
            val encrypted = File(root, "encrypted-media/${java.util.UUID.randomUUID()}.vg").apply { writeBytes(byteArrayOf(99)) }
            index.writeBytes(savedIndex.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
            assertTrue(runCatching { vault.unlock(pin) }.isFailure)
            assertTrue(!prefs.contains("active_recovery_catalog"))
            assertTrue(primary.readBytes().contentEquals(unreadable))
            assertTrue(encrypted.readBytes().contentEquals(byteArrayOf(99)))
            assertTrue(encrypted.delete())
            index.writeBytes(savedIndex)

            val unlocked = vault.unlock(pin)
            try {
                val recoveredItem = vault.list(unlocked, validateEmpty = true).single()
                assertTrue(recoveredItem.id == item.id && recoveredItem.isFavourite && recoveredItem.albumName == "Test album")
                assertTrue(vault.storageFile(recoveredItem).readBytes().contentEquals(oldPayload))
                assertTrue(primary.readBytes().contentEquals(unreadable))
                assertTrue(header.readBytes().contentEquals(savedHeader) && index.readBytes().contentEquals(savedIndex))
                vault.setFavourite(unlocked, recoveredItem, false)
            } finally { unlocked.fill(0) }
            vault.closeMetadata()
            val reopened = SecureVault(context, root, namespace)
            val reopenedKey = reopened.unlock(pin)
            try {
                assertTrue(!reopened.list(reopenedKey).single().isFavourite)
            } finally {
                reopenedKey.fill(0)
                reopened.closeMetadata()
            }
        } finally {
            key.fill(0)
            pin.fill('\u0000')
            vault.closeMetadata()
            prefs.getString("active_recovery_catalog", null)?.let { context.deleteDatabase(it) }
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun confirmedPinCanListLockedPayloadsWhenNeitherCatalogCanBeRead() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val namespace = "locked-only-salvage-${System.nanoTime()}"
        val root = File(context.cacheDir, namespace)
        val vault = SecureVault(context, root, namespace)
        val pin = "4816".toCharArray()
        val key = vault.setup(pin)
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest("${root.absolutePath}|$namespace".toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }
        val dbName = "secure-gallery-metadata-$fingerprint.db"
        val primary = context.getDatabasePath(dbName)
        val prefs = context.getSharedPreferences(namespace, android.content.Context.MODE_PRIVATE)
        try {
            val picture = android.graphics.Bitmap.createBitmap(12, 8, android.graphics.Bitmap.Config.ARGB_8888)
            val source = File(root, "source.png")
            try {
                source.outputStream().use { assertTrue(picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { picture.recycle() }
            val item = vault.importGeneratedFile(key, source, "fixture.png", "image/png", "Old name", 12, 8,
                storagePolicy = SecureStoragePolicy.LOCKED_ONLY)
            vault.closeMetadata()
            val unreadable = ByteArray(8192) { 11 }
            primary.writeBytes(unreadable)
            val index = File(root, "index.vgi")
            val unreadableIndex = ByteArray(40) { 7 }
            index.writeBytes(unreadableIndex)
            assertTrue(runCatching { vault.unlock("0000".toCharArray()) }.isFailure)
            assertTrue(!prefs.contains("active_recovery_catalog"))
            val owner = vault.unlock(pin)
            try {
                val recovered = vault.list(owner, validateEmpty = true).single()
                assertTrue(vault.recoveredWithoutAlbumMetadata())
                assertTrue(recovered.id == item.id && recovered.mimeType == "image/png" && recovered.albumName == "Recovered media")
                assertTrue(recovered.width == 12 && recovered.height == 8)
                assertTrue(vault.storageFile(recovered).readBytes().contentEquals(source.readBytes()))
                assertTrue(index.readBytes().contentEquals(unreadableIndex))
                assertTrue(primary.readBytes().contentEquals(unreadable))
            } finally { owner.fill(0) }
        } finally {
            key.fill(0)
            pin.fill('\u0000')
            vault.closeMetadata()
            prefs.getString("active_recovery_catalog", null)?.let { context.deleteDatabase(it) }
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun catalogKeepsConcurrentAddsAndRollsBackWhenPortableSnapshotCannotPublish() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val suffix = "catalog-isolated-${System.nanoTime()}"
        val root = File(context.cacheDir, suffix)
        val first = SecureVault(context, root, suffix)
        val second = SecureVault(context, root, suffix)
        val master = first.setup("4826".toCharArray())
        val source = File(root, "fixture.bin").apply { writeBytes(byteArrayOf(1, 5, 7)) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val start = java.util.concurrent.CountDownLatch(1)
            val futures = listOf(first, second).mapIndexed { index, vault ->
                pool.submit<com.danyal.vaultgallery.security.SecureItem> {
                    start.await()
                    vault.importGeneratedFile(master, source, "item-$index.jpg", "image/jpeg", "Fixture", 1, 1,
                        storagePolicy = SecureStoragePolicy.LOCKED_ONLY)
                }
            }
            start.countDown()
            val items = futures.map { it.get(15, java.util.concurrent.TimeUnit.SECONDS) }
            assertTrue(first.list(master).map { it.id }.toSet() == items.map { it.id }.toSet())
            val index = File(root, "index.vgi")
            assertTrue(index.renameTo(File(root, "index-preserved.vgi")))
            assertTrue(index.mkdir())
            assertTrue(runCatching { second.setFavourite(master, items.first(), true) }.isFailure)
            val unchanged = first.list(master)
            assertTrue(unchanged.size == 2 && unchanged.none { it.isFavourite })
        } finally {
            pool.shutdownNow()
            first.closeMetadata()
            second.closeMetadata()
            master.fill(0)
            root.deleteRecursively()
        }
    }

    @Test fun resettingAnotherVaultCannotRemoveItsKeyAndMissingLocalKeyCanRecoverWithPin() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val suffix = System.nanoTime()
        val firstRoot = File(context.cacheDir, "key-isolation-first-$suffix")
        val secondRoot = File(context.cacheDir, "key-isolation-second-$suffix")
        val first = SecureVault(context, firstRoot, "key-isolation-first-$suffix")
        val second = SecureVault(context, secondRoot, "key-isolation-second-$suffix")
        val pin = "4826".toCharArray()
        fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val oldAliases = store().aliases().toList().toSet()
        val firstMaster = first.setup(pin)
        val firstAlias = (store().aliases().toList().toSet() - oldAliases).single {
            it.startsWith("${context.packageName}.secure-gallery-metadata-") && it.endsWith(".vault-device-wrap-v1")
        }
        try {
            val transfer = first.createTransferSession(firstMaster)
            val secondMaster = second.setup("7391".toCharArray())
            second.reset(secondMaster)
            val transferKey = first.openTransferSession(transfer)
            try {
                assertTrue(firstMaster.contentEquals(transferKey))
            } finally {
                transferKey.fill(0)
                first.destroyTransferSession(transfer)
            }
            store().deleteEntry(firstAlias)
            assertTrue(runCatching { first.unlock("7391".toCharArray()) }.isFailure)
            assertTrue(!store().containsAlias(firstAlias))
            val recovered = first.unlock(pin)
            try {
                assertTrue(recovered.contentEquals(firstMaster))
                assertTrue(store().containsAlias(firstAlias))
            } finally {
                recovered.fill(0)
            }
        } finally {
            first.reset(firstMaster)
            pin.fill('\u0000')
            firstRoot.deleteRecursively()
            secondRoot.deleteRecursively()
        }
    }

    @Test fun orphanedMediaBlocksSetupAndIsNeverTreatedAsAnEmptyVault() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val suffix = System.nanoTime()
        val root = File(context.cacheDir, "orphaned-vault-test-$suffix")
        val prefs = "orphaned-vault-test-$suffix"
        val vault = SecureVault(context, root, prefs)
        val payload = File(root, "locked-media/fixture.media").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val pin = "4826".toCharArray()
        try {
            assertTrue(vault.hasExistingVaultFiles())
            assertTrue(runCatching { vault.setup(pin) }.isFailure)
            assertTrue(!vault.isConfigured())
            assertTrue(payload.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        } finally {
            pin.fill('\u0000')
            vault.closeMetadata()
            root.deleteRecursively()
        }
    }

    @Test fun recoveryExportRoundTripsAndRejectsWrongPassphrase() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = File(context.cacheDir, "recovery-key-test-${System.nanoTime()}").apply { mkdirs() }
        val vault = SecureVault(context, root, "recovery-key-test-${System.nanoTime()}")
        val master = vault.setup("4826".toCharArray())
        try {
            val payload = vault.exportRecoveryKey(master, "correct horse battery staple".toCharArray())
            val recovered = vault.openRecoveryKey(payload, "correct horse battery staple".toCharArray())
            try {
                assertTrue(MessageDigest.isEqual(master, recovered))
            } finally {
                recovered.fill(0)
            }
            val rejected = runCatching { vault.openRecoveryKey(payload, "wrong passphrase value".toCharArray()) }.isFailure
            assertTrue(rejected)
            payload.fill(0)
        } finally {
            master.fill(0)
            vault.closeMetadata()
            root.deleteRecursively()
        }
    }

    @Test fun encryptedBackupRestoresMediaAndMetadataWithoutReplacingExistingItems() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val suffix = System.nanoTime()
        val sourceRoot = File(context.cacheDir, "backup-source-$suffix").apply { mkdirs() }
        val restoredRoot = File(context.cacheDir, "backup-restored-$suffix").apply { mkdirs() }
        val sourceVault = SecureVault(context, sourceRoot, "backup-source-$suffix")
        val restoredVault = SecureVault(context, restoredRoot, "backup-restored-$suffix")
        val sourceMaster = sourceVault.setup("4826".toCharArray())
        val restoredMaster = restoredVault.setup("7391".toCharArray())
        val firstBytes = ByteArray(96 * 1024) { (it % 251).toByte() }
        val secondBytes = ByteArray(127 * 1024) { ((it * 7) % 253).toByte() }
        val firstFile = File(context.cacheDir, "backup-first-$suffix.jpg").apply { writeBytes(firstBytes) }
        val secondFile = File(context.cacheDir, "backup-second-$suffix.mp4").apply { writeBytes(secondBytes) }
        try {
            sourceVault.importGeneratedFile(
                sourceMaster, firstFile, "first.jpg", "image/jpeg", "Camera", 1200, 900,
                storagePolicy = SecureStoragePolicy.ENCRYPTED,
            )
            sourceVault.importGeneratedFile(
                sourceMaster, secondFile, "second.mp4", "video/mp4", "Trips", 1920, 1080, 4000,
                storagePolicy = SecureStoragePolicy.LOCKED_ONLY,
            )
            val encoded = ByteArrayOutputStream()
            val exported = sourceVault.exportEncryptedBackup(
                sourceMaster,
                "correct horse battery staple".toCharArray(),
                encoded,
            )
            assertTrue(exported.itemCount == 2)
            val existing = restoredVault.importGeneratedFile(
                restoredMaster, firstFile, "existing.jpg", "image/jpeg", "Existing", 1200, 900,
                storagePolicy = SecureStoragePolicy.LOCKED_ONLY,
            )
            fun assertDestinationIntact() {
                val remaining = restoredVault.list(restoredMaster, includeTrashed = true)
                assertTrue(remaining.map { it.id } == listOf(existing.id))
                val actual = ByteArrayOutputStream()
                restoredVault.streamPlain(restoredMaster, remaining.single()) { bytes, count -> actual.write(bytes, 0, count) }
                assertTrue(firstBytes.contentEquals(actual.toByteArray()))
                assertTrue(restoredRoot.walk().none { it.isFile && it.name.endsWith(".tmp") })
            }
            val wrongPassphraseRejected = runCatching {
                restoredVault.restoreEncryptedBackup(
                    restoredMaster,
                    "wrong passphrase value".toCharArray(),
                    ByteArrayInputStream(encoded.toByteArray()),
                )
            }.isFailure
            assertTrue(wrongPassphraseRejected)
            val unsupportedSettings = encoded.toByteArray().also {
                // Version 1 writes an eight-byte magic and a four-byte version before the KDF setting.
                java.nio.ByteBuffer.wrap(it).putInt(12, 4)
            }
            val settingsError = runCatching {
                restoredVault.restoreEncryptedBackup(
                    restoredMaster, "correct horse battery staple".toCharArray(), ByteArrayInputStream(unsupportedSettings),
                )
            }.exceptionOrNull()
            assertTrue(settingsError?.message == "Unsupported backup key settings")
            assertTrue(runCatching {
                val damaged = encoded.toByteArray().let { it.copyOf(it.size - 1) }
                restoredVault.restoreEncryptedBackup(
                    restoredMaster, "correct horse battery staple".toCharArray(), ByteArrayInputStream(damaged),
                )
            }.isFailure)
            assertDestinationIntact()
            assertTrue(runCatching {
                restoredVault.restoreEncryptedBackup(
                    restoredMaster, "correct horse battery staple".toCharArray(),
                    ByteArrayInputStream(encoded.toByteArray()),
                ) { done, _ -> if (done > 0) throw java.io.IOException("Simulated interrupted write") }
            }.isFailure)
            assertDestinationIntact()
            val restored = restoredVault.restoreEncryptedBackup(
                restoredMaster,
                "correct horse battery staple".toCharArray(),
                ByteArrayInputStream(encoded.toByteArray()),
            )
            assertTrue(restored.itemCount == 2)
            val items = restoredVault.list(restoredMaster, includeTrashed = true).associateBy { it.name }
            assertTrue(items.keys == setOf("existing.jpg", "first.jpg", "second.mp4"))
            listOf("first.jpg" to firstBytes, "second.mp4" to secondBytes).forEach { (name, expected) ->
                val actual = ByteArrayOutputStream()
                restoredVault.streamPlain(restoredMaster, requireNotNull(items[name])) { bytes, count -> actual.write(bytes, 0, count) }
                assertTrue(expected.contentEquals(actual.toByteArray()))
            }
        } finally {
            sourceMaster.fill(0)
            restoredMaster.fill(0)
            sourceVault.closeMetadata()
            restoredVault.closeMetadata()
            firstFile.delete()
            secondFile.delete()
            sourceRoot.deleteRecursively()
            restoredRoot.deleteRecursively()
        }
    }
}
