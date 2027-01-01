package dev.agync.agenthub.data

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val StoreJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** A hub this phone is paired with. The id is Tendril's peer id for the hub, opaque to the app. */
@Serializable
data class PairedHub(
  val id: String,
  val name: String,
  val deviceName: String,
  val stateDir: String? = null,
  /** The hub revoked this phone. Kept across restarts, so the app does not keep asking a hub that said no. */
  val unpaired: Boolean = false,
  /** The hub has answered as active at least once, so a session that ends with nothing back reads as an unpairing. */
  val wasActive: Boolean = false,
  /** The Tendril wire this hub was paired over (1 or 2). A wire 1 hub stays on wire 1 until it is unpaired and paired again. */
  val wire: Int = 1,
)

enum class DecisionKind {
  Answer, Approve, Decline, Admit, TurnAway, Resolve, Clear,

  /** Nudges are held like answers, but they are not answers: they are sent by their own route and queued in their own list. */
  NudgeRelevance, NudgeContext,
  ;

  val nudge: dev.agync.agenthub.model.NudgeAsk?
    get() = when (this) { NudgeRelevance -> dev.agync.agenthub.model.NudgeAsk.Relevance; NudgeContext -> dev.agync.agenthub.model.NudgeAsk.Context; else -> null }

  companion object {
    fun of(ask: dev.agync.agenthub.model.NudgeAsk): DecisionKind = if (ask == dev.agync.agenthub.model.NudgeAsk.Context) NudgeContext else NudgeRelevance
  }
}

/** Why a queued decision was not accepted, kept so the text can be copied. */
@Serializable
data class StoredRefusal(val kind: String, val atEpochMilli: Long, val answer: String? = null) {
  fun toRefusal(): Refusal =
    if (kind == "deadline") Refusal.ClosedAtDeadline(Instant.ofEpochMilli(atEpochMilli))
    else Refusal.AnsweredElsewhere(Instant.ofEpochMilli(atEpochMilli), answer)

  companion object {
    fun of(r: Refusal): StoredRefusal =
      when (r) {
        is Refusal.ClosedAtDeadline -> StoredRefusal("deadline", r.at.toEpochMilli())
        is Refusal.AnsweredElsewhere -> StoredRefusal("answered", r.at.toEpochMilli(), r.answer)
      }
  }
}

/** An answer or decision given while the hub could not be reached. It waits on this phone. */
@Serializable
data class QueuedDecision(
  val askId: String,
  val agent: String,
  val sentence: String,
  val kind: DecisionKind,
  val text: String? = null,
  val note: String? = null,
  val name: String? = null,
  val grants: Set<String> = emptySet(),
  val queuedAtEpochMilli: Long,
  val refusal: StoredRefusal? = null,
) {
  val queuedAt: Instant get() = Instant.ofEpochMilli(queuedAtEpochMilli)
  val refused: Boolean get() = refusal != null

  /** What the person wrote or chose, for display and for copying. */
  val display: String
    get() = when (kind) {
      DecisionKind.Answer -> text.orEmpty()
      DecisionKind.Approve -> listOfNotNull("Approve", note?.takeIf { it.isNotBlank() }).joinToString(": ")
      DecisionKind.Decline -> listOfNotNull("Decline", note?.takeIf { it.isNotBlank() }).joinToString(": ")
      DecisionKind.Admit -> "Approve ${name.orEmpty()}"
      DecisionKind.TurnAway -> "Refuse ${name.orEmpty()}"
      DecisionKind.Resolve -> "Resolve"
      DecisionKind.Clear -> "Clear"
      DecisionKind.NudgeRelevance -> listOfNotNull("Still relevant?", text?.takeIf { it.isNotBlank() }).joinToString(": ")
      DecisionKind.NudgeContext -> listOfNotNull("Ask for more", text?.takeIf { it.isNotBlank() }).joinToString(": ")
    }
}

/**
 * A follow-up written while the hub could not be reached. It waits on this phone with the key it will be sent under,
 * so a send that did land and is repeated returns the first. [refusal] is the hub's reason when it turned it down.
 */
@Serializable
data class QueuedFollowUp(
  val askId: String,
  val key: String,
  val body: String,
  val agent: String,
  val sentence: String,
  val queuedAtEpochMilli: Long,
  val refusal: String? = null,
) {
  val queuedAt: Instant get() = Instant.ofEpochMilli(queuedAtEpochMilli)
}

/**
 * A nudge written while the hub could not be reached. It waits on this phone under the key it will be sent under, so a
 * send that did land and is repeated returns the first. [refusal] is the hub's reason, in plain words, when it turned it down.
 */
@Serializable
data class QueuedNudge(
  val askId: String,
  val key: String,
  val ask: dev.agync.agenthub.model.NudgeAsk,
  val note: String? = null,
  val agent: String,
  val sentence: String,
  val queuedAtEpochMilli: Long,
  val refusal: String? = null,
) {
  val queuedAt: Instant get() = Instant.ofEpochMilli(queuedAtEpochMilli)
}

/**
 * An answer or decision held on this phone until [untilEpochMilli], then sent. [label] is what the person chose, as
 * shown. [group] is shared by the answers of one pile, which are held, sent and taken back together.
 */
@Serializable
data class HeldDecision(val decision: QueuedDecision, val label: String, val untilEpochMilli: Long, val group: String? = null)

/** Device-local snoozes: per phone, never sent to the hub. */
@Serializable
data class Snoozes(val untilEpochMilli: Map<String, Long> = emptyMap())

/**
 * What this phone has marked seen: a cursor per project, when it last marked something, and the cursors the hub
 * has yet to be told ([owed], project to the newest event marked).
 */
@Serializable
data class SeenStore(val cursorEpochMilli: Map<String, Long> = emptyMap(), val markedAtEpochMilli: Long = 0, val owed: Map<String, String> = emptyMap())

@Serializable
data class DevicePrefs(
  val stayConnected: Boolean = true,
  val alertApprovals: Boolean = true,
  val alertJoining: Boolean = true,
  val alertFinished: Boolean = false,
  val fingerprintBeforeApproving: Boolean = false,
  val hideOnLockScreen: Boolean = true,
  val theme: String = "system",
  val seenAtEpochMilli: Long = 0,
  /** What walk mode reads on the speaker, as [dev.agync.agenthub.model.SpeakerReads.key]; null until the phone is asked. */
  val speakerReads: String? = null,
  val voiceSpeed: Float = 1f,
  /** Open the mic after the options are read, instead of holding the button. */
  val listenAfterReading: Boolean = false,
  /** The privacy line has been shown in a first audio check. */
  val walkPrivacyShown: Boolean = false,
  /** Preferred TTS engine key ([dev.agync.agenthub.model.TtsEngine.key]). Falls back to phone default if not downloaded. */
  val ttsEngine: String = "kokoro",
  /** Selected Kokoro voice id ([dev.agync.agenthub.model.VoiceOption.id]). */
  val ttsVoiceId: String = "af_bella",
  /** Preferred STT engine key ([dev.agync.agenthub.model.SttEngine.key]). Falls back to phone default if not downloaded. */
  val sttEngine: String = "tinyasr",
)
