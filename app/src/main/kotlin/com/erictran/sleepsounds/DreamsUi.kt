package com.erictran.sleepsounds

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

private const val SAVE_AFTER_MS = 800L

/** The dream journal, with anything that needs an answer first. */
fun LazyListScope.dreamList(
    vm: MainViewModel,
    nights: List<Night>,
    dreams: List<Dream>,
    playback: ClipPlayer.State,
    canPlay: Boolean,
    onOpen: (String) -> Unit,
) {
    item { SectionTitle(if (dreams.isEmpty()) "Dreams" else countOf(dreams.size, "dream")) }
    item { SearchStatus(vm) }
    nights.forEach { night ->
        items(night.unsure, key = { "${night.id}/${it.clips.first()}" }) { unsure ->
            val events = unsure.clips.mapNotNull { name -> night.events.firstOrNull { it.clip.name == name } }
            val first = events.firstOrNull() ?: return@items
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Is this a dream log?", style = MaterialTheme.typography.titleMedium, color = Amber)
                    Text(formatStart(first.startedAt), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(unsure.heard, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlayButton(playback.playing && playback.clip == first.clip, canPlay) { vm.player.toggle(first) }
                        Button(onClick = {
                            vm.player.stop()
                            vm.markDream(night, events, unsure.heard)
                        }) { Text("Yes") }
                        TextButton(onClick = {
                            vm.player.stop()
                            vm.dismissDream(night, unsure)
                        }) { Text("No") }
                    }
                }
            }
        }
    }
    if (dreams.isEmpty()) {
        item {
            Text(
                "When you wake up while recording, say “dream log” and describe your dream. " +
                    "It will be written down here after you stop the recording. “Morning dream log” works too, and is labeled Morning.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
    if (dreams.size >= 2) item { RepeatsCard(dreams) }
    items(dreams, key = { it.id }) { dream ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.clip(CardDefaults.shape).clickable { onOpen(dream.id) },
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(dream.details.title.ifBlank { "Dream" }, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(
                        formatStart(dream.startedAt),
                        "Morning".takeIf { dream.morning },
                        "Lucid".takeIf { dream.details.lucid == Lucid.YES },
                    ).joinToString(" · "),
                    color = DreamColor,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    dream.details.summary.ifBlank { dream.text }.ifBlank { dream.missingText() },
                    color = if (dream.text.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun Dream.missingText() = if (transcribed) "No words could be made out. You can listen and write it down." else "Not written down yet"

@Composable
private fun SearchStatus(vm: MainViewModel) {
    val progress by vm.dreamProgress.collectAsStateWithLifecycle()
    val problem by vm.dreamProblem.collectAsStateWithLifecycle()
    var downloading by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        progress?.let { (done, total) ->
            Text("Listening for dream logs, $done of $total clips. Keep the app open.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(
                progress = { done.toFloat() / total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = DreamColor,
                trackColor = Raised,
                drawStopIndicator = {},
            )
        }
        when (problem) {
            null -> Unit
            MainViewModel.DreamProblem.NOT_SUPPORTED -> Text(
                "This phone cannot turn speech into text by itself. In a night, open a clip's menu and choose " +
                    "“This is a dream log” to keep it here.",
                color = Amber,
            )
            MainViewModel.DreamProblem.LANGUAGE_MISSING -> {
                Text(
                    if (downloading) "Android is fetching its English speech model. Try again in a few minutes."
                    else "Android's English speech model is not on this phone yet. After the download everything stays on the phone.",
                    color = Amber,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!downloading) {
                        Button(onClick = {
                            downloading = true
                            vm.downloadSpeech()
                        }) { Text("Download") }
                    }
                    TextButton(onClick = vm::searchForDreams) { Text("Try again") }
                }
            }
            MainViewModel.DreamProblem.FAILED -> {
                Text("Could not finish listening for dream logs. Your recordings are safe.", color = Amber)
                TextButton(onClick = vm::searchForDreams) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun PlayButton(playing: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        if (playing) Icon(painterResource(R.drawable.ic_pause), contentDescription = "Pause")
        else Icon(painterResource(R.drawable.ic_play), contentDescription = "Play")
    }
}

/** One dream: listen to it, read it, correct it. Changes are saved while typing. */
@Composable
fun DreamScreen(
    dream: Dream,
    playback: ClipPlayer.State?,
    canPlay: Boolean,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onText: (String) -> Unit,
    onDetails: (DreamDetails) -> Unit,
    onDelete: (wasDream: Boolean) -> Unit,
) {
    var text by rememberSaveable(dream.id, dream.transcribed) { mutableStateOf(dream.text) }
    var menuOpen by remember { mutableStateOf(false) }
    // Whether it was a dream after all, while asking for confirmation.
    var removing by remember { mutableStateOf<Boolean?>(null) }
    val unsaved by rememberUpdatedState(text.takeIf { it != dream.text })
    val save by rememberUpdatedState(onText)
    LaunchedEffect(text) {
        delay(SAVE_AFTER_MS)
        unsaved?.let(save)
    }
    DisposableEffect(dream.id) {
        onDispose { if (removing == null) unsaved?.let(save) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                Text(
                    formatStart(dream.startedAt),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(painterResource(R.drawable.ic_more), contentDescription = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Not a dream log") }, onClick = {
                            menuOpen = false
                            removing = false
                        })
                        DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = {
                            menuOpen = false
                            removing = true
                        })
                    }
                }
            }
        },
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(playback?.playing == true, canPlay, onTogglePlay)
                Text(
                    if (canPlay) formatDuration(dream.audioMs) else "Playback is off while recording.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (playback != null) {
                LinearProgressIndicator(
                    progress = { (playback.positionMs.toFloat() / dream.audioMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = DreamColor,
                    trackColor = Raised,
                    drawStopIndicator = {},
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(dream.missingText()) },
                minLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            DetailsCard(dream.details, onDetails)
            if (dream.heard.isNotBlank() && DreamFinder.dreamText(dream.heard) != text) {
                Text("Original words", style = MaterialTheme.typography.titleMedium)
                Text(dream.heard, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    removing?.let { wasDream ->
        ConfirmDelete(
            title = if (wasDream) "Delete this dream?" else "Not a dream log?",
            text = if (wasDream) "Its text and audio will be removed from the journal. The clip stays in its night."
            else "It will be removed from the journal, with anything you wrote, and count as sleep talking again.",
            onConfirm = { onDelete(wasDream) },
            onDismiss = { removing = null },
        )
    }
}

/** Everything found in the dream. Each line can be corrected. */
@Composable
private fun DetailsCard(details: DreamDetails, onDetails: (DreamDetails) -> Unit) {
    var editing by remember { mutableStateOf<Field?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Field.entries.forEach { field ->
                Column(Modifier.fillMaxWidth().clickable { editing = field }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(field.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(field.read(details).ifBlank { "None" })
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Did you know you were dreaming?", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Lucid.entries.forEach {
                        FilterChip(selected = details.lucid == it, onClick = { onDetails(details.copy(lucid = it)) }, label = { Text(it.label) })
                    }
                }
            }
        }
    }
    editing?.let { field ->
        var value by rememberSaveable(field) { mutableStateOf(field.read(details)) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(field.label) },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    supportingText = if (field.isList) ({ Text("Separate with commas") }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    editing = null
                    onDetails(field.write(details, value))
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

private enum class Field(
    val label: String,
    val isList: Boolean,
    val read: (DreamDetails) -> String,
    val write: (DreamDetails, String) -> DreamDetails,
) {
    TITLE("Title", false, { it.title }, { d, v -> d.copy(title = v.trim()) }),
    SUMMARY("Summary", false, { it.summary }, { d, v -> d.copy(summary = v.trim()) }),
    PEOPLE("People", true, { it.people.joinToString(", ") }, { d, v -> d.copy(people = v.toItems()) }),
    PLACES("Places", true, { it.places.joinToString(", ") }, { d, v -> d.copy(places = v.toItems()) }),
    THEMES("Themes", true, { it.themes.joinToString(", ") }, { d, v -> d.copy(themes = v.toItems()) }),
}

private fun String.toItems() = split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

@Composable
private fun RepeatsCard(dreams: List<Dream>) {
    val groups = listOf(
        "People" to DreamAnalysis.repeats(dreams.map { it.details.people }),
        "Places" to DreamAnalysis.repeats(dreams.map { it.details.places }),
        "Themes" to DreamAnalysis.repeats(dreams.map { it.details.themes }),
    ).filter { it.second.isNotEmpty() }
    if (groups.isEmpty()) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("What keeps repeating", style = MaterialTheme.typography.titleMedium)
            groups.forEach { (label, repeats) ->
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(repeats.take(MAX_REPEATS).joinToString(" · ") { "${it.what} ${it.dreams}" })
            }
        }
    }
}

private const val MAX_REPEATS = 5

/** A few taps in the morning. Each answer is saved at once, and can be changed later on the night's own page. */
@Composable
fun CheckInCard(night: Night, hasDream: Boolean, inMorning: Boolean = true, onAnswer: (CheckIn) -> Unit) {
    val answers = night.checkIn
    val dreamed = answers.dreamed ?: if (hasDream) true else null
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (inMorning) "Good morning" else "Dreams", style = MaterialTheme.typography.titleMedium)
            Question("Did you dream?", dreamed) { onAnswer(answers.copy(dreamed = it, lucid = answers.lucid.takeIf { _ -> it }, done = !it)) }
            if (dreamed == true) {
                Question("Did you know you were dreaming?", answers.lucid) { onAnswer(answers.copy(dreamed = true, lucid = it, done = true)) }
            }
            if (inMorning) TextButton(onClick = { onAnswer(answers.copy(done = true)) }) { Text("Skip") }
        }
    }
}

@Composable
private fun Question(text: String, answer: Boolean?, onAnswer: (Boolean) -> Unit) {
    Text(text)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = answer == true, onClick = { onAnswer(true) }, label = { Text("Yes") })
        FilterChip(selected = answer == false, onClick = { onAnswer(false) }, label = { Text("No") })
    }
}
