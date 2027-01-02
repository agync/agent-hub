package dev.agync.agenthub

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.agync.agenthub.model.WebAddress
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import androidx.fragment.app.FragmentActivity
import dev.agync.agenthub.alerts.AlertIntents
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.nav.DeepLink
import dev.agync.agenthub.nav.Navigator
import dev.agync.agenthub.nav.Route
import dev.agync.agenthub.platform.CameraScanner
import dev.agync.agenthub.platform.KeystorePasswords
import dev.agync.agenthub.ui.AppRoot
import dev.agync.agenthub.model.ExportFile
import dev.agync.agenthub.ui.FileHandoff
import dev.agync.agenthub.ui.Platform
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.ui.screens.ProtectedGate

class MainActivity : FragmentActivity(), Platform {
  private val navigator = Navigator()
  private lateinit var passwords: KeystorePasswords
  private var notificationResult: ((Boolean) -> Unit)? = null

  private val notificationLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> notificationResult?.invoke(ok) }

  private var micResult: ((Boolean) -> Unit)? = null

  private val micLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> micResult?.invoke(ok); micResult = null }

  override val voiceModels: dev.agync.agenthub.data.VoiceModelManager
    get() = (application as AgentHubApp).voiceModels

  override val voice: dev.agync.agenthub.voice.VoiceKit by lazy {
    val app = application as AgentHubApp
    dev.agync.agenthub.voice.AndroidVoiceKit(
      this,
      prefs = { app.container.prefs.state.value },
      models = app.voiceModels,
    )
  }

  override fun requestMicrophone(onResult: (Boolean) -> Unit) {
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      onResult(true)
    } else {
      micResult = onResult
      micLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
  }

  private var pendingSave: Pair<ExportFile, (SavedFile?) -> Unit>? = null

  /** The system save screen, opened in Downloads with the name filled in. The app asks for no storage permission. */
  private class CreateDownload : ActivityResultContract<ExportFile, Uri?>() {
    override fun createIntent(context: Context, input: ExportFile): Intent =
      Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(input.mime).putExtra(Intent.EXTRA_TITLE, input.name)
        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == RESULT_OK) intent?.data else null
  }

  private val saveLauncher =
    registerForActivityResult(CreateDownload()) { uri ->
      val pending = pendingSave
      pendingSave = null
      if (pending == null) {
        // The app was recreated while the save screen was open, so there is nothing to write: do not leave an empty file in Downloads.
        if (uri != null) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
        return@registerForActivityResult
      }
      val (file, done) = pending
      if (uri == null) return@registerForActivityResult done(null)
      done(
        try {
          contentResolver.openOutputStream(uri, "wt")?.use { it.write(file.text.toByteArray(Charsets.UTF_8)) } ?: return@registerForActivityResult done(null)
          SavedFile(displayName(uri) ?: file.name, uri.toString(), file.mime)
        } catch (_: java.io.IOException) {
          runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
          null
        } catch (_: SecurityException) {
          null
        },
      )
    }

  private fun displayName(uri: Uri): String? =
    runCatching { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()

  override val files: FileHandoff =
    object : FileHandoff {
      override fun share(file: ExportFile): Boolean {
        // One shared file at a time, in the app's own cache: the one before it goes when the next is made.
        val dir = File(cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, file.name).apply { writeText(file.text) }
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", out)
        val send =
          Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, file.previewTitle).apply {
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        return try {
          startActivity(Intent.createChooser(send, file.previewTitle))
          true
        } catch (_: android.content.ActivityNotFoundException) {
          false
        }
      }

      override fun save(file: ExportFile, done: (SavedFile?) -> Unit) {
        pendingSave = file to done
        try {
          saveLauncher.launch(file)
        } catch (_: android.content.ActivityNotFoundException) {
          pendingSave = null
          done(null)
        }
      }

      override fun open(saved: SavedFile) {
        try {
          startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(saved.uri), saved.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
      }

      override fun showInFiles() {
        try {
          startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (_: android.content.ActivityNotFoundException) {
        }
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // What was handed to the share sheet last time, which may have been a protected artifact's plain text, does not stay.
    File(cacheDir, "shared").deleteRecursively()
    enableEdgeToEdge()
    passwords = KeystorePasswords(this)
    route(intent)
    val app = application as AgentHubApp
    setContent { AppRoot(app.container, this, navigator) }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    route(intent)
  }

  private fun route(intent: Intent?) {
    intent ?: return
    val app = application as AgentHubApp
    DeepLink.open(intent.getStringExtra(AlertIntents.EXTRA_ASK_ID), intent.getStringExtra(AlertIntents.EXTRA_HUB_ID), app.container.registry, navigator)
  }

  override fun onStart() {
    super.onStart()
    (application as AgentHubApp).alerts.sync()
  }

  override fun copy(label: String, text: String) {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
  }

  override fun shareText(title: String, text: String): Boolean {
    val send = Intent(Intent.ACTION_SEND)
      .setType("text/plain")
      .putExtra(Intent.EXTRA_SUBJECT, title)
      .putExtra(Intent.EXTRA_TEXT, text)
    return try {
      startActivity(Intent.createChooser(send, title))
      true
    } catch (_: android.content.ActivityNotFoundException) {
      false
    }
  }

  override fun openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
  }

  override fun openNotificationSettings() {
    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
  }

  override fun openWebApp(url: String) {
    // Only an address the hub reported and the app vetted (http or https) gets this far; the browser handles it.
    if (WebAddress.parse(url) == null) return
    try {
      startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: android.content.ActivityNotFoundException) {
    }
  }

  override fun requestNotifications(onResult: (Boolean) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
      onResult(true)
    } else {
      notificationResult = onResult
      notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  override suspend fun confirmWithFingerprint(reason: String): Boolean = passwords.confirm(reason)

  override fun setStayConnected(stay: Boolean) {
    (application as AgentHubApp).alerts.sync()
  }

  override val protectedGate: ProtectedGate =
    object : ProtectedGate {
      override suspend fun remembered(hubId: String, project: String): String? = passwords.recall(hubId, project)

      override suspend fun remember(hubId: String, project: String, password: String) {
        passwords.remember(hubId, project, password)
      }

      override suspend fun open(view: ArtifactView, password: String): String? {
        val sealed = view.sealed ?: return view.html
        return decrypt(sealed, password)
      }

      override suspend fun decrypt(sealed: dev.agync.agenthub.model.SealedArtifact, password: String): String? =
        try {
          dev.agync.agenthub.crypto.ArtifactCrypto.decrypt(password, sealed.envelope, sealed.ciphertext)
        } catch (_: dev.agync.agenthub.crypto.WrongPassword) {
          null
        } catch (_: dev.agync.agenthub.crypto.UnsupportedEnvelope) {
          null
        } catch (_: IllegalArgumentException) {
          null
        }
    }

  @Composable
  override fun Scanner(onScanned: (String) -> Unit, onDenied: () -> Unit) = CameraScanner(onScanned, onDenied)

}
