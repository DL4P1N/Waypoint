package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncStore
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

private fun hex(text: String) = PairCrypto.unhex(text)

private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

/** crypto.json: verifier, proofs, fingerprint, group hash, the note copy uid and the typed code's values. */
object CryptoVectors {
  private val file by lazy { SyncFiles.load("vectors/crypto.json") }

  fun run(case: SyncVectorCase) {
    val top = file
    val deviceKey = hex(top.str("deviceKey"))
    val pairingKey = hex(top.str("pairingKey"))
    val pairingId = hex(top.str("pairingId"))
    val groupId = hex(top.str("groupId"))
    val deviceId = top.str("deviceId")
    val certificate = hex(top.str("certificate"))
    val verifier = PairCrypto.verifier(deviceKey)
    val fingerprint = PairCrypto.fingerprint(certificate)
    val e = case.json
    when {
      case.id == "expect" -> {
        assertEquals(e.str("verifier"), PairCrypto.hex(verifier))
        assertEquals(e.str("verifierBase64Url"), B64.encode(verifier))
        assertEquals(e.str("fingerprint"), PairCrypto.hex(fingerprint))
        assertEquals(e.str("fingerprintBase64Url"), B64.encode(fingerprint))
        assertEquals(e.str("pairingKeyBase64Url"), B64.encode(pairingKey))
        assertEquals(e.str("pairingIdBase64Url"), B64.encode(pairingId))
        assertEquals(e.str("groupIdBase64Url"), B64.encode(groupId))
        assertEquals(e.str("deviceKeyBase64Url"), B64.encode(deviceKey))
        assertEquals(e.str("stampDevice"), deviceId.take(8))
        assertEquals(e.str("groupHash"), PairCrypto.groupHash(groupId))
        assertEquals(e.str("phoneMessage"), PairCrypto.hex(PairCrypto.pairMessage("phone", pairingId, groupId, fingerprint, deviceId, verifier)))
        assertEquals(e.str("phoneProof"), PairCrypto.hex(PairCrypto.phoneProof(pairingKey, pairingId, groupId, fingerprint, deviceId, verifier)))
        assertEquals(e.str("pcMessage"), PairCrypto.hex(PairCrypto.pairMessage("pc", pairingId, groupId, fingerprint, deviceId, verifier)))
        assertEquals(e.str("pcAnswer"), PairCrypto.hex(PairCrypto.pcAnswer(pairingKey, pairingId, groupId, fingerprint, deviceId, verifier)))
      }
      case.id.startsWith("fields") -> {
        val parts = e.getValue("parts").jsonArray.map { hex(it.jsonPrimitive.content) }
        assertEquals(e.str("hex"), PairCrypto.hex(PairCrypto.fields(*parts.toTypedArray())))
      }
      case.id.startsWith("noteCopies") -> assertEquals(e.str("expect"), SyncJson.noteCopyUid(e.str("uid"), e.str("stamp")))
      case.id == "typed" -> {
        val code = hex(e.str("code"))
        assertEquals(e.str("shown"), TypedCode.format(code))
        val typed = PairCrypto.typed(code)
        assertEquals(e.str("key"), PairCrypto.hex(typed.key))
        assertEquals(e.str("id"), PairCrypto.hex(typed.id))
        assertEquals(e.str("find"), typed.find)
        // A typed code's proofs are the QR's with its key and id, and an empty group id.
        assertEquals(e.str("phoneMessage"), PairCrypto.hex(PairCrypto.pairMessage("phone", typed.id, ByteArray(0), fingerprint, deviceId, verifier)))
        assertEquals(e.str("phoneProof"), PairCrypto.hex(PairCrypto.phoneProof(typed.key, typed.id, ByteArray(0), fingerprint, deviceId, verifier)))
        assertEquals(e.str("pcAnswer"), PairCrypto.hex(PairCrypto.pcAnswer(typed.key, typed.id, ByteArray(0), fingerprint, deviceId, verifier)))
      }
      else -> fail("A crypto case this runner doesn't know: ${case.id}")
    }
  }
}

