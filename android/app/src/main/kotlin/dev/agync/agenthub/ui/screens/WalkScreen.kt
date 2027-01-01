package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.AnswerOption
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AudioCheck
import dev.agync.agenthub.model.AudioQuality
import dev.agync.agenthub.model.HeardWord
import dev.agync.agenthub.model.KokoroVoices
import dev.agync.agenthub.model.ModelPackId
import dev.agync.agenthub.model.ModelState
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.ReadMode
import dev.agync.agenthub.model.Readout
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.Said
import dev.agync.agenthub.model.SpeakerReads
import dev.agync.agenthub.model.SttEngine
import dev.agync.agenthub.model.Transcript
import dev.agync.agenthub.model.TtsEngine
import dev.agync.agenthub.model.VoiceModelsState
import dev.agync.agenthub.model.WalkPhase
import dev.agync.agenthub.model.WalkState
import dev.agync.agenthub.model.formatModelSize
import dev.agync.agenthub.ui.components.HubDialog
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.HubSnackbar
import dev.agync.agenthub.ui.components.OpenAnswers
import dev.agync.agenthub.ui.components.PileOffer
import dev.agync.agenthub.ui.components.PileSheet
import dev.agync.agenthub.ui.components.RecommendedMark
import dev.agync.agenthub.ui.theme.ActionBar
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.ControlShape
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.HubRadio
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.hairlineBottom
import dev.agync.agenthub.ui.theme.hairlineTop
import dev.agync.agenthub.ui.theme.switchRow

/** What walk mode's screens do with a tap. Each defaults to nothing, so a frame can draw a screen alone. */
data class WalkActions(
  /** Leaves walk mode before it reads anything, or once it has ended. */
  val onLeave: () -> Unit = {},
  /** The close glyph while it reads: the run ends where it is. */
  val onEnd: () -> Unit = {},
  val onAllowMic: () -> Unit = {},
  val onButtonsOnly: () -> Unit = {},
  val onSelectSpeaker: (SpeakerReads) -> Unit = {},
  val onConfirmSpeaker: () -> Unit = {},
  val onKeepSpeaker: () -> Unit = {},
  val onChange: () -> Unit = {},
  val onCheckAgain: () -> Unit = {},
  /** The start button, or with true the text button under it. */
  val onStart: (Boolean) -> Unit = {},
  val onButtons: () -> Unit = {},
  val onType: () -> Unit = {},
  val onTalk: () -> Unit = {},
  val onLetGo: () -> Unit = {},
  val onSend: () -> Unit = {},
  val onCancel: () -> Unit = {},
  val onAnswer: (AnswerOption) -> Unit = {},
  val onDecide: (Boolean) -> Unit = {},
  val onReply: (String) -> Unit = {},
  val onPause: () -> Unit = {},
  val onResume: () -> Unit = {},
  val onAgain: () -> Unit = {},
  val onLater: () -> Unit = {},
  /** Still relevant? or Ask for more context: puts the ask to its agent, held for the undo window. No note in walk mode. */
  val onNudge: (NudgeAsk) -> Unit = {},
  val onFixWord: (Int, String) -> Unit = { _, _ -> },
  val onUndo: (String) -> Unit = {},
  val onOpenAsk: (Ask) -> Unit = {},
  /** A tap on a pile's Send: the asks left ticked and the option's label. Voice never reaches this. */
  val onPile: (List<Ask>, String) -> Unit = { _, _ -> },
)

/**
 * Walk mode: the focus run read aloud, answered by voice or with big buttons. [count] is how many asks the run will
 * read; [level] is the live input level, 0 to 1, while the mic is open. [fixing] opens the word fix sheet on that word,
 * for a frame.
 */
@Composable
fun WalkScreen(walk: WalkState, run: RunView?, count: Int, level: Float, actions: WalkActions, modifier: Modifier = Modifier, fixing: Int? = null, initialPile: Boolean = false) {
  // The press that opens the mic starts on a button the listening screen then replaces, so the lift is watched here,
  // on the box that outlives both: the mic closes the moment the last finger leaves the glass.
  val holding = remember { booleanArrayOf(false) }
  val letGo by rememberUpdatedState(actions.onLetGo)
  val talk by rememberUpdatedState(actions.onTalk)
  val hold = { holding[0] = true; talk() }
  Box(
    modifier.fillMaxSize().background(Hub.colors.bg).testTag("Walk").pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val e = awaitPointerEvent(PointerEventPass.Initial)
          if (holding[0] && e.changes.none { it.pressed }) {
            holding[0] = false
            letGo()
          }
        }
      }
    },
  ) {
    when (val p = walk.phase) {
      WalkPhase.Why -> WhyScreen(actions)
      WalkPhase.Checking -> CheckingScreen(actions)
      is WalkPhase.SpeakerQuestion -> SpeakerQuestion(walk, p.choice, actions)
      WalkPhase.Checked -> if (walk.quality == AudioQuality.TooNoisy) TooNoisy(actions) else AudioCheckScreen(walk, count, actions)
      WalkPhase.Empty -> EmptyScreen(actions)
      WalkPhase.Ended -> EndedScreen(walk, run, actions)
      is WalkPhase.Listening -> HeardScreen(walk, p.transcript, null, level, run, actions, fixing)
      is WalkPhase.Confirm -> HeardScreen(walk, p.transcript, p.heard.said, level, run, actions, fixing)
      is WalkPhase.Reading, WalkPhase.Paused -> {
        val ask = walk.ask
        if (ask == null) CheckingScreen(actions, starting = true)
        // A question with no answers to say is replied to by typing, so it takes the buttons layout and its reply field.
        else if (walk.voiceFirst && (ask.kind == AskKind.Approval || ask.answers.isNotEmpty())) VoiceAsk(walk, ask, run, actions, hold, initialPile)
        else ButtonsAsk(walk, ask, run, actions, hold, initialPile)
      }
    }
  }
}

