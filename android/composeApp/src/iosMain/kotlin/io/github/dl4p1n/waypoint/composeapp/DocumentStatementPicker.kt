package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.budget.StatementFile
import io.github.dl4p1n.waypoint.composeapp.budget.StatementPicker
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeCommaSeparatedText
import platform.UniformTypeIdentifiers.UTTypePlainText
import platform.UniformTypeIdentifiers.UTTypeText
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * Budget's bank file import on the iPhone: the system's document picker (Files, iCloud Drive), as Android's own file
 * picker. It opens copies of the CSV or text files picked, so no permission is asked for and only those files are
 * read; each is read as the Android app reads one ([StatementFile.read]), off the main thread. [host] is the screen it
 * opens over. One picker at a time: a second tap while one is open, or while its files are being read, does nothing.
 */
class DocumentStatementPicker(private val host: () -> UIViewController?) : StatementPicker {
  // With the app's handler: a file that can't be read is written to the crash log, and doesn't close the app.
  private val scope = MainScope() + CrashLog.handler

  // UIKit keeps only a weak hold on its delegate, so the open picker's is kept here until it's done.
  private var delegate: Delegate? = null
  private var shown: UIDocumentPickerViewController? = null
  private var reading = false

  override fun pick(onPicked: (List<StatementFile>) -> Unit) {
    // Still open (it has a screen under it), or its files are still being read: this tap waits for nothing.
    if (reading || shown?.presentingViewController != null) return
    val screen = host() ?: return
    val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeCommaSeparatedText, UTTypePlainText, UTTypeText), asCopy = true)
    picker.allowsMultipleSelection = true
    val done =
      Delegate { urls ->
        delegate = null
        shown = null
        if (urls.isNotEmpty()) {
          reading = true
          scope.launch {
            try {
              val files = withContext(Dispatchers.IO) { urls.map(::read) }
              onPicked(files)
            } finally {
              reading = false
            }
          }
        }
      }
    delegate = done
    shown = picker
    picker.delegate = done
    var top = screen
    while (true) top = top.presentedViewController ?: break
    top.presentViewController(picker, animated = true, completion = null)
  }

  private class Delegate(private val done: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = done(didPickDocumentsAtURLs.filterIsInstance<NSURL>())

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = done(emptyList())
  }

  private companion object {
    fun read(url: NSURL): StatementFile {
      val name = url.lastPathComponent ?: "That file"
      val scoped = url.startAccessingSecurityScopedResource()
      try {
        val data = NSData.dataWithContentsOfURL(url) ?: return StatementFile.unreadable(name)
        return StatementFile.read(name, data.toByteArray())
      } finally {
        if (scoped) url.stopAccessingSecurityScopedResource()
        // The picker's copy is read whole into memory, so it goes now rather than sitting in the app's Inbox.
        url.path?.let { DocumentBackupFiles.forgetCopy(it) }
      }
    }

    @OptIn(ExperimentalForeignApi::class)
    fun NSData.toByteArray(): ByteArray {
      val size = length.toInt()
      val bytes = ByteArray(size)
      if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
      return bytes
    }
  }
}
