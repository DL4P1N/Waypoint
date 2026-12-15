package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.budget.StatementFile

/**
 * The phone's own file picker for Budget's "Import card or bank CSV...": it opens, and hands the files picked to
 * [pick]'s callback already read ([StatementFile.read]); nothing when the picker is cancelled. Only the files picked
 * are read, and nothing is sent anywhere. The iPhone's is a document picker (iosMain's DocumentStatementPicker); a
 * screen with none says to import on the PC.
 */
fun interface StatementPicker {
  fun pick(onPicked: (List<StatementFile>) -> Unit)
}
