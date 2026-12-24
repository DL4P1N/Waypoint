package io.github.dl4p1n.waypoint.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import io.github.dl4p1n.waypoint.data.calendar.CalendarDao
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.TypeRuleDao
import io.github.dl4p1n.waypoint.data.calendar.TypeRuleEntity
import io.github.dl4p1n.waypoint.data.calendar.CalendarReadEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularScheduleDao
import io.github.dl4p1n.waypoint.data.cards.AfterThisEntity
import io.github.dl4p1n.waypoint.data.cards.CardDao
import io.github.dl4p1n.waypoint.data.cards.ReminderCardEntity
import io.github.dl4p1n.waypoint.data.evening.BedtimeMarkEntity
import io.github.dl4p1n.waypoint.data.evening.EveningDao
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import io.github.dl4p1n.waypoint.data.evening.WorkDateEntity
import io.github.dl4p1n.waypoint.data.evening.WorkHoursEntity
import io.github.dl4p1n.waypoint.data.extras.DoseDao
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.data.extras.FeedbackDao
import io.github.dl4p1n.waypoint.data.extras.FeedbackEntity
import io.github.dl4p1n.waypoint.data.extras.WaitingDao
import io.github.dl4p1n.waypoint.data.extras.WaitingOnEntity
import io.github.dl4p1n.waypoint.data.session.SavedSpotDao
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import io.github.dl4p1n.waypoint.data.session.SessionDao
import io.github.dl4p1n.waypoint.data.session.SessionEntity
import io.github.dl4p1n.waypoint.data.suggest.ReminderAnswerEntity
import io.github.dl4p1n.waypoint.data.suggest.SuggestionDao
import io.github.dl4p1n.waypoint.data.budget.ExpenseEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetCategoryEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetAccountEntity
import io.github.dl4p1n.waypoint.data.budget.MerchantRuleEntity
import io.github.dl4p1n.waypoint.data.budget.WaitEntity
import io.github.dl4p1n.waypoint.data.budget.OtherIncomeEntity
import io.github.dl4p1n.waypoint.data.budget.CheckingActivityEntity
import io.github.dl4p1n.waypoint.data.budget.CardPaymentEntity
import io.github.dl4p1n.waypoint.data.budget.ScheduleEntity
import io.github.dl4p1n.waypoint.data.budget.PayCalendarEntity
import io.github.dl4p1n.waypoint.data.budget.PayDepositEntity
import io.github.dl4p1n.waypoint.data.budget.CreditScoreEntity
import io.github.dl4p1n.waypoint.data.budget.NetWorthSnapshotEntity
import io.github.dl4p1n.waypoint.data.budget.BrokerageDepositEntity
import io.github.dl4p1n.waypoint.data.budget.ImportMatchEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentShareEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetDao
import io.github.dl4p1n.waypoint.data.sync.SyncClockEntity
import io.github.dl4p1n.waypoint.data.sync.SyncFieldEntity
import io.github.dl4p1n.waypoint.data.sync.SyncHeldEntity
import io.github.dl4p1n.waypoint.data.sync.SyncRowEntity

/**
 * Everything the app keeps, in one SQLite file on the phone. Nothing leaves it. The same database on Android and the
 * iPhone: the entities and DAOs are shared code, and only opening the file is each phone's own (WaypointDatabaseBuilder).
 *
 * To add a table: add its entity to the list below, a DAO getter, its name to Sync.TABLES, and a migration in
 * [SharedMigrations], which both phones run; then raise [VERSION] by one. See android/CONTRIBUTING-android.md.
 */
@Database(
  entities =
    [
      ItemEntity::class,
      ReminderEntity::class,
      HistoryEntity::class,
      SessionEntity::class,
      SavedSpotEntity::class,
      ReminderCardEntity::class,
      AfterThisEntity::class,
      ListEntity::class,
      ListEntryEntity::class,
      TodoFilterEntity::class,
      NoteEntity::class,
      NoteFolderEntity::class,
      DoseTakenEntity::class,
      WaitingOnEntity::class,
      FeedbackEntity::class,
      WorkHoursEntity::class,
      WorkDateEntity::class,
      BedtimeMarkEntity::class,
      PreferenceEntity::class,
      ReminderAnswerEntity::class,
      CalendarEntity::class,
      CalendarReadEntity::class,
      OccurrenceEntity::class,
      RegularEntryEntity::class,
      TypeRuleEntity::class,
      ExpenseEntity::class,
      BudgetCategoryEntity::class,
      BudgetAccountEntity::class,
      MerchantRuleEntity::class,
      WaitEntity::class,
      OtherIncomeEntity::class,
      CheckingActivityEntity::class,
      CardPaymentEntity::class,
      ScheduleEntity::class,
      PayCalendarEntity::class,
      PayDepositEntity::class,
      CreditScoreEntity::class,
      NetWorthSnapshotEntity::class,
      BrokerageDepositEntity::class,
      ImportMatchEntity::class,
      RepaymentEntity::class,
      RepaymentShareEntity::class,
      SyncClockEntity::class,
      SyncRowEntity::class,
      SyncFieldEntity::class,
      SyncHeldEntity::class,
      // Keep tombstones last, so clearing every table doesn't leave the others' tombstones behind.
      TombstoneEntity::class,
    ],
  version = WaypointDatabase.VERSION,
  exportSchema = true,
)
@ConstructedBy(WaypointDatabaseConstructor::class)
abstract class WaypointDatabase : RoomDatabase() {
  abstract fun items(): ItemDao

  abstract fun reminders(): ReminderDao

  abstract fun history(): HistoryDao

  /** The History page's reads, beside the history() writes. */
  abstract fun historyPage(): HistoryPageDao

  abstract fun sessions(): SessionDao

  abstract fun savedSpots(): SavedSpotDao

  abstract fun cards(): CardDao

  abstract fun lists(): ListDao

  abstract fun todoFilters(): TodoFilterDao

  abstract fun tombstones(): TombstoneDao

  abstract fun notes(): NoteDao

  abstract fun noteFolders(): NoteFolderDao

  abstract fun doses(): DoseDao

  abstract fun waiting(): WaitingDao

  abstract fun feedback(): FeedbackDao

  /** Find anywhere's reads. */
  abstract fun find(): FindDao

  /** What the suggestion on To do keeps and learns from. */
  abstract fun suggestion(): SuggestionDao

  /** Work hours, bedtime check-offs and the settings that sync with the PC. */
  abstract fun evening(): EveningDao

  /** Calendar links, how reading each went, and the occurrences read from them. */
  abstract fun calendars(): CalendarDao

  abstract fun regularSchedule(): RegularScheduleDao

  abstract fun typeRules(): TypeRuleDao

  abstract fun budget(): BudgetDao

  companion object {
    const val VERSION = 16
    const val FILE_NAME = "waypoint.db"
  }
}

/** Room writes this for each platform, so the database can be made without reflection (on the iPhone there is none). */
@Suppress("KotlinNoActualForExpect")
expect object WaypointDatabaseConstructor : RoomDatabaseConstructor<WaypointDatabase> {
  override fun initialize(): WaypointDatabase
}