@Composable
private fun Body(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) { content() }
}

/** The dock: one filled action, full width, and what else there is under it. */
@Composable
private fun Dock(content: @Composable () -> Unit) {
  ActionBar { Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
}

@Composable
private fun Lede(text: String) =
  Text(text, style = Hub.type.itemTitle.copy(fontSize = 24.sp, lineHeight = 31.sp, color = Hub.colors.ink), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp).semantics { heading() })

@Composable
private fun Para(text: String, color: androidx.compose.ui.graphics.Color = Hub.colors.ink2) =
  Text(text, style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = color), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp))

@Composable
private fun Label(text: String, top: Dp = 16.dp) =
  Text(text.uppercase(), style = Hub.type.label.copy(color = Hub.colors.ink3), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = top, bottom = 6.dp).semantics { heading() })

private const val PRIVACY = "Voice stays on this phone. Only your answer goes to your hub."

@Composable
private fun WhyScreen(a: WalkActions) {
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      Lede("Walk mode reads your asks aloud and listens for your answers.")
      Para("It needs the microphone. It listens only while an ask is on screen, and only while you hold Answer by voice. Nothing is sent until you say send or tap it.")
      Para(PRIVACY)
      Para("Without the microphone it still reads aloud, and you answer with big buttons.")
    }
    Dock {
      HubButton("Allow the microphone", a.onAllowMic, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Walk, glyph = G.Mic)
      HubButton("Buttons only", a.onButtonsOnly, Modifier.fillMaxWidth(), kind = ButtonKind.Text, size = ButtonSize.Large)
    }
  }
}

@Composable
private fun CheckingScreen(a: WalkActions, starting: Boolean = false) {
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      Label("Audio check")
      Para(if (starting) "Starting..." else "Checking audio...", Hub.colors.ink)
      if (!starting) Para("Two seconds of the room, measured on this phone. Nothing is recorded or sent.")
    }
  }
}

/** A row of the audio check: a 120 dp label column, the value, and an optional control clear of it. */
@Composable
private fun KvRow(key: String, end: (@Composable () -> Unit)? = null, value: @Composable () -> Unit) {
  val c = Hub.colors
  Row(
    Modifier.fillMaxWidth().hairlineTop(c.line).heightIn(min = 48.dp).padding(start = 16.dp, end = if (end != null) 8.dp else 16.dp, top = 8.dp, bottom = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(key, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink3), modifier = Modifier.width(120.dp))
    Box(Modifier.weight(1f)) { value() }
    end?.invoke()
  }
}

@Composable
private fun Value(text: String, glyph: String? = null) {
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    if (glyph != null) Glyph(glyph, size = 20.dp, tint = Hub.colors.ink2)
    Text(text, style = Hub.type.body.copy(fontSize = 15.sp, color = Hub.colors.ink))
  }
}

/** Bars that only repeat what the words say. [lit] of [of] are drawn in ink. */
@Composable
private fun Meter(lit: Int, of: Int, modifier: Modifier = Modifier) {
  val c = Hub.colors
  Row(modifier.height(22.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
    for (i in 0 until of) Box(Modifier.width(6.dp).height((6 + i * 16 / maxOf(1, of - 1)).dp).background(if (i < lit) c.ink2 else c.line, androidx.compose.foundation.shape.RoundedCornerShape(1.dp)))
  }
}

/** The one word the check ends on, with its line. Good is a solid border, Noisy a tinted box, the rest dashed. */
@Composable
private fun StateCard(q: AudioQuality, line: String = q.line) {
  val c = Hub.colors
  val dashed = q != AudioQuality.Good && q != AudioQuality.Noisy
  Row(
    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth()
      .background(if (q == AudioQuality.Noisy) c.sunk else c.bg, ControlShape)
      .then(
        if (dashed) Modifier.drawBehind {
          val w = 1.dp.toPx()
          drawRoundRect(c.lineStrong, style = androidx.compose.ui.graphics.drawscope.Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))), cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
        } else Modifier.border(if (q == AudioQuality.Good) 2.dp else 1.dp, c.lineStrong, ControlShape),
      )
      .padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Meter(q.bars, 3)
    Column(Modifier.weight(1f)) {
      Text(q.word, style = Hub.type.body.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = c.ink))
      Text(line, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
    }
  }
}

private fun readsLabel(r: SpeakerReads?): String = r?.let { "${it.label}, remembered" } ?: "Not chosen yet"

@Composable
private fun AudioCheckScreen(walk: WalkState, count: Int, a: WalkActions) {
  val r = walk.report ?: return
  val q = r.quality
  val onSpeaker = !r.headphones
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      Label("Audio check")
      KvRow("Microphone") { Value(if (r.micAllowed) r.mic.label else "Not allowed", if (r.mic == dev.agync.agenthub.model.MicKind.Phone) null else G.Head) }
      KvRow("Level") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          Meter(AudioCheck.meterBars(r.sample), 6)
          Text(AudioCheck.roomWords(r.sample), style = Hub.type.body.copy(fontSize = 15.sp, color = Hub.colors.ink))
        }
      }
      KvRow("Recogniser") { Value(if (r.onDevice) "On this phone, ${r.language}" else "Not on this phone") }
      KvRow("Read aloud to") { Value(if (onSpeaker) "Speaker" else "Headset") }
      KvRow("On speaker", end = { HubButton("Change", a.onChange, size = ButtonSize.Large, contentDescription = "Change what is read on the speaker") }) { Value(readsLabel(walk.remembered)) }
      Box(Modifier.fillMaxWidth().hairlineTop(Hub.colors.line))
      StateCard(q)
      if (walk.firstCheck) Para(PRIVACY, Hub.colors.ink)
    }
    Dock {
      val captions = walk.mode == ReadMode.Captions
      val main =
        when {
          captions -> "Show $count ${if (count == 1) "ask" else "asks"}, captions only"
          walk.mode == ReadMode.Titles -> "Read $count ${if (count == 1) "title" else "titles"}"
          else -> "Read $count ${if (count == 1) "ask" else "asks"}"
        }
      HubButton(main, { a.onStart(false) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Walk, glyph = G.Play)
      if (onSpeaker && !captions) HubButton("Captions only this time", { a.onStart(true) }, Modifier.fillMaxWidth(), kind = ButtonKind.Text, size = ButtonSize.Large)
      else if (!onSpeaker && walk.mode == ReadMode.Everything) HubButton("Read titles only", { a.onStart(true) }, Modifier.fillMaxWidth(), kind = ButtonKind.Text, size = ButtonSize.Large)
    }
  }
}