/** qr.json: the pairing QR, read and written, and the typed code. */
object QrVectors {
  private val now by lazy { SyncFiles.load("vectors/qr.json").getValue("now").jsonPrimitive.long }

  fun run(case: SyncVectorCase) {
    val e = case.json
    when {
      case.id.startsWith("format") -> assertEquals(e.str("expect"), PairCode.format(invite(e.getValue("fields").jsonObject)))
      case.id.startsWith("parse") -> {
        val read = PairCode.parse(e.str("text"), now)
        val error = e["error"]?.jsonPrimitive?.content
        if (error != null) assertEquals(PairRead.Problem(error), read)
        else {
          val ok = read as? PairRead.Ok ?: return fail("Expected a code, got $read")
          assertEquals(e.getValue("expect"), fields(ok.invite))
        }
      }
      case.id.startsWith("typed.format") -> assertEquals(e.str("expect"), TypedCode.format(hex(e.str("code"))))
      case.id.startsWith("typed.parse") -> {
        val read = TypedCode.parse(e.str("text"))
        val expect = e["expect"]?.jsonPrimitive?.content
        if (expect == null) assertNull(e.str("error"), read) else assertEquals(expect, read?.let(PairCrypto::hex))
      }
      else -> fail("A qr case this runner doesn't know: ${case.id}")
    }
  }

  private fun invite(f: JsonObject) =
    PairInvite(
      version = f.getValue("v").jsonPrimitive.int,
      group = B64.decode(f.str("group"))!!,
      device = f.str("device"),
      name = f.str("name"),
      fingerprint = B64.decode(f.str("fingerprint"))!!,
      key = B64.decode(f.str("key"))!!,
      id = B64.decode(f.str("id"))!!,
      addresses = f.getValue("addresses").jsonArray.map { it.jsonPrimitive.content },
      port = f.getValue("port").jsonPrimitive.int,
      expires = f.getValue("expires").jsonPrimitive.long,
    )

  private fun fields(i: PairInvite): JsonObject = buildJsonObject {
    put("v", i.version)
    put("group", B64.encode(i.group))
    put("device", i.device)
    put("name", i.name)
    put("fingerprint", B64.encode(i.fingerprint))
    put("key", B64.encode(i.key))
    put("id", B64.encode(i.id))
    put("addresses", JsonArray(i.addresses.map(::JsonPrimitive)))
    put("port", i.port)
    put("expires", i.expires)
  }
}

/**
 * session/: framing, and the client side of listener.json. Each case runs the real [SyncClient] against a channel that
 * answers with the vector's expects, and the phone must send exactly the vector's sends. Steps the phone never sends
 * on its own (a second hello, a message before hello, one it doesn't know) are checked on the message builders.
 */
object SessionVectors {
  private val listener by lazy { SyncFiles.load("vectors/session/listener.json") }

  fun run(case: SyncVectorCase) {
    if (case.file.endsWith("framing.json")) framing(case) else client(case)
  }

  private fun framing(case: SyncVectorCase) {
    val e = case.json
    if (case.id.startsWith("encode")) {
      assertEquals(e.str("hex"), PairCrypto.hex(Framing.encode(e.str("json"))))
      // A message built as JSON frames to the same bytes.
      assertEquals(e.str("hex"), PairCrypto.hex(Framing.encode(Json.parseToJsonElement(e.str("json")).jsonObject)))
    } else {
      val (messages, end) = Framing.readAll(hex(e.str("hex")))
      assertEquals(e.getValue("messages").jsonArray.map { Json.parseToJsonElement(it.jsonPrimitive.content) }, messages)
      assertEquals(e.str("end"), end.wire)
    }
  }

  private val natural = setOf("hello", "push", "pull", "bye")

  /** Cases whose sends this phone never makes from its state: a newer protocol, a proof made with the wrong key, an id it wasn't given. */
  private val listenerOnly = setOf("a newer protocol", "a wrong proof", "the fifth wrong proof burns the code", "a pairing id that isn't the live one")

