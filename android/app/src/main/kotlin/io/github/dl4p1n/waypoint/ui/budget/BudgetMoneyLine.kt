package io.github.dl4p1n.waypoint.ui.budget

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.core.budget.BudgetLinks
import io.github.dl4p1n.waypoint.data.budget.BudgetRepository
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

object MoneyLineTags {
  const val LINE = "todo-money-line"
  const val WEEK = "todo-money-week"
}

/**
 * The PC's one money line, "Safe to spend today: $12.00", only while there's some left. It opens Budget's Overview,
 * which says the rest. Home shows the same figure in its Money section.
 */
@Composable
fun BudgetMoneyLine(repo: BudgetRepository, onOpen: () -> Unit) {
  val lines = remember(repo) { repo.observe().map { BudgetLinks.safeToSpendLine(it, repo.now().toLocalDate(), repo.zone) }.flowOn(Dispatchers.Default) }
  val line by lines.collectAsStateWithLifecycle(initialValue = null)
  line?.let { LinkButton(it, onOpen, modifier = Modifier.padding(start = PageMargins.Start - 12.dp, end = PageMargins.End).testTag(MoneyLineTags.LINE)) }
}