@Composable
private fun SpeakerQuestion(walk: WalkState, choice: SpeakerReads, a: WalkActions) {
  val c = Hub.colors
  val first = walk.remembered == null
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      if (first) Para("Checking audio...")
      Lede("No headphones. Read aloud on the speaker?")
      Para("People nearby will hear the asks. This phone remembers your choice. Change it later from walk mode's audio check or in Voice settings.")
      Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).fillMaxWidth().border(1.dp, c.lineStrong, ControlShape)) {
        SpeakerReads.entries.forEachIndexed { i, r ->
          Row(
            Modifier.fillMaxWidth().then(if (i > 0) Modifier.hairlineTop(c.line) else Modifier).heightIn(min = 64.dp)
              .selectable(r == choice, role = Role.RadioButton, onClick = { a.onSelectSpeaker(r) }).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
          ) {
            HubRadio(r == choice)
            Column(Modifier.weight(1f)) {
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(r.label, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink))
                if (r == SpeakerReads.Titles) Text("Recommended", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.accent, fontWeight = FontWeight.SemiBold))
              }
              Text(r.detail, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
            }
          }
        }
      }
    }
    Dock {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Cancel", if (first) a.onLeave else a.onKeepSpeaker, Modifier.widthIn(min = 96.dp), size = ButtonSize.Walk)
        val what = choice.label.substringBefore(":").lowercase()
        HubButton(if (first) "Start: $what" else "Use: $what", a.onConfirmSpeaker, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Walk)
      }
    }
  }
}

@Composable
private fun TooNoisy(a: WalkActions) {
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode paused", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      StateCard(AudioQuality.TooNoisy)
      Para("Your answers still work: tap them, or type a reply. Nothing you said was sent.", Hub.colors.ink)
    }
    Dock {
      HubButton("Continue with buttons", a.onButtons, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Walk)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Type", a.onType, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, glyph = G.Kb)
        HubButton("Check again", a.onCheckAgain, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, glyph = G.Rep)
      }
    }
  }
}

/** The run's place: a segment per ask, done ones in ink, the current one in copper. */
@Composable
private fun Progress(run: RunView?) {
  val c = Hub.colors
  val n = run?.run?.asks?.size ?: return
  val at = run.run.index
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    for (i in 0 until n) Box(Modifier.weight(1f).height(4.dp).background(if (i < at) c.ink2 else if (i == at) c.accent else c.line, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
  }
}

private fun runTitle(run: RunView?, prefix: String): String {
  val r = run?.run ?: return prefix
  return "$prefix ${minOf(r.index + 1, r.asks.size)} of ${r.asks.size}"
}

@Composable
private fun Where(ask: Ask) {
  val c = Hub.colors
  Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    listOfNotNull(ask.project, ask.agent).forEach { Text(it, style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.background(c.sunk, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) }
  }
}

/** What is read, as captions: the phrase being spoken is marked. The options sit in their own paragraph. */
@Composable
private fun Captions(walk: WalkState, size: Int = 22) {
  val c = Hub.colors
  val ask = walk.ask ?: return
  val phrases = walk.phrases
  val marked = (walk.phase as? WalkPhase.Reading)?.phrase
  val optionsAt = if (!walk.confidential && walk.mode == ReadMode.Everything) phrases.indexOfLast { it.text == Readout.options(ask) } else -1
  fun para(indices: List<Int>) = buildAnnotatedString {
    indices.forEachIndexed { n, i ->
      if (n > 0) append(" ")
      if (i == marked) withStyle(SpanStyle(background = c.accentBg)) { append(phrases[i].text) } else append(phrases[i].text)
    }
  }
  // The offer of a pile is spoken, and drawn as its card below, so it is not repeated as a caption.
  val main = phrases.indices.filter { !phrases[it].offer && (optionsAt < 0 || it < optionsAt) }
  Text(para(main), style = Hub.type.itemTitle.copy(fontSize = size.sp, lineHeight = (size * 1.4f).sp, fontWeight = FontWeight.Medium, color = c.ink), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp))
  val rest = if (optionsAt >= 0) phrases.indices.filter { !phrases[it].offer && it >= optionsAt } else emptyList()
  if (rest.isNotEmpty()) {
    Text(para(rest), style = Hub.type.body.copy(fontSize = (size - 2).sp, lineHeight = ((size - 2) * 1.4f).sp, color = c.ink2), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp))
  }
  if (walk.confidential) {
    Label("On screen only")
    Text(ask.sentence, style = Hub.type.body.copy(color = c.ink), modifier = Modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp))
  }
}

@Composable
private fun Notice(walk: WalkState) {
  walk.notice?.let { Para(it, Hub.colors.ink) }
}

