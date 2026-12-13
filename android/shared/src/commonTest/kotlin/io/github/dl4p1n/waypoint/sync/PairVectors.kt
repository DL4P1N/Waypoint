package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncJson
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
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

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
        if (expect == null) assertNull(read, e.str("error")) else assertEquals(expect, read?.let(PairCrypto::hex))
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