  private fun answers(steps: List<JsonObject>) {
    for (step in steps) {
      val expect = step["expect"] as? JsonObject ?: continue
      val answer = SyncMessages.read(expect)
      if (answer is Answer.Refused) {
        assertEquals(expect.str("reason"), answer.reason)
        // Every refusal has plain words on screen.
        assertTrue(SyncProblems.words(answer.reason, "Desk PC", answer.protocol).isNotBlank())
        if (answer.reason == "update") assertEquals(SyncWords.UPDATE_PC, SyncProblems.words("update", "Desk PC", 1))
      }
    }
  }

  private fun client(case: SyncVectorCase) {
    val base = listener.getValue("base").jsonObject
    val c = case.json
    val clientJson = c["client"]?.jsonObject ?: JsonObject(emptyMap())
    val client = if ("qr" in clientJson) clientJson else JsonObject(base.getValue("client").jsonObject + clientJson)
    val pcDevice = JsonObject(base.getValue("listener").jsonObject + c["listener"]?.jsonObject.orEmpty()).str("device")
    val sessions = listOf(c.getValue("steps").jsonArray) + listOfNotNull(c["then"]?.jsonObject?.get("steps")?.jsonArray)
    for ((index, steps) in sessions.withIndex()) {
      val list = steps.map { it.jsonObject }
      // A later session on the listener's state, or a send no honest phone makes, checks the listener: the phone
      // only has to read its answers.
      if (index > 0 || case.name in listenerOnly) {
        answers(list)
        continue
      }
      val sends = list.map { it.getValue("send").jsonObject }
      val types = sends.map { it.str("type") }
      val paired = types.firstOrNull() == "pair"
      val isNatural = !paired && types.first() == "hello" && types.drop(1).all { it in natural && it != "hello" } && list.none { it["closed"]?.jsonPrimitive?.booleanOrNull == true && it["expect"] is JsonNull && it.getValue("send").jsonObject.str("type") != "bye" }
      val isAsk = types.size == 2 && types[0] == "hello" && types[1] in setOf("ring", "check")
      when {
        paired -> pairing(client, pcDevice, list, c)
        isNatural -> naturalSession(client, pcDevice, list, c)
        isAsk -> askSession(client, pcDevice, list)
        else -> builders(client, list)
      }
    }
  }

  private fun credentials(client: JsonObject) = Credentials(client.str("device"), B64.decode(client.str("key"))!!)

  private fun cursor(o: JsonElement?) = (o as? JsonObject)?.let { SyncCursor(it.str("epoch"), it.getValue("seq").jsonPrimitive.long) }

  /** A session the phone runs by itself: hello, its pushes, its pulls, bye. */
  private fun naturalSession(client: JsonObject, pc: String, steps: List<JsonObject>, case: JsonObject) = runBlocking {
    val pushes = steps.map { it.getValue("send").jsonObject }.filter { it.str("type") == "push" }
    val pulls = steps.map { it.getValue("send").jsonObject }.filter { it.str("type") == "pull" }
    val store = VectorStore(client.str("epoch"), cursor(client["cursor"]), pushes)
    val channel = ScriptedChannel(steps)
    val max = pulls.firstOrNull()?.getValue("max")?.jsonPrimitive?.int ?: 500
    val result = SyncClient(store, { Instant.ofEpochMilli(client.getValue("now").jsonPrimitive.long) }, client.str("app"), pageRecords = max).sync(channel, credentials(client), pc, client.getValue("members_version").jsonPrimitive.int)
    channel.assertAllSent()
    val last = steps.last()["expect"]
    val refused = (last as? JsonObject)?.takeIf { it.str("type") == "refused" }
    if (refused != null) {
      val r = result as? SessionResult.Refused ?: return@runBlocking fail("Expected a refusal, got $result")
      assertEquals(refused.str("reason"), r.reason)
      refused["protocol"]?.let { assertEquals(it.jsonPrimitive.int, r.protocol) }
      assertEquals(refused.str("reason") == "removed", SyncProblems.forgetsKey(r.reason))
    } else {
      val synced = result as? SessionResult.Synced ?: return@runBlocking fail("Expected a sync, got $result")
      val after = case["client_after"]?.jsonObject
      assertEquals(after?.get("clock_note_minutes")?.jsonPrimitive?.long, synced.clockApartMinutes)
      val welcome = steps.first().getValue("expect").jsonObject
      assertEquals(welcome["members"]?.jsonObject?.let(Members::parse), synced.members)
      // The pages taken are staged and merged once, with the cursor at the last page's through.
      if (pulls.isNotEmpty()) {
        val lastChanges = steps.last { it.getValue("send").jsonObject.str("type") == "pull" }.getValue("expect").jsonObject
        assertEquals(SyncCursor(welcome.str("epoch"), lastChanges.getValue("through").jsonPrimitive.long), store.merged)
        assertEquals(steps.filter { it.getValue("send").jsonObject.str("type") == "pull" }.sumOf { it.getValue("expect").jsonObject.getValue("records").jsonArray.size }, store.stagedCount)
      }
    }
    if (case["client_after"]?.jsonObject?.get("forgets_key")?.jsonPrimitive?.booleanOrNull == true) assertTrue(SyncProblems.forgetsKey("removed"))
  }

