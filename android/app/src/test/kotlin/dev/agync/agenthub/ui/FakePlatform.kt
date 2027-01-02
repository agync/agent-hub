package dev.agync.agenthub.ui

import androidx.compose.runtime.Composable
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.ExportFile
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.model.SealedArtifact
import dev.agync.agenthub.ui.screens.ProtectedGate

/** A platform that records what the app asks of it. */
class FakePlatform(var fingerprintOk: Boolean = true) : Platform {
  val copied = mutableListOf<Pair<String, String>>()
  val sharedText = mutableListOf<Pair<String, String>>()
  var notificationAnswer = true
  var settingsOpened = 0
  var stay: Boolean? = null
  val fingerprintAsked = mutableListOf<String>()

  /** The project password the phone remembers, when it does. */
  var rememberedPassword: String? = null

  /** The share sheet and save screen, recording what was handed to them. */
  val handedOver = FakeFiles()

  override val files: FileHandoff get() = handedOver

  override fun copy(label: String, text: String) { copied += label to text }

  override fun shareText(title: String, text: String): Boolean {
    sharedText += title to text
    return true
  }

  override fun openAppSettings() { settingsOpened++ }

  override fun openNotificationSettings() { settingsOpened++ }

  val openedWeb = mutableListOf<String>()

  /** Whether the last [ProtectedGate.open] ran on the main thread; null until it ran. */
  @Volatile var openedOnMain: Boolean? = null

  override fun openWebApp(url: String) { openedWeb += url }

  override fun requestNotifications(onResult: (Boolean) -> Unit) = onResult(notificationAnswer)

  override suspend fun confirmWithFingerprint(reason: String): Boolean { fingerprintAsked += reason; return fingerprintOk }

  /** Runs as the app asks the platform to follow the setting: where the real one reads what is stored. */
  var onStayConnected: () -> Unit = {}

  override fun setStayConnected(stay: Boolean) { this.stay = stay; onStayConnected() }

  /** What the microphone prompt answers, and how many times it was shown. */
  var micAnswer = true
  var micAsked = 0

  override fun requestMicrophone(onResult: (Boolean) -> Unit) {
    micAsked++
    voice.allowed = micAnswer
    onResult(micAnswer)
  }

  override val voice = dev.agync.agenthub.voice.FakeVoiceKit()

  override val protectedGate: ProtectedGate =
    object : ProtectedGate {
      override suspend fun remembered(hubId: String, project: String): String? = rememberedPassword

      override suspend fun remember(hubId: String, project: String, password: String) = Unit

      override suspend fun open(view: ArtifactView, password: String): String? {
        openedOnMain = android.os.Looper.myLooper() === android.os.Looper.getMainLooper()
        return view.sealed?.let { decrypt(it, password) }
      }

      override suspend fun decrypt(sealed: SealedArtifact, password: String): String? =
        runCatching { dev.agync.agenthub.crypto.ArtifactCrypto.decrypt(password, sealed.envelope, sealed.ciphertext) }.getOrNull()
    }

  @Composable
  override fun Scanner(onScanned: (String) -> Unit, onDenied: () -> Unit) = Unit
}

/** Files handed to the system: what the share sheet got, and what the save screen wrote when the person picked a place. */
class FakeFiles : FileHandoff {
  val shared = mutableListOf<ExportFile>()
  val saved = mutableListOf<ExportFile>()
  val opened = mutableListOf<SavedFile>()
  var shownInFiles = 0

  /** What the person does at the save screen: pick a place, or back out. */
  var picks = true

  override fun share(file: ExportFile): Boolean { shared += file; return true }

  override fun save(file: ExportFile, done: (SavedFile?) -> Unit) {
    if (!picks) return done(null)
    saved += file
    done(SavedFile(file.name, "content://downloads/" + file.name, file.mime))
  }

  override fun open(saved: SavedFile) { opened += saved }

  override fun showInFiles() { shownInFiles++ }
}
