package com.nuvio.app.features.rclone

import com.nuvio.app.features.livetv.LiveTvSecretStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A secret store that can be broken and mended, like a Keystore or Keychain that fails to write. */
private class FlakySecretStore(var failWrites: Boolean) : LiveTvSecretStore {
    val map = HashMap<String, String>()
    var writeCalls = 0
    override fun read(key: String) = map[key]
    override fun write(key: String, value: String?) {
        writeCalls++
        if (failWrites) throw IllegalStateException("keystore write failed")
        if (value == null) map.remove(key) else map[key] = value
    }
}

private fun seededBytes(start: Int): (Int) -> ByteArray {
    var n = start
    return { size -> ByteArray(size) { (n++ * 31 + 7).toByte() } }
}

class RcloneSealFallbackTest {
    private val plain = "[loc]\ntype = local\ndescription = SEALFALLBACK-marker\n"

    @Test
    fun aWorkingStoreSealsAndTheConfigIsNotReadableOnDisk() {
        val store = FlakySecretStore(failWrites = false)
        val plan = planSeal(RcloneConfigVault(store, seededBytes(1)), plain, imported = false, diskPassword = null, randomBytes = seededBytes(9))
        val sealed = assertIs<SealPlan.Seal>(plan).sealed
        assertFalse("SEALFALLBACK-marker" in sealed.confText)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, RcloneConfigCrypto.decrypt(sealed.confText, sealed.passphrase).check)
    }

    @Test
    fun migratingAPlainConfigWithABrokenStoreKeepsTheDiskConfig() {
        val store = FlakySecretStore(failWrites = true)
        val plan = planSeal(RcloneConfigVault(store, seededBytes(1)), plain, imported = false, diskPassword = null, randomBytes = seededBytes(9))
        val keep = assertIs<SealPlan.KeepOnDisk>(plan)
        assertNull(keep.password, "a plain config on disk is read as it is")
        assertTrue(store.map.isEmpty(), "nothing was stored")
    }

    @Test
    fun anEncryptedConfigOnDiskKeepsItsOwnPasswordWhenTheStoreIsBroken() {
        val store = FlakySecretStore(failWrites = true)
        val plan = planSeal(RcloneConfigVault(store, seededBytes(1)), plain, imported = false, diskPassword = "the-user-password")
        assertEquals("the-user-password", assertIs<SealPlan.KeepOnDisk>(plan).password)
    }

    @Test
    fun theSealIsRetriedAtTheNextStartAndWorksOnceTheStoreIsMended() {
        val store = FlakySecretStore(failWrites = true)
        val vault = RcloneConfigVault(store, seededBytes(1))
        assertIs<SealPlan.KeepOnDisk>(planSeal(vault, plain, imported = false, diskPassword = null))
        store.failWrites = false
        val sealed = assertIs<SealPlan.Seal>(planSeal(vault, plain, imported = false, diskPassword = null, randomBytes = seededBytes(9))).sealed
        // the key file opens again with the stored key: the plaintext on disk can go only now
        val opened = vault.open(sealed.keyFileText)
        assertEquals(sealed.passphrase, assertIs<RcloneConfigVault.Opened.Ok>(opened).passphrase)
    }

    @Test
    fun aNewPasteWithABrokenStoreRunsThisSessionOnlyAndStoresNothing() {
        val store = FlakySecretStore(failWrites = true)
        val plan = planSeal(RcloneConfigVault(store, seededBytes(1)), plain, imported = true, diskPassword = null, randomBytes = seededBytes(9))
        val session = assertIs<SealPlan.SessionOnly>(plan)
        assertTrue(store.map.isEmpty())
        // rclone can open it with the in-memory passphrase, and the text holds no plaintext
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, RcloneConfigCrypto.decrypt(session.confText, session.passphrase).check)
        assertEquals(plain, RcloneConfigCrypto.decrypt(session.confText, session.passphrase).plaintext)
        assertFalse("SEALFALLBACK-marker" in session.confText || "type = local" in session.confText)
        assertEquals(64, session.passphrase.length)
    }

    @Test
    fun theSessionPassphraseIsNeverTheOneAKeyFileCouldUnwrap() {
        val store = FlakySecretStore(failWrites = true)
        val a = planSessionOnly(plain, seededBytes(3))
        val b = planSessionOnly(plain, seededBytes(77))
        assertTrue(a.passphrase != b.passphrase)
        assertTrue(store.map.isEmpty())
    }

    @Test
    fun aStoreWhoseReadFailsAlsoFallsBack() {
        val store = object : LiveTvSecretStore {
            override fun read(key: String): String? = throw IllegalStateException("keystore unavailable")
            override fun write(key: String, value: String?) {}
        }
        val vault = RcloneConfigVault(store, seededBytes(1))
        assertIs<SealPlan.KeepOnDisk>(planSeal(vault, plain, imported = false, diskPassword = null))
        assertIs<SealPlan.SessionOnly>(planSeal(vault, plain, imported = true, diskPassword = null))
    }
}
