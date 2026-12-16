package io.github.dl4p1n.waypoint.composeapp

import platform.Foundation.NSURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject

/**
 * Backup's files on the iPhone, through the system's document picker (Files, iCloud Drive), as Android's own file
 * picker: [export] saves a copy of a backup where the person picks, and [pick] opens a copy of the file picked, so no
 * permission is asked for and only that file is read. [host] is the screen it opens over. One picker at a time.
 */
class DocumentBackupFiles(private val host: () -> UIViewController?) {
  // UIKit keeps only a weak hold on its delegate, so the open picker's is kept here until it's done.
  private var delegate: Delegate? = null
  private var shown: UIDocumentPickerViewController? = null

  /** Offers the file at [path] to be saved where the person picks; [done] gets the name it was saved as, or null. */
  fun export(path: String, done: (String?) -> Unit) {
    val picker = UIDocumentPickerViewController(forExportingURLs = listOf(NSURL.fileURLWithPath(path)), asCopy = true)
    if (!present(picker) { urls -> done(urls.firstOrNull()?.let { it.lastPathComponent ?: path.substringAfterLast('/') }) }) done(null)
  }

  /** Opens the picker for one backup file; [picked] gets the path of a copy the app can read. Nothing on Cancel. */
  fun pick(picked: (String) -> Unit) {
    val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeData), asCopy = true)
    picker.allowsMultipleSelection = false
    present(picker) { urls -> urls.firstOrNull()?.path?.let(picked) }
  }

  private fun present(picker: UIDocumentPickerViewController, onDone: (List<NSURL>) -> Unit): Boolean {
    if (shown?.presentingViewController != null) return false
    val screen = host() ?: return false
    val done =
      Delegate { urls ->
        delegate = null
        shown = null
        onDone(urls)
      }
    delegate = done
    shown = picker
    picker.delegate = done
    var top = screen
    while (true) top = top.presentedViewController ?: break
    top.presentViewController(picker, animated = true, completion = null)
    return true
  }

  private class Delegate(private val done: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = done(didPickDocumentsAtURLs.filterIsInstance<NSURL>())

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = done(emptyList())
  }
}
