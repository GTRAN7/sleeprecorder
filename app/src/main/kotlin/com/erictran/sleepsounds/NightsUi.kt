package com.erictran.sleepsounds

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider

@Composable
fun NightCard(night: Night, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.clip(CardDefaults.shape).clickable(onClick = onClick),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(formatStart(night.startedAt), style = MaterialTheme.typography.titleMedium)
            Text(
                "${formatDuration(night.durationMs)} · until ${formatTimeOfDay(night.endTime())}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(night.summary())
            NightWarnings(night)
        }
    }
}

@Composable
private fun NightWarnings(night: Night) {
    if (night.endedAt == null) {
        Text("Cut off: ${night.stopReason ?: "the phone stopped the recording early."}", color = MaterialTheme.colorScheme.error)
    } else if (night.stopReason != null) {
        Text(night.stopReason, color = MaterialTheme.colorScheme.error)
    }
    if (night.gaps.isNotEmpty()) {
        Text(
            "${countOf(night.gaps.size, "gap")}, ${formatDuration(night.gaps.sumOf { it.lengthMs })} not recorded",
            color = Amber,
        )
    }
    if (night.blockedMs > 0) {
        Text("Microphone in use by something else for ${formatDuration(night.blockedMs)}", color = Amber)
    }
}

/** What can be done with a clip. */
class ClipActions(
    val onTogglePlay: (SoundEvent, Boolean) -> Unit,
    val onFavorite: (SoundEvent, Boolean) -> Unit,
    val onReject: (SoundEvent, Boolean) -> Unit,
    val onDelete: (SoundEvent) -> Unit,
    val onMarkDream: (SoundEvent) -> Unit,
    val onOpenDream: (String) -> Unit,
)

private const val FILTER_ALL = "all"
private const val FILTER_FAVORITES = "favorites"
private const val FILTER_REJECTED = "rejected"
private const val FILTER_DREAMS = "dreams"
val DreamColor = Color(0xFF9085E9)

