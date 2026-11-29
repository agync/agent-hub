package dev.agync.agenthub.ui

import dev.agync.agenthub.model.ExportFile
import dev.agync.agenthub.model.SavedFile

/**
 * What only the host activity can do with a file: hand it to the share sheet through a content URI, and write it where the
 * person picks with the system save screen. The app asks for no storage permission.
 */
interface FileHandoff {
  /** Opens the system share sheet with [file] attached. False when there was nothing to open it with. */
  fun share(file: ExportFile): Boolean

  /** Opens the system save screen with the name filled in, and calls back with the saved file, or null when the person backed out. */
  fun save(file: ExportFile, done: (SavedFile?) -> Unit)

  fun open(saved: SavedFile)

  fun showInFiles()

  companion object {
    val None: FileHandoff =
      object : FileHandoff {
        override fun share(file: ExportFile) = false

        override fun save(file: ExportFile, done: (SavedFile?) -> Unit) = done(null)

        override fun open(saved: SavedFile) = Unit

        override fun showInFiles() = Unit
      }
  }
}
