package com.weiboreopen.core

import java.io.File
import java.io.FileNotFoundException

/** Test-only construction: the production AtomicFile reader must recover a surviving backup. */
fun fixtureAccountVault(
    directory: File,
    cipher: VaultCipher,
    rejectExistingRead: () -> Boolean = { false },
    retainBackupOnDelete: () -> Boolean,
): AccountVault =
    AccountVault(directory, cipher) { file ->
        val delegate = JvmVaultFile(file)
        object : VaultFile by delegate {
            override fun isDefinitelyAbsent(): Boolean = delegate.isDefinitelyAbsent()

            override fun readFully(): ByteArray {
                if (file.name == "accounts.bin" && file.isFile && rejectExistingRead()) {
                    throw FileNotFoundException("Synthetic existing-file read rejection")
                }
                return if (File(file.path + ".bak").isFile) AndroidVaultFile(file).readFully() else delegate.readFully()
            }

            override fun delete() {
                if (file.name == "accounts.bin" && retainBackupOnDelete()) {
                    val backup = File(file.path + ".bak")
                    file.copyTo(backup, overwrite = true)
                    check(file.delete())
                    // Model an AtomicFile.delete returning normally with its backup still present.
                } else {
                    delegate.delete()
                }
            }
        }
    }