/** Everything caught during one night, in order, with a strip showing when it happened. */
@Composable
fun NightScreen(
    night: Night,
    playback: ClipPlayer.State,
    canPlay: Boolean,
    onBack: () -> Unit,
    actions: ClipActions,
    onNotes: (Set<String>, String) -> Unit,
    onCheckIn: (CheckIn) -> Unit,
    onDeleteNight: () -> Unit,
) {
    val context = LocalContext.current
    var filter by rememberSaveable { mutableStateOf(FILTER_ALL) }
    var deletingNight by remember { mutableStateOf(false) }
    val events = night.events.sortedBy { it.startedAt }
    val heard = events.filterNot { it.rejected || it.dreamId != null }
    val dreamLogs = events.filter { it.dreamId != null && !it.rejected }
    val filters = buildList {
        add(Triple(FILTER_ALL, "All", events.filterNot { it.rejected }))
        add(Triple(FILTER_DREAMS, "Dream logs", dreamLogs))
        add(Triple(FILTER_FAVORITES, "Favorites", heard.filter { it.favorite }))
        SoundType.entries.forEach { type -> add(Triple(type.name, type.label, heard.filter { it.type == type })) }
        add(Triple(FILTER_REJECTED, "Not real", events.filter { it.rejected }))
    }.filter { it.first == FILTER_ALL || it.third.isNotEmpty() }
    // The last clip of a kind may just have been deleted.
    val (activeFilter, _, shown) = filters.firstOrNull { it.first == filter } ?: filters.first()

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
                    formatStart(night.startedAt),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                IconButton(onClick = { deletingNight = true }) {
                    Icon(
                        painterResource(R.drawable.ic_delete),
                        contentDescription = "Delete night",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = insets.calculateTopPadding() + 4.dp,
                bottom = insets.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${formatDuration(night.durationMs)} · until ${formatTimeOfDay(night.endTime())} · " +
                            Formatter.formatShortFileSize(context, night.sizeBytes),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NightWarnings(night)
                    if (!canPlay) {
                        Text("Playback is off while recording.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (heard.any { it.type in TIMELINE_TYPES }) {
                item { Timeline(night) }
            }
            item { NotesCard(night, onNotes) }
            if (night.durationMs >= CheckIn.MIN_NIGHT_MS) {
                item { CheckInCard(night, hasDream = dreamLogs.isNotEmpty(), inMorning = false, onAnswer = onCheckIn) }
            }
            if (filters.size > 2) {
                item {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        filters.forEach { (id, label, matching) ->
                            FilterChip(
                                selected = activeFilter == id,
                                onClick = { filter = id },
                                label = { Text("$label ${matching.size}") },
                            )
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                item {
                    Text(
                        "Nothing was detected this night.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
            items(shown, key = { it.clip.name }) { event ->
                EventRow(
                    event = event,
                    playback = playback.takeIf { it.clip == event.clip },
                    canPlay = canPlay,
                    actions = actions,
                )
            }
        }
    }

    if (deletingNight) {
        ConfirmDelete(
            title = "Delete this night?",
            text = "All ${countOf(night.events.size, "clip")} from ${formatStart(night.startedAt)} will be removed from this phone.",
            onConfirm = onDeleteNight,
            onDismiss = { deletingNight = false },
        )
    }
}

private val NOTE_TAGS = listOf("Alcohol", "Late caffeine", "Cold or stuffy nose", "Slept on back", "Slept on side", "Stressed", "Exercised")

/** Things about the night that may explain what was heard; Trends compares nights by them. */
@Composable
private fun NotesCard(night: Night, onNotes: (Set<String>, String) -> Unit) {
    var tags by remember(night.id) { mutableStateOf(night.tags) }
    var saved by remember(night.id) { mutableStateOf(night.note) }
    var note by rememberSaveable(night.id) { mutableStateOf(night.note) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("About this night", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (NOTE_TAGS + (tags - NOTE_TAGS.toSet())).forEach { tag ->
                    FilterChip(
                        selected = tag in tags,
                        onClick = {
                            tags = if (tag in tags) tags - tag else tags + tag
                            onNotes(tags, saved)
                        },
                        label = { Text(tag) },
                    )
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                placeholder = { Text("Add a note") },
                modifier = Modifier.fillMaxWidth(),
            )
            if (note != saved) {
                TextButton(onClick = {
                    saved = note
                    onNotes(tags, note)
                }) { Text("Save note") }
            }
        }
    }
}

private fun shareClip(context: Context, event: SoundEvent) {
    val name = "${event.type.label} ${formatStart(event.startedAt).replace(':', '.')}.m4a"
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", event.clip, name)
    val send = Intent(Intent.ACTION_SEND)
        .setType("audio/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
fun ConfirmDelete(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private val TIMELINE_TYPES = listOf(SoundType.TALKING, SoundType.LAUGHING, SoundType.SNORING, SoundType.COUGHING)

/** The night from start to end, one lane per kind of sound, with a mark wherever one was heard. */
@Composable
private fun Timeline(night: Night) {
    val lanes = TIMELINE_TYPES
    val spanMs = (night.endTime() - night.startedAt).coerceAtLeast(1)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(54.dp)) {
                val gap = 5.dp.toPx()
                val laneHeight = (size.height - gap * (lanes.size - 1)) / lanes.size
                val radius = CornerRadius(laneHeight / 2)
                lanes.forEachIndexed { i, type ->
                    val top = i * (laneHeight + gap)
                    drawRoundRect(Raised, Offset(0f, top), Size(size.width, laneHeight), radius)
                    night.heard.filter { it.type == type }.flatMap { it.parts }.forEach { part ->
                        val x = (part.startedAt - night.startedAt).toFloat() / spanMs * size.width
                        val width = (part.durationMs.toFloat() / spanMs * size.width)
                            .coerceAtLeast(MIN_MARK_DP.dp.toPx()).coerceAtMost(size.width)
                        drawRoundRect(
                            type.color(),
                            Offset(x.coerceIn(0f, size.width - width), top),
                            Size(width, laneHeight),
                            radius,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    formatTimeOfDay(night.startedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    formatTimeOfDay(night.endTime()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                lanes.forEach { type ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(type.color()))
                        Text(
                            type.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun EventRow(
    event: SoundEvent,
    playback: ClipPlayer.State?,
    canPlay: Boolean,
    actions: ClipActions,
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { actions.onTogglePlay(event, false) }, enabled = canPlay) {
                    if (playback?.playing == true) {
                        Icon(painterResource(R.drawable.ic_pause), contentDescription = "Pause")
                    } else {
                        Icon(painterResource(R.drawable.ic_play), contentDescription = "Play")
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val isDream = event.dreamId != null
                        Box(Modifier.size(10.dp).clip(CircleShape).background(if (isDream) DreamColor else event.type.color()))
                        Text(if (isDream) "Dream log" else event.type.label, style = MaterialTheme.typography.titleMedium)
                        Text(
                            formatPreciseTime(event.startedAt),
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(event.detail(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (event.leadInMs >= MIN_LEAD_IN_MS) {
                        Text(
                            "Play from ${formatDuration(event.leadInMs)} before",
                            color = if (canPlay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(enabled = canPlay, onClick = { actions.onTogglePlay(event, true) })
                                .padding(vertical = 6.dp),
                        )
                    }
                }
                IconButton(onClick = { actions.onFavorite(event, !event.favorite) }) {
                    Icon(
                        painterResource(if (event.favorite) R.drawable.ic_star else R.drawable.ic_star_outline),
                        contentDescription = if (event.favorite) "Remove from favorites" else "Add to favorites",
                        tint = if (event.favorite) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            painterResource(R.drawable.ic_more),
                            contentDescription = "More",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Share") }, onClick = {
                            menuOpen = false
                            shareClip(context, event)
                        })
                        if (event.dreamId != null) {
                            DropdownMenuItem(text = { Text("Open in dream journal") }, onClick = {
                                menuOpen = false
                                actions.onOpenDream(event.dreamId)
                            })
                        } else if (event.type in DreamSearch.VOICES) {
                            DropdownMenuItem(text = { Text("This is a dream log") }, onClick = {
                                menuOpen = false
                                actions.onMarkDream(event)
                            })
                        }
                        DropdownMenuItem(text = { Text(if (event.rejected) "This is a real sound" else "Not a real sound") }, onClick = {
                            menuOpen = false
                            actions.onReject(event, !event.rejected)
                        })
                        DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = {
                            menuOpen = false
                            deleting = true
                        })
                    }
                }
            }
            if (playback != null) {
                LinearProgressIndicator(
                    progress = { (playback.positionMs.toFloat() / event.clipMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = event.type.color(),
                    trackColor = Raised,
                    drawStopIndicator = {},
                )
            }
        }
    }

    if (deleting) {
        ConfirmDelete(
            title = "Delete this clip?",
            text = "${event.type.label} at ${formatTimeOfDay(event.startedAt)} will be removed from this phone.",
            onConfirm = { actions.onDelete(event) },
            onDismiss = { deleting = false },
        )
    }
}

private fun SoundEvent.detail(): String = when (type) {
    SoundType.UNKNOWN -> "Its details were lost"
    SoundType.COUGHING -> "${formatDuration(durationMs)}, about ${countOf(count, "cough")}"
    SoundType.SNORING ->
        "${formatDuration(durationMs)} until ${formatTimeOfDay(endedAt)}, about ${countOf(count, "snore")} · " +
            "${formatDuration(clipMs)} sample"
    else -> formatDuration(durationMs)
}

private const val MIN_MARK_DP = 3
private const val MIN_LEAD_IN_MS = 5_000L