  /** The reminder hand-off's short session: hello, then one ring or check, read as the answer the phone acts on. */
  private fun askSession(client: JsonObject, pc: String, steps: List<JsonObject>) = runBlocking {
    val send = steps[1].getValue("send").jsonObject
    val question =
      if (send.str("type") == "ring")
        SyncMessages.ring(send.getValue("reminders").jsonArray.map { r -> r.jsonObject.let { SyncMessages.Ringing(it.str("item"), it.str("at"), SyncJson.record(it.getValue("record").jsonObject)) } })
      else SyncMessages.check(send.getValue("reminders").jsonArray.map { RingReminder(it.jsonObject.str("item"), it.jsonObject.str("at")) })
    val channel = ScriptedChannel(steps)
    val store = VectorStore(client.str("epoch"), cursor(client["cursor"]), emptyList())
    val answer = SyncClient(store, { Instant.ofEpochMilli(client.getValue("now").jsonPrimitive.long) }, client.str("app")).ask(channel, credentials(client), pc, client.getValue("members_version").jsonPrimitive.int, question)
    channel.assertAllSent()
    assertEquals(SyncMessages.read(steps[1].getValue("expect").jsonObject), answer)
  }

  /** Pairing with the QR, then the first sync on the same connection. */
  private fun pairing(client: JsonObject, pc: String, steps: List<JsonObject>, case: JsonObject) = runBlocking {
    val now = client.getValue("now").jsonPrimitive.long
    val read = PairCode.parse(client.str("qr"), now / 1000)
    val channel = ScriptedChannel(steps)
    val expected = steps.first().getValue("expect")
    if (read !is PairRead.Ok) {
      // The phone itself turns away a code that has run out, before anything is sent. The listener checks too.
      assertEquals(PairRead.Problem("expired"), read)
      assertEquals("expired", expected.jsonObject.str("reason"))
      return@runBlocking
    }
    val invite = read.invite
    val creds = credentials(client)
    val attempt = PairAttempt(invite.key, invite.id, invite.group, invite.fingerprint, creds, client.str("name"))
    val result = SyncClient(VectorStore(client.str("epoch"), null, emptyList()), { Instant.ofEpochMilli(now) }, client.str("app")).pair(channel, attempt)
    val answer = expected.jsonObject
    if (answer.str("type") == "refused") {
      assertEquals(PairResult.Refused(answer.str("reason"), null), result)
      channel.assertAllSent()
      return@runBlocking
    }
    val paired = result as? PairResult.Paired ?: return@runBlocking fail("Expected to pair, got $result")
    assertEquals(Members.parse(answer.getValue("members").jsonObject), paired.members)
    val store = VectorStore(client.str("epoch"), null, emptyList())
    val synced = SyncClient(store, { Instant.ofEpochMilli(now) }, client.str("app")).sync(channel, creds, pc, paired.members.version)
    channel.assertAllSent()
    assertTrue("$synced", synced is SessionResult.Synced)
  }

