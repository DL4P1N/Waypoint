package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.data.NoteEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime

/** Find anywhere over the shared database as the iPhone opens it: each page's rows as they are now. All made up. */
class FindStoreTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)

  @Test
  fun one_search_reads_every_page() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val todo = TodoStore(db) { now }
        val lists = ListsStore(db) { now }
        val find = FindStore(db, lists)
        assertFalse(find.hasBudget)

        val open = todo.add("Email the made up essay club")!!
        todo.finish(todo.add("Made up essay outline")!!.id)
        lists.createList("Packing")
        lists.addEntry("Packing", "Essay folder")
        db.notes().insert(NoteEntity(title = "Essay plan", body = "Outline", createdAt = "2026-11-01T09:00:00"))

        val result = find.look("essay")
        assertEquals(listOf(FoundPage.Todo, FoundPage.Lists, FoundPage.Notes, FoundPage.History), result.searched)
        assertEquals(
          listOf(
            "Email the made up essay club" to "To do",
            "Essay folder" to "Lists, Packing list",
            "Essay plan" to "Notes",
            "Made up essay outline" to "History, finished Dec 8",
          ),
          result.found.map { it.title to it.where },
        )
        assertEquals(FoundTarget.TodoItem(open.id), result.found[0].target)
        assertTrue(find.look("e").found.isEmpty())

        val withBudget = FindStore(db, lists) { _, _ -> listOf(FoundThing(FoundPage.Budget, "Made up shop", "", FoundTarget.Purchase(1))) }
        assertEquals(FoundPage.Budget, withBudget.look("essay").searched.last())
      }
    } finally {
      db.close()
    }
  }
}