/** The answer still held on the phone, with its Undo. Spoken as well as shown when the phone listens. */
@Composable
private fun UndoLine(run: RunView?, walk: WalkState, onUndo: (String) -> Unit) {
  val undo = run?.undo ?: return
  Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
    HubSnackbar(if (walk.canTalk) "${undo.message}. Say undo." else undo.message, actionLabel = undo.actionLabel, onAction = { onUndo(undo.askId) })
  }
}

/** A full-width 64 dp answer row: its number, its label wrapping, and the pick's star. A tap sends it. */
@Composable
private fun BigAnswers(ask: Ask, a: WalkActions) {
  val c = Hub.colors
  val opts = AnswerOptions.of(ask.answers)
  Column(Modifier.fillMaxWidth().border(1.dp, c.lineStrong, ControlShape)) {
    opts.forEachIndexed { i, o ->
      Row(
        Modifier.fillMaxWidth().then(if (i > 0) Modifier.hairlineTop(c.line) else Modifier).heightIn(min = 64.dp)
          .background(if (o.recommended) c.accentBg else androidx.compose.ui.graphics.Color.Transparent)
          .semantics { contentDescription = "Answer ${ask.agent}: ${o.label}" }
          .clickable(role = Role.Button) { a.onAnswer(o) }.padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("${i + 1}", style = Hub.type.mono.copy(color = c.ink3), modifier = Modifier.width(16.dp))
        Text(o.label, style = Hub.type.body.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = if (o.recommended) FontWeight.SemiBold else FontWeight.Normal, color = c.ink), modifier = Modifier.weight(1f))
        if (o.recommended) RecommendedMark()
      }
    }
  }
}

/** Answer by voice: hold to talk, let go to stop. A screen reader's tap starts it, and the recogniser stops on silence. */
@Composable
private fun TalkButton(a: WalkActions, hold: () -> Unit, modifier: Modifier = Modifier) {
  val c = Hub.colors
  val talk by rememberUpdatedState(a.onTalk)
  val press by rememberUpdatedState(hold)
  Row(
    modifier.fillMaxWidth().heightIn(min = 64.dp).background(c.accent, ControlShape)
      .semantics { role = Role.Button; contentDescription = "Answer by voice. Hold to talk."; onClick { talk(); true } }
      .pointerInput(Unit) { detectTapGestures(onPress = { press() }) }
      .padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
  ) {
    Glyph(G.Mic, size = 20.dp, tint = c.inv)
    Text("Answer by voice", style = Hub.type.buttonLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = c.inv))
  }
}

@Composable
private fun SmallVerbs(walk: WalkState, a: WalkActions) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    if (walk.phase == WalkPhase.Paused) HubButton("Resume", a.onResume, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, glyph = G.Play)
    else HubButton("Pause", a.onPause, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, glyph = G.Pause, contentDescription = "Pause reading")
    HubButton("Again", a.onAgain, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, glyph = G.Rep, contentDescription = "Read it again")
    HubButton("Later", a.onLater, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Large, contentDescription = "Later, on this phone, for an hour")
  }
}

/** Still relevant? and Ask for more context, 64 dp text buttons, only on an ask that can be put to its agent. A tap goes through the undo hold. */
@Composable
private fun NudgeVerbs(walk: WalkState, ask: Ask, a: WalkActions) {
  if (!ask.canNudge) return
  val of = if (walk.confidential) "" else ": ${ask.sentence}"
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    HubButton("Still relevant?", { a.onNudge(NudgeAsk.Relevance) }, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Walk, contentDescription = "Ask ${ask.agent} if this still matters$of")
    HubButton("Ask for more context", { a.onNudge(NudgeAsk.Context) }, Modifier.weight(1f), kind = ButtonKind.Text, size = ButtonSize.Walk, contentDescription = "Ask ${ask.agent} for more context$of")
  }
}

/** D2 and D4: voice first. The captions, the answers as big rows or Approve and Decline, then Answer by voice. */
@Composable
private fun VoiceAsk(walk: WalkState, ask: Ask, run: RunView?, a: WalkActions, hold: () -> Unit, initialPile: Boolean) {
  var pileOpen by rememberSaveable(ask.id) { mutableStateOf(initialPile) }
  val pile = run?.pile
  Column(Modifier.fillMaxSize()) {
    SmallTopBar(runTitle(run, "Reading"), titleMuted = true, onBack = a.onEnd, backDescription = "End walk mode", leadGlyph = G.Close) {
      Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Glyph(G.Head, description = if (walk.report?.headphones == true) "Reading to the headset" else "Reading on the speaker", tint = Hub.colors.ink2) }
    }
    Progress(run)
    Body(Modifier.weight(1f)) {
      Where(ask)
      Captions(walk)
      Notice(walk)
      if (pile != null) PileOffer(pile, { pileOpen = true }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).widthIn(max = 640.dp), big = true)
    }
    UndoLine(run, walk, a.onUndo)
    Dock {
      if (ask.kind == AskKind.Approval) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          HubButton("Approve", { a.onDecide(true) }, Modifier.weight(1f), size = ButtonSize.Walk, contentDescription = "Approve ${ask.agent}: ${ask.sentence}")
          HubButton("Decline", { a.onDecide(false) }, Modifier.weight(1f), size = ButtonSize.Walk, contentDescription = "Decline ${ask.agent}: ${ask.sentence}")
        }
      } else if (ask.answers.isNotEmpty()) {
        BigAnswers(ask, a)
      }
      TalkButton(a, hold)
      SmallVerbs(walk, a)
      NudgeVerbs(walk, ask, a)
    }
  }
  if (pileOpen && pile != null) PileSheet(pile, { asks, label -> pileOpen = false; a.onPile(asks, label) }, { pileOpen = false }, big = true)
}

