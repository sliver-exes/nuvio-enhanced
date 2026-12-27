package com.nuvio.app.features.rclone

/**
 * The in-app "Encrypt a config" action: turns text the person pastes or picks (never the saved config, which cannot be
 * exported) into one `NUVIOENC1:` string ([NuvioEncConfig]) that the import opens again with the same password.
 * Nothing here logs or keeps the text or the password.
 */
internal object RcloneConfigEncrypt {
    sealed interface Result {
        /** [text] is the encrypted string: safe to copy, share or paste anywhere. */
        class Ok(val text: String) : Result

        /** The input is not a plain or base64 rclone.conf with a remote (an encrypted text is not encrypted twice). */
        data object BadConfig : Result

        data object BadPassword : Result
    }

    fun encrypt(
        input: String,
        password: String,
        confirm: String,
        randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
    ): Result {
        if (password.isEmpty() || password != confirm) return Result.BadPassword
        val conf = RcloneConfigText.innerConf(input) ?: return Result.BadConfig
        return Result.Ok(NuvioEncConfig.encrypt(conf, password, randomBytes(16), randomBytes(AesGcm.NONCE_SIZE)))
    }
}
