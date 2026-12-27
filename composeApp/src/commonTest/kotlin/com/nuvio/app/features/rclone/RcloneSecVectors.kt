package com.nuvio.app.features.rclone

/**
 * Vectors made by the real CLIs (files kept in ~/claude-tmp/nuvio-cloudlib/sec-vectors, commands in SEC.md):
 * rclone v1.76.0 `config encryption set` and openssl 3.0.13 `enc -aes-256-cbc -pbkdf2 -salt -a -A`.
 * The passwords are test values.
 */
internal object RcloneSecVectors {
    const val PASSWORD = "correct-horse-battery"
    const val P32_PASSWORD = "pässword?"
    val plainConf = "[box]\ntype = webdav\nurl = https://example.test/dav\nvendor = other\nuser = alice\npass = 6kXq2gq6b1XEgM9mHgxvMQ\n\n[café]\ntype = http\nurl = https://example.test/files\n"
    val rcloneEncrypted = "# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\nJcCdUJ6+PmUEE9y7eLRZTNvt76C09kZyJXxn0+3GzYYtzxTpCHk1MRL+IEqdThqjalpK3MPseBTQZRj1EMFLIMIhYxfkRgCF3sqVuMYZ4IJd4rWuhSJtMQwJ8W9dbSnTadjqQa4Igr2+/oSV0NXvwyfFNgJMjTRpWbFDR6Txh1Ph564gxV2rZZQnY2n6P1oTDLIPp7Ny5J/blo9yJxdqzL5s2q41kEib/tw8BeQIgtdrciUnRoFFsc1+uIcZEkJbujG4CV8S7wb/GJEi"
    val opensslBase64 = "U2FsdGVkX1+FSAcPXzl2/ZShm7paStS8KsEFk4pxteo9jlWE73EUWaLuIPivCViMdR8iDrx9V5aU4Cq4/eRbrUo/4i/6dS3Ptpi+JnVboX8QOdU5hAzBHTMmsOwGgtdV6TymZEcgtAmzG9LZSLX3rUhvzAwbWp9MVrdocTaJAHQOHO2e/5LogsTq+FlvjOWroUb2bDcfpLB7qn4IlfyNic/NzeL0kpbIwiVMnF/yednhPMLQthhOeWGm8NlLpnOm"
    val p32Conf = "[a]\ntype=http\n#1234567890123456\n"
    val opensslP32Base64 = "U2FsdGVkX19VAooU7lbDKutC+YQPXAoalAoP6YQ3AbhSxc78HujeCarpQqSQ1xlq8ELJNFKl0yabuG02pCvsmQ=="
}
