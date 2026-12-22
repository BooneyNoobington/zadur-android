package de.zadur.android

import android.app.Application
import de.zadur.android.platform.AndroidServerCertificateStore
import de.zadur.android.platform.AndroidServerTrustStore
import de.zadur.core.crypto.ServerCertificates
import de.zadur.core.crypto.ServerTrust
import de.zadur.core.git.JGitEngine
import de.zadur.core.git.MobileBook
import java.io.File

class ZadurApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        JGitEngine.configureRuntime(filesDir)
        val trust = AndroidServerTrustStore(this)
        ServerTrust.store = trust
        ServerCertificates.store = AndroidServerCertificateStore(this)
        if (!trust.hasRecords) {
            val booksDir = File(filesDir, "books")
            val knownServers = MobileBook.scanLibrary(booksDir).mapNotNull { it.serverAddress }
            trust.beginWith(knownServers)
        }
    }
}