/** V1: noisy, or voice off. The ask looks as it does in a run, buttons in front; the mic, when there is one, sits in the app bar. */
@Composable
private fun ButtonsAsk(walk: WalkState, ask: Ask, run: RunView?, a: WalkActions, hold: () -> Unit, initialPile: Boolean) {
  val c = Hub.colors
  var pileOpen by rememberSaveable(ask.id) { mutableStateOf(initialPile) }
  val pile = run?.pile
  val q = walk.quality
  var replying by rememberSaveable(ask.id) { mutableStateOf((walk.typing || ask.answers.isEmpty()) && ask.kind == AskKind.Question) }
  var reply by rememberSaveable(ask.id) { mutableStateOf("") }
  val opts = AnswerOptions.of(ask.answers)
  val pick = opts.firstOrNull()?.takeIf { it.recommended && ask.kind == AskKind.Question }
  Column(Modifier.fillMaxSize()) {
    SmallTopBar(runTitle(run, "").trim(), titleMuted = true, onBack = a.onEnd, backDescription = "End walk mode", leadGlyph = G.Close) {
      if (walk.canTalk) {
        val talk by rememberUpdatedState(a.onTalk)
        val press by rememberUpdatedState(hold)
        Box(
          Modifier.size(48.dp).semantics { role = Role.Button; contentDescription = "Hold to answer by voice"; onClick { talk(); true } }
            .pointerInput(Unit) { detectTapGestures(onPress = { press() }) },
          contentAlignment = Alignment.Center,
        ) { Glyph(G.Mic, tint = c.ink) }
      }
    }
    Progress(run)
    Body(Modifier.weight(1f)) {
      val (word, line) =
        when {
          walk.voiceFirst -> "Reply on screen" to "This ask has no answers to say. Type a reply, or say later or next."
          !walk.voice && q?.listens == true -> "Voice off" to "Voice is off for this walk. Tap an answer or type."
          q == AudioQuality.Noisy -> "Noisy here" to "Voice may mishear. Tap an answer, or hold the mic to speak."
          q == AudioQuality.TooNoisy -> "Too noisy for voice" to "Voice is off for now. Tap an answer or type."
          q == AudioQuality.NotOnPhone -> "Not on this phone" to "No speech pack on this phone, so voice is off. The asks are still read aloud."
          else -> "Microphone off" to "Voice answers are off. The asks are still read aloud."
        }
      Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth().background(c.sunk, ControlShape).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Meter(q?.bars ?: 0, 3)
        Column(Modifier.weight(1f)) {
          Text(word, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink))
          Text(line, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
        }
      }
      Where(ask)
      Captions(walk, size = 20)
      Notice(walk)
      if (pile != null) PileOffer(pile, { pileOpen = true }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).widthIn(max = 640.dp), big = true)
      if (ask.kind == AskKind.Question) {
        OpenAnswers(ask.agent, opts, { v -> opts.firstOrNull { it.value == v }?.let(a.onAnswer) }, { replying = true }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).widthIn(max = 640.dp))
        if (replying) {
          Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            HubField(reply, { reply = it }, Modifier.weight(1f), hint = "Your reply", description = "Reply to ${ask.agent}", keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), onAction = { if (reply.isNotBlank()) a.onReply(reply.trim()) })
            Box(Modifier.size(52.dp).border(1.dp, c.lineStrong, ControlShape), contentAlignment = Alignment.Center) {
              HubIconButton(G.Send, "Send reply to ${ask.agent}", { if (reply.isNotBlank()) a.onReply(reply.trim()) })
            }
          }
        }
      }
    }
    UndoLine(run, walk, a.onUndo)
    Dock {
      NudgeVerbs(walk, ask, a)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Later", a.onLater, size = ButtonSize.Walk, contentDescription = "Later, on this phone, for an hour")
        when {
          ask.kind == AskKind.Approval -> {
            HubButton("Decline", { a.onDecide(false) }, Modifier.weight(1f), size = ButtonSize.Walk, contentDescription = "Decline ${ask.agent}: ${ask.sentence}")
            HubButton("Approve", { a.onDecide(true) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Walk, contentDescription = "Approve ${ask.agent}: ${ask.sentence}")
          }
          pick != null -> HubButton("Send: ${pick.label}", { a.onAnswer(pick) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Walk, glyph = G.Star, contentDescription = "Send ${pick.label}, recommended")
          else -> HubButton("Pick an answer", {}, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Walk, enabled = false)
        }
      }
    }
  }
  if (pileOpen && pile != null) PileSheet(pile, { asks, label -> pileOpen = false; a.onPile(asks, label) }, { pileOpen = false }, big = true)
}

