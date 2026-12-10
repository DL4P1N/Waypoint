package io.github.dl4p1n.waypoint.core.budget

/** A whole word or phrase, as the PC's (?<![\p{L}])word(?![\p{L}]) matches it, case ignored. */
private fun wholeWord(word: String): Regex = Regex("(?<!\\p{L})" + Regex.escape(word) + "(?!\\p{L})", RegexOption.IGNORE_CASE)

/**
 * Eating out from a card export, ported from the PC's RestaurantPurchases. It goes in a food or eating-out category if
 * there is one. With none, it's left uncategorized, rather than put in Buffer, so it waits to be filed by hand.
 */
object RestaurantPurchases {
  /** The names card issuers give eating out. */
  val bankNames = listOf("Restaurants", "Restaurant", "Dining", "Food & Drink", "Food and Drink")

  /** Category names that mean eating out, best first, then words a name for it might have. */
  private val categoryNames = listOf("Meals out", "Eating out", "Restaurants", "Dining", "Food")
  private val categoryWords = listOf("eating out", "restaurant", "dining", "takeout", "take out", "food", "meal")

  /** Grocery shopping is food too, but it isn't eating out. */
  private val notEatingOut = listOf("grocer", "supermarket")

  /** Card point-of-sale prefixes only restaurants use, such as Toast's TST*. */
  private val restaurantPrefixes = listOf("TST*", "TST *")

  private val merchantWords = listOf(
    "restaurant", "pizza", "pizzeria", "grill", "diner", "cafe", "café", "coffee", "taco", "taqueria", "burger",
    "sushi", "ramen", "bbq", "barbecue", "bistro", "cantina", "deli", "bakery", "doordash", "uber eats",
    "ubereats", "grubhub", "postmates", "chipotle", "mcdonald's", "mcdonalds", "starbucks", "wendy's", "chick-fil-a",
    "panera", "domino's", "dominos", "subway", "taco bell", "kfc", "popeyes", "burger king", "five guys", "shake shack",
    "dunkin", "sonic drive", "arby's", "jimmy john's", "jersey mike's", "panda express", "little caesars",
    "papa john's", "pizza hut", "dairy queen", "jack in the box", "whataburger", "in-n-out", "culver's", "qdoba",
    "raising cane's", "zaxby's", "olive garden", "applebee's", "ihop", "denny's", "cracker barrel", "tim hortons",
  ).map(::wholeWord)

  fun isBankRestaurant(bankCategory: String?): Boolean = bankCategory != null && bankNames.any { it.equals(bankCategory.trim(), ignoreCase = true) }

  /** A merchant name that reads as somewhere to eat, for a purchase with no bank category. */
  fun looksLikeRestaurant(description: String): Boolean {
    val text = description.trim()
    if (restaurantPrefixes.any { text.startsWith(it, ignoreCase = true) }) return true
    // Whole words, so a deli is one and a delivery isn't.
    return merchantWords.any { it.containsMatchIn(text) }
  }

  /** The category here that means eating out, or null when there's none, which leaves the purchase uncategorized. */
  fun foodCategory(categories: List<String>): String? {
    for (preferred in categoryNames) categories.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
    return categories.firstOrNull { name -> categoryWords.any { name.contains(it, ignoreCase = true) } && notEatingOut.none { name.contains(it, ignoreCase = true) } }
  }
}

/**
 * Grocery shopping from a card export, by the store's name, ported from the PC's GroceryPurchases. It goes in a
 * groceries category when there is one.
 */
object GroceryPurchases {
  private val storeNames = listOf(
    "costco", "sam's club", "kroger", "safeway", "albertsons", "trader joe's",
    "trader joe", "whole foods", "wholefds", "aldi", "fred meyer", "winco", "sprouts", "fry's food", "ralphs",
    "publix", "h-e-b", "heb", "wegmans", "food lion", "giant eagle", "meijer", "hy-vee", "lidl",
    "fresh market", "natural grocers", "grocery outlet", "save mart", "vons", "king soopers", "food 4 less",
    "instacart", "stop & shop", "shoprite", "harris teeter", "piggly wiggly", "market basket", "smart & final",
    "winn-dixie", "jewel-osco", "food city", "stater bros", "hannaford", "raley's", "schnucks", "weis markets",
    "grocery", "groceries", "supermarket",
  ).map(::wholeWord)

  /** Category names that mean groceries, best first. */
  private val categoryNames = listOf("Groceries", "Grocery", "Food at home")

  fun looksLikeGrocery(description: String): Boolean = storeNames.any { it.containsMatchIn(description) }

  /** The category here that means groceries, or null when there's none. */
  fun groceryCategory(categories: List<String>): String? {
    for (preferred in categoryNames) categories.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
    return categories.firstOrNull { it.contains("grocer", ignoreCase = true) }
  }
}
