package io.github.dl4p1n.waypoint.core.budget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC's bank-profiles.json read on the phone as the PC reads it (BankProfiles.cs). Every bank is made up. */
class BankProfilesTest {
  private val own =
    """
    // Made-up banks. Comments and trailing commas are fine.
    {
      "checking": { "name": "Northwind Bank checking", "shortName": "Checking", "savingsDescriptors": ["NORTHWIND SAVINGS"], },
      "card": { "name": "Contoso Card", "shortName": "Contoso" },
      "rewardsCard": { "name": "Northwind Rewards Card", "shortName": "Rewards" },
      "brokerage": { "name": "Fabrikam", "checkingDescriptors": ["FABRIKAM INV"] },
      "paymentApp": { "name": "Tailspin Pay", "checkingDescriptors": ["TAILSPIN PAY"] },
      "merchantNames": [["BLUEPLATE*", "Blue Plate"]],
    }
    """.trimIndent()

  @Test
  fun a_file_with_comments_and_trailing_commas_reads() {
    val profiles = BankProfiles.parse(own)!!
    assertEquals("Checking", profiles.shortNameOf("northwind bank CHECKING"))
    assertEquals("Contoso", profiles.shortNameOf("Contoso Card"))
    assertEquals("Rewards", profiles.shortNameOf("Northwind Rewards Card"))
    assertEquals("Old Store Card", profiles.shortNameOf("Old Store Card"))
    assertEquals(listOf("NORTHWIND SAVINGS"), profiles.savingsDescriptors)
    assertEquals("Fabrikam", profiles.brokerageName)
    assertEquals(listOf("BLUEPLATE*" to "Blue Plate"), profiles.merchantNames)
  }

  @Test
  fun what_a_file_leaves_out_keeps_the_built_in_value_and_null_means_none() {
    val profiles = BankProfiles.parse("""{ "CHECKING": { "Name": "Contoso Everyday", "ShortName": null } }""")!!
    assertEquals("Contoso Everyday", profiles.shortNameOf("Contoso Everyday"))
    // The built-in alert card has no short name, the built-in rewards card does.
    assertEquals("Contoso Card", profiles.shortNameOf("Contoso Card"))
    assertEquals("Lucerne Card", profiles.shortNameOf("Lucerne Card"))
    assertEquals(listOf("NORTHWIND SAVINGS"), profiles.savingsDescriptors)
    assertEquals("Fabrikam", profiles.brokerageName)
    assertEquals(listOf("FABRIKAM INV"), profiles.brokerageCheckingDescriptors)
    assertTrue(profiles.merchantNames.isEmpty())
  }

  @Test
  fun a_file_the_pc_would_not_take_reads_as_none() {
    assertNull(BankProfiles.parse("not json"))
    assertNull(BankProfiles.parse("""{ "checking": { "name": "" } }"""))
    assertNull(BankProfiles.parse("""{ "checking": { "name": "Contoso Card" } }"""))
    assertNull(BankProfiles.parse("""{ "merchantNames": [["ONLY ONE"]] }"""))
  }

  @Test
  fun the_brokerage_name_joins_the_transfer_words() {
    val profiles = BankProfiles.parse(own)!!
    assertTrue(profiles.savingWords.containsMatchIn("Fabrikam deposit"))
    assertTrue(profiles.transferWording.containsMatchIn("fabrikam inv 1234"))
    assertFalse(BankProfiles.NONE.savingWords.containsMatchIn("Fabrikam deposit"))
    assertTrue(BankProfiles.NONE.savingWords.containsMatchIn("brokerage top-up"))
  }

  @Test
  fun profiles_in_use_follow_the_ones_given_and_merchant_names_come_first() {
    assertSame(BankProfiles.NONE, BankProfiles.current)
    assertNotEquals("Blue Plate", MerchantName.clean("BLUEPLATE*DOWNTOWN"))
    BankProfiles.use(BankProfiles.parse(own)!!) {
      assertEquals("Blue Plate", MerchantName.clean("BLUEPLATE*DOWNTOWN"))
      assertTrue(SavingsPlan.isTransfer("Fabrikam deposit"))
    }
    assertFalse(SavingsPlan.isTransfer("Fabrikam deposit"))
  }
}