/** D3 and V4: what was heard, word by word, and what it was taken as. Nothing goes until send or Send. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeardScreen(walk: WalkState, transcript: Transcript, said: Said?, level: Float, run: RunView?, a: WalkActions, fixing: Int?) {
  val c = Hub.colors
  val ask = walk.ask
  var fix by remember { mutableStateOf(fixing) }
  val listening = said == null
  Column(Modifier.fillMaxSize()) {
    SmallTopBar(if (listening) "Listening" else "Listening paused", titleMuted = true, onBack = a.onEnd, backDescription = "End walk mode", leadGlyph = G.Close) {
      if (listening) Box(Modifier.padding(end = 16.dp).semantics { contentDescription = "Microphone on" }) { Meter((level * 4).toInt().coerceIn(1, 4), 4) }
    }
    Body(Modifier.weight(1f)) {
      Label("You said", top = 8.dp)
      if (transcript.words.isEmpty()) {
        Text("...", style = Hub.type.itemTitle.copy(fontSize = 22.sp, color = c.ink3), modifier = Modifier.padding(horizontal = 16.dp))
      } else {
        FlowRow(Modifier.padding(horizontal = 12.dp).widthIn(max = 640.dp)) {
          transcript.words.forEachIndexed { i, w -> Word(w, if (listening) null else ({ fix = i })) }
        }
      }
      Label("Heard as")
      Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().border(1.dp, c.lineStrong, ControlShape)) {
        val (label, rec) =
          when (said) {
            null -> "Listening..." to false
            is Said.Choose -> said.option.label to said.option.recommended
            Said.Approve -> "Approve" to false
            Said.Decline -> "Decline" to false
            is Said.Nudge -> (if (said.ask == NudgeAsk.Context) "Ask ${ask?.agent} for more context" else "Ask ${ask?.agent} if this still matters") to false
            else -> "Nothing matched" to false
          }
        val matched = said is Said.Choose || said == Said.Approve || said == Said.Decline || said is Said.Nudge
        Row(
          Modifier.fillMaxWidth().background(if (rec) c.accentBg else androidx.compose.ui.graphics.Color.Transparent)
            .drawBehind { if (matched) drawRect(c.accent, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
            .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(Modifier.weight(1f)) {
            Text(label, style = Hub.type.body.copy(fontSize = 18.sp, fontWeight = if (matched) FontWeight.SemiBold else FontWeight.Normal, color = if (matched) c.ink else c.ink2))
            val note = (walk.phase as? WalkPhase.Confirm)?.heard?.note?.takeIf { ask?.kind == AskKind.Approval }
            if (note != null) Text("Note: \"$note\"", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
            if (!listening) Text(if (matched) "Tap a word above to fix it." else "Say ${if (ask?.kind == AskKind.Approval) "approve or decline" else "one, two or three"}, or tap a word above to fix it.", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
          }
          if (rec) RecommendedMark()
        }
      }
      val hint = buildAnnotatedString {
        append("Say ")
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.ink)) { append("send") }
        append(", or tap Send. Say ")
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.ink)) { append("cancel") }
        append(" to try again.")
      }
      Text(hint, style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
      Notice(walk)
    }
    UndoLine(run, walk, a.onUndo)
    Dock {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Cancel", a.onCancel, Modifier.widthIn(min = 96.dp), size = ButtonSize.Walk, contentDescription = "Cancel, nothing is sent")
        val pick = walk.picked?.said
        val (text, rec) =
          when (pick) {
            is Said.Choose -> "Send: ${pick.option.label}" to pick.option.recommended
            Said.Approve -> "Send: Approve" to false
            Said.Decline -> "Send: Decline" to false
            is Said.Nudge -> (if (pick.ask == NudgeAsk.Context) "Send: Ask for more" else "Send: Still relevant?") to false
            else -> "Send" to false
          }
        HubButton(text, a.onSend, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Walk, glyph = if (rec) G.Star else null, enabled = pick != null, contentDescription = if (rec) "$text, recommended" else text)
      }
    }
  }
  val at = fix
  val word = at?.let { transcript.words.getOrNull(it) }
  if (at != null && word != null) FixWord(word, { fix = null }, { w -> fix = null; a.onFixWord(at, w) }, { fix = null; a.onTalk() })
}

/** A word of what was heard. An unsure one has a dotted underline. Tapping any word offers to fix it. */
@Composable
private fun Word(w: HeardWord, onTap: (() -> Unit)?) {
  val c = Hub.colors
  val ink = c.lineStrong
  Box(
    Modifier.heightIn(min = 48.dp).then(if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap).semantics { contentDescription = "${w.text}${if (w.unsure) ", unsure" else ""}. Fix this word" } else Modifier)
      .padding(horizontal = 5.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      w.text, style = Hub.type.itemTitle.copy(fontSize = 22.sp, lineHeight = 31.sp, fontWeight = FontWeight.Medium, color = c.ink),
      modifier = Modifier.drawBehind {
        if (w.unsure) {
          val y = size.height - 2.dp.toPx()
          drawLine(ink, Offset(0f, y), Offset(size.width, y), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
        }
      },
    )
  }
}

/** V4: the recogniser's other guesses for one word, retype it, or say it again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FixWord(w: HeardWord, onClose: () -> Unit, onReplace: (String) -> Unit, onSayAgain: () -> Unit) {
  var typing by remember { mutableStateOf(false) }
  var typed by remember { mutableStateOf(w.text) }
  HubSheet("Replace \"${w.text}\"", onClose) {
    if (w.alternatives.isNotEmpty()) {
      FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (listOf(w.text) + w.alternatives).forEach { alt -> HubButton(alt, { onReplace(alt) }, size = ButtonSize.Large, contentDescription = "Use $alt") }
      }
    } else {
      Text("The recogniser was sure of this word. Retype it or say it again.", style = Hub.type.meta.copy(fontSize = 14.sp, color = Hub.colors.ink2), modifier = Modifier.padding(horizontal = 16.dp))
    }
    if (typing) {
      Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        HubField(typed, { typed = it }, Modifier.weight(1f), hint = "The word", description = "Replacement word", keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), onAction = { if (typed.isNotBlank()) onReplace(typed.trim()) })
        HubButton("Replace", { if (typed.isNotBlank()) onReplace(typed.trim()) }, size = ButtonSize.Large)
      }
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      HubButton("Type it", { typing = true }, Modifier.weight(1f), size = ButtonSize.Large, glyph = G.Kb)
      HubButton("Say it again", onSayAgain, Modifier.weight(1f), size = ButtonSize.Large, glyph = G.Mic)
    }
  }
}

/** D5: what was answered, what was handed back to the screen and why, and that the mic and the speaker are off. */
@Composable
private fun EndedScreen(walk: WalkState, run: RunView?, a: WalkActions) {
  val answered = run?.done?.answered?.size ?: 0
  val decisions = run?.done?.decisions ?: answered
  val asked = run?.done?.asked?.size ?: 0
  val back = walk.handedBack
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode ended", titleMuted = true, onBack = a.onLeave, backDescription = "Close walk mode", leadGlyph = G.Close)
    Body(Modifier.weight(1f)) {
      val said =
        when {
          answered == 0 -> "Nothing answered"
          decisions < answered -> "$answered answered in $decisions ${if (decisions == 1) "decision" else "decisions"}"
          else -> "$answered answered"
        }
      Lede("$said${if (asked > 0) ", $asked asked the agent" else ""}. You can stop here.")
      when (back.size) {
        0 -> Unit
        1 -> Para("One ask needs a screen: ${back[0].second}. It is waiting on Now.", Hub.colors.ink)
        else -> Para("${back.size} asks need a screen: they do not read well aloud. They are waiting on Now.", Hub.colors.ink)
      }
      Para("The mic is off. Nothing will be read aloud.", Hub.colors.ink)
    }
    UndoLine(run, walk.copy(voice = false), a.onUndo)
    Dock {
      HubButton("Done", a.onLeave, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Walk, contentDescription = "Done, back to Now")
      back.firstOrNull()?.let { (ask, _) ->
        HubButton("Open it on screen", { a.onOpenAsk(ask) }, Modifier.fillMaxWidth(), kind = ButtonKind.Text, size = ButtonSize.Large, contentDescription = "Open on screen: ${ask.sentence}")
      }
    }
  }
}