  /** Steps the phone wouldn't send on its own: each send it can build must come out exactly as the vector has it. */
  private fun builders(client: JsonObject, steps: List<JsonObject>) {
    for (step in steps) {
      val send = step.getValue("send").jsonObject
      val built: JsonObject? =
        when (send.str("type")) {
          "hello" ->
            SyncMessages.hello(client.str("device"), B64.decode(client.str("key"))!!, client.str("epoch"), client.getValue("now").jsonPrimitive.long, cursor(client["cursor"]), client.getValue("members_version").jsonPrimitive.int, client.str("app"))
          "ring" ->
            SyncMessages.ring(
              send.getValue("reminders").jsonArray.map { r ->
                val o = r.jsonObject
                SyncMessages.Ringing(o.str("item"), o.str("at"), SyncJson.record(o.getValue("record").jsonObject))
              }
            )
          "check" -> SyncMessages.check(send.getValue("reminders").jsonArray.map { RingReminder(it.jsonObject.str("item"), it.jsonObject.str("at")) })
          "leave" -> SyncMessages.leave()
          "bye" -> SyncMessages.bye()
          "pull" -> SyncMessages.pull(SyncCursor(send.str("epoch"), send.getValue("since").jsonPrimitive.long), send.getValue("max").jsonPrimitive.int)
          else -> null
        }
      if (built != null) assertEquals(send, built)
      // Every answer the listener gives must read as an answer the phone knows.
      val expect = step["expect"]
      if (expect is JsonObject) {
        val answer = SyncMessages.read(expect)
        when (answer) {
          is Answer.Rang -> assertTrue(answer.answer in setOf("pc", "phone"))
          is Answer.Checked -> assertTrue(answer.each.all { it in setOf("answered", "showing", "not_showing") })
          is Answer.Refused -> assertEquals(expect.str("reason"), answer.reason)
          else -> Unit
        }
      }
    }
  }

  /** Answers each send with the step's expect, and checks the phone sent exactly the step's send. */
  private class ScriptedChannel(private val steps: List<JsonObject>) : MessageChannel {
    private var at = 0
    private var waiting: JsonElement? = null

    override fun send(message: JsonObject) {
      if (at >= steps.size) {
        // After the vector's steps the listener has nothing more: an empty page, then the end.
        waiting =
          when (message.str("type")) {
            "pull" -> buildJsonObject {
              put("type", "changes")
              put("records", JsonArray(emptyList()))
              put("through", message.getValue("since"))
              put("more", false)
              put("reset", false)
            }
            else -> JsonNull
          }
        return
      }
      val step = steps[at++]
      assertEquals("step ${at - 1}", step.getValue("send"), message)
      waiting = step["expect"]
    }

    override fun receive(): JsonObject? = (waiting as? JsonObject).also { waiting = null }

    override fun close() = Unit

    fun assertAllSent() = assertEquals("The phone sent ${at} of the ${steps.size} steps", steps.size, at)
  }

  /** A feed that gives the vector's push pages, and keeps what it's asked to stage and merge. */
  private class VectorStore(private val epoch: String, private val cursor: SyncCursor?, pushes: List<JsonObject>) : SyncStore {
    private val pages = ArrayDeque(pushes)
    var stagedCount = 0
    var merged: SyncCursor? = null

    override suspend fun device() = error("not used")

    override suspend fun epoch() = epoch

    override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int): SyncPage {
      val page = pages.removeFirstOrNull() ?: return SyncPage(emptyList(), if (since.epoch == epoch) since.seq else 0, more = false, reset = since.epoch != epoch)
      return SyncPage(page.getValue("records").jsonArray.map { SyncJson.record(it.jsonObject) }, page.getValue("through").jsonPrimitive.long, page.getValue("more").jsonPrimitive.booleanOrNull!!, reset = false)
    }

    override suspend fun stage(peer: String, records: List<SyncRecord>) {
      stagedCount += records.size
    }

    override suspend fun dropStaged(peer: String) {
      stagedCount = 0
    }

    override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
      merged = through
      return SyncMergeResult(stagedCount, emptyList(), null)
    }

    override suspend fun cursorFor(peer: String) = cursor
  }
}