@Composable
private fun EmptyScreen(a: WalkActions) {
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Walk mode", onBack = a.onLeave)
    Body(Modifier.weight(1f)) {
      Lede("Nothing to read.")
      Para("No asks need you. Walk mode does not wait for new ones. Turn it on again when your notifications show one.")
    }
    Dock { HubButton("Back to Now", a.onLeave, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Large) }
  }
}

/** V5, Voice settings: the privacy line, speech and voice engines, downloadable packs, speed, what the speaker reads, and how the mic opens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
  info: dev.agync.agenthub.voice.VoiceInfo,
  prefs: dev.agync.agenthub.data.DevicePrefs,
  onBack: () -> Unit,
  onSpeed: (Float) -> Unit,
  onSpeaker: (SpeakerReads) -> Unit,
  onListenAfter: (Boolean) -> Unit,
  initialSheet: Boolean = false,
  modelsState: VoiceModelsState = VoiceModelsState(),
  onSelectTts: (TtsEngine, String) -> Unit = { _, _ -> },
  onSelectStt: (SttEngine) -> Unit = {},
  onDownloadModel: (ModelPackId) -> Unit = {},
  onCancelModel: (ModelPackId) -> Unit = {},
  onDeleteModel: (ModelPackId) -> Unit = {},
  onPreviewVoice: (String) -> Unit = {},
) {
  val c = Hub.colors
  var sheet by rememberSaveable { mutableStateOf(initialSheet) }
  var voiceSheet by rememberSaveable { mutableStateOf(false) }
  var confirmDeletePack by rememberSaveable { mutableStateOf<ModelPackId?>(null) }
  val reads = SpeakerReads.of(prefs.speakerReads)
  val ttsEngine = TtsEngine.of(prefs.ttsEngine)
  val sttEngine = SttEngine.of(prefs.sttEngine)
  val kokoroReady = modelsState.kokoro is ModelState.Ready
  val tinyAsrReady = modelsState.tinyAsr is ModelState.Ready
  val activeVoice = KokoroVoices.byId(prefs.ttsVoiceId)
  val voiceLabel =
    if (ttsEngine == TtsEngine.Kokoro && kokoroReady) "${activeVoice.name} (${activeVoice.accent}), Kokoro"
    else info.voice
  Column(Modifier.fillMaxSize().background(c.bg)) {
    SmallTopBar("Voice", onBack = onBack)
    Body(Modifier.weight(1f)) {
      Para("Voice stays on this phone. Speech and recognition run locally once downloaded. Only your answer goes to your hub.", c.ink)
      Box(Modifier.padding(top = 12.dp))
      KvRow("Speech pack") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Value(info.speechPack)
          if (tinyAsrReady) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              dev.agync.agenthub.ui.theme.HubChip("TinyASR", sttEngine == SttEngine.TinyAsr, { onSelectStt(SttEngine.TinyAsr) })
              dev.agync.agenthub.ui.theme.HubChip("Phone default", sttEngine == SttEngine.System, { onSelectStt(SttEngine.System) })
            }
          }
        }
      }
      KvRow("Voice", end = { HubButton("Change", { voiceSheet = true }, size = ButtonSize.Large, contentDescription = "Change voice") }) {
        Value(voiceLabel)
      }
      ModelPackRow(
        key = "Voice model",
        pack = ModelPackId.KokoroEn,
        state = modelsState.kokoro,
        onDownload = { onDownloadModel(ModelPackId.KokoroEn) },
        onCancel = { onCancelModel(ModelPackId.KokoroEn) },
        onDelete = { confirmDeletePack = ModelPackId.KokoroEn },
      )
      ModelPackRow(
        key = "Speech model",
        pack = ModelPackId.TinyAsrEn,
        state = modelsState.tinyAsr,
        onDownload = { onDownloadModel(ModelPackId.TinyAsrEn) },
        onCancel = { onCancelModel(ModelPackId.TinyAsrEn) },
        onDelete = { confirmDeletePack = ModelPackId.TinyAsrEn },
      )
      KvRow("Speed") {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          listOf(0.8f, 1f, 1.2f, 1.5f).forEach { s ->
            dev.agync.agenthub.ui.theme.HubChip(if (s == 1f) "1.0" else s.toString(), prefs.voiceSpeed == s, { onSpeed(s) })
          }
        }
      }
      KvRow("On speaker", end = { HubButton("Change", { sheet = true }, size = ButtonSize.Large, contentDescription = "Change what is read on the speaker") }) { Value(readsLabel(reads)) }
      Row(
        Modifier.fillMaxWidth().hairlineTop(c.line).heightIn(min = 48.dp)
          .switchRow(prefs.listenAfterReading, onListenAfter)
          .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Listen after reading", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink3), modifier = Modifier.width(120.dp))
        Text(if (prefs.listenAfterReading) "On: the mic opens after the options" else "Off: hold the mic", style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink), modifier = Modifier.weight(1f))
        dev.agync.agenthub.ui.theme.HubSwitch(prefs.listenAfterReading, null)
      }
      Box(Modifier.fillMaxWidth().hairlineTop(c.line).hairlineBottom(c.line)) {
        KvRow("Send by voice") { Value("Say \"send\", always") }
      }
      Para("There is no automatic send to turn on. Every answer waits 5 seconds on the phone with an Undo.")
    }
  }
  if (sheet) {
    HubSheet("On speaker", { sheet = false }) {
      SpeakerReads.entries.forEach { r ->
        Row(
          Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(r == reads, role = Role.RadioButton, onClick = { onSpeaker(r); sheet = false }).padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { stateDescription = if (r == reads) "Selected" else "Not selected" },
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          HubRadio(r == reads)
          Column(Modifier.weight(1f)) {
            Text(r.label, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink))
            Text(r.detail, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
          }
        }
      }
    }
  }
  if (voiceSheet) {
    val systemSelected = ttsEngine == TtsEngine.System || !kokoroReady
    HubSheet("Voice", { voiceSheet = false }) {
      Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
        Row(
          Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(systemSelected, role = Role.RadioButton, onClick = { onSelectTts(TtsEngine.System, prefs.ttsVoiceId); voiceSheet = false })
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { stateDescription = if (systemSelected) "Selected" else "Not selected" },
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          HubRadio(systemSelected)
          Column(Modifier.weight(1f)) {
            Text("Phone default", style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink))
            Text("Android offline voice", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
          }
        }
        KokoroVoices.all.forEach { voice ->
          val selected = kokoroReady && ttsEngine == TtsEngine.Kokoro && prefs.ttsVoiceId == voice.id
          Row(
            Modifier.fillMaxWidth().hairlineTop(c.line).padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              Modifier.weight(1f).heightIn(min = 56.dp)
                .selectable(
                  selected = selected,
                  enabled = kokoroReady,
                  role = Role.RadioButton,
                  onClick = { onSelectTts(TtsEngine.Kokoro, voice.id); voiceSheet = false },
                )
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                .semantics {
                  stateDescription = when {
                    !kokoroReady -> "Unavailable, download Kokoro first"
                    selected -> "Selected"
                    else -> "Not selected"
                  }
                },
              horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
              HubRadio(selected)
              Column(Modifier.weight(1f)) {
                Text(voice.name, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = if (kokoroReady) c.ink else c.ink3))
                Text("${voice.accent}, ${voice.note}", style = Hub.type.meta.copy(fontSize = 14.sp, color = if (kokoroReady) c.ink2 else c.ink3))
                if (!kokoroReady) Text("Download Kokoro first", style = Hub.type.meta.copy(fontSize = 12.sp, color = c.ink3))
              }
            }
            if (kokoroReady) {
              HubIconButton(G.Play, "Preview ${voice.name}", { onPreviewVoice(voice.id) }, glyphSize = 20.dp)
            }
          }
        }
      }
    }
  }
  confirmDeletePack?.let { pack ->
    val sizeText = (modelsState[pack] as? ModelState.Ready)?.let { " (${formatModelSize(it.sizeBytes)})" }.orEmpty()
    HubDialog(
      title = "Delete ${pack.label}?",
      body = "This removes the downloaded model from this phone$sizeText. Walk mode falls back to the phone default until you download it again.",
      onDismiss = { confirmDeletePack = null },
      confirmLabel = "Delete",
      onConfirm = {
        confirmDeletePack = null
        onDeleteModel(pack)
      },
      destructive = true,
    )
  }
}

@Composable
private fun ModelPackRow(
  key: String,
  pack: ModelPackId,
  state: ModelState,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  onDelete: () -> Unit,
) {
  val c = Hub.colors
  when (state) {
    ModelState.NotDownloaded ->
      KvRow(key, end = { HubButton("Download", onDownload, size = ButtonSize.Large, contentDescription = "Download ${pack.label}") }) {
        Column {
          Value(pack.label)
          Text("Not downloaded, ~${pack.approxMb} MB", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
        }
      }
    is ModelState.Downloading -> {
      val fraction = state.fraction
      val status =
        if (fraction != null) "Downloading ${(fraction * 100).toInt()}%"
        else "Downloading ${formatModelSize(state.bytesDone)}"
      KvRow(key, end = { HubButton("Cancel", onCancel, size = ButtonSize.Large, contentDescription = "Cancel ${pack.label} download") }) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Value(pack.label)
          Text(status, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
          if (fraction != null) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(c.line, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)).clearAndSetSemantics {}) {
              Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(c.ink2, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            }
          }
        }
      }
    }
    ModelState.Extracting ->
      KvRow(key) {
        Column {
          Value(pack.label)
          Text("Unpacking...", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
        }
      }
    is ModelState.Ready ->
      KvRow(key, end = { HubButton("Delete", onDelete, kind = ButtonKind.Danger, size = ButtonSize.Large, contentDescription = "Delete ${pack.label}") }) {
        Column {
          Value(pack.label)
          Text("Downloaded, ${formatModelSize(state.sizeBytes)}", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
        }
      }
    is ModelState.Failed ->
      KvRow(key, end = { HubButton("Retry", onDownload, size = ButtonSize.Large, contentDescription = "Retry ${pack.label} download") }) {
        Column {
          Value(pack.label)
          Text(state.reason, style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2))
        }
      }
  }
}
