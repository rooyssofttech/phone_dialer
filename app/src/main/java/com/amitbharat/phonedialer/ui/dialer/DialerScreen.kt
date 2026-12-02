package com.amitbharat.phonedialer.ui.dialer

import android.content.Context
import android.media.MediaPlayer
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import com.amitbharat.phonedialer.ui.components.ContactActionButtons
import com.amitbharat.phonedialer.ui.components.simpleScrollbar
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amitbharat.phonedialer.model.CallLogItem
import com.amitbharat.phonedialer.model.CallType
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.model.SpeedDialItem
import com.amitbharat.phonedialer.search.T9SearchEngine
import com.amitbharat.phonedialer.ui.theme.AccentGreen
import com.amitbharat.phonedialer.ui.theme.AccentRed
import com.amitbharat.phonedialer.utils.ContactAvatar
import com.amitbharat.phonedialer.utils.PreferencesManager
import com.amitbharat.phonedialer.utils.SimHelper
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

private val dialerTimeFormat = java.lang.ThreadLocal.withInitial { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
private val dialerDateFormat = java.lang.ThreadLocal.withInitial { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }

data class DayConsolidatedLog(
    val dayKey: String,
    val primaryId: Long,
    val name: String?,
    val number: String,
    val photoUri: String?,
    val formattedTime: String,
    val latestTimestamp: Long,
    val callType: CallType,
    val count: Int,
    val totalDuration: Long,
    val hasRecording: Boolean,
    val recordingPath: String?,
    val isSavedContact: Boolean,
    val calls: List<CallLogItem>
)

private val DIALPAD_ROWS = listOf(
    listOf(Pair("1", 1), Pair("2", 2), Pair("3", 3)),
    listOf(Pair("4", 4), Pair("5", 5), Pair("6", 6)),
    listOf(Pair("7", 7), Pair("8", 8), Pair("9", 9)),
    listOf(Pair("*", 0), Pair("0", 0), Pair("#", 0))
)

private fun extractCleanDigitsAndPlus(raw: String): String {
    val len = raw.length
    val sb = StringBuilder(len)
    for (i in 0 until len) {
        val c = raw[i]
        if (c in '0'..'9' || c == '+') sb.append(c)
    }
    return sb.toString()
}

private fun extractOnlyDigits(raw: String): String {
    val len = raw.length
    val sb = StringBuilder(len)
    for (i in 0 until len) {
        val c = raw[i]
        if (c in '0'..'9') sb.append(c)
    }
    return sb.toString()
}

private fun extractDialableFromClipboard(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val len = raw.length
    val sb = StringBuilder(len)
    for (i in 0 until len) {
        val c = raw[i]
        if (c in '0'..'9' || c == '+' || c == '*' || c == '#') sb.append(c)
    }
    val res = sb.toString()
    val digitCount = res.count { it in '0'..'9' }
    return if (digitCount >= 2) res else null
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun DialerScreen(
    allContacts: List<Contact>,
    favorites: List<Contact>,
    callLogs: List<CallLogItem>,
    speedDials: List<SpeedDialItem>,
    onCallClick: (String, Int) -> Unit,
    onMessageClick: (String) -> Unit = {},
    onDeleteCallLog: (Long) -> Unit,
    onContactClick: (name: String, number: String, photoUri: String?) -> Unit,
    onSearchActive: (Boolean) -> Unit = {},
    onLoadMoreCallLogs: (() -> Unit)? = null,
    scrollToTopTrigger: Int = 0,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    prefillDialNumber: String? = null,
    prefillDialTrigger: Int = 0,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs = remember { PreferencesManager.getInstance(context) }
    val vibrator = remember { context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator }
    val isVibrationEnabled = remember { prefs.isVibrationEnabled() }

    val simCards = remember(context) { SimHelper.getSimCards(context) }
    val defaultSim = remember(simCards) { simCards.find { it.isDefault } }
    val hasDefaultSim = remember(defaultSim, simCards) { defaultSim != null || simCards.size <= 1 }

    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val editTextRef = remember { mutableStateOf<androidx.appcompat.widget.AppCompatEditText?>(null) }
    var numberFieldState by remember { mutableStateOf(TextFieldValue("")) }
    val enteredNumber = numberFieldState.text

    var isDialpadOpen by remember { mutableStateOf(false) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var callLogFilter by remember { mutableStateOf("ALL") }
    var showPasteMenu by remember { mutableStateOf(false) }
    var playingAudioPath by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger > 0) {
            isDialpadOpen = false
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(prefillDialTrigger) {
        if (prefillDialTrigger > 0 && !prefillDialNumber.isNullOrBlank()) {
            numberFieldState = TextFieldValue(
                text = prefillDialNumber,
                selection = TextRange(prefillDialNumber.length)
            )
            editTextRef.value?.let { et ->
                et.setText(prefillDialNumber)
                et.setSelection(prefillDialNumber.length)
            }
            isDialpadOpen = true
        }
    }

    fun copyCurrentNumber() {
        val et = editTextRef.value
        val current = et?.text?.toString() ?: numberFieldState.text
        if (current.isNotBlank()) {
            val sStart = et?.selectionStart ?: numberFieldState.selection.min
            val sEnd = et?.selectionEnd ?: numberFieldState.selection.max
            val toCopy = if (sStart != sEnd && sStart >= 0 && sEnd >= 0) {
                val start = minOf(sStart, sEnd).coerceIn(0, current.length)
                val end = maxOf(sStart, sEnd).coerceIn(0, current.length)
                current.substring(start, end)
            } else {
                current
            }
            val systemClipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            systemClipboard?.setPrimaryClip(android.content.ClipData.newPlainText("phone_number", toCopy))
            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(toCopy))
            Toast.makeText(context, "Copied: $toCopy", Toast.LENGTH_SHORT).show()
        }
    }

    fun pasteToDialer() {
        try {
            val systemClipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clipText = if (systemClipboard?.hasPrimaryClip() == true) {
                systemClipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            } else null
            val clip = if (!clipText.isNullOrBlank()) clipText else clipboardManager.getText()?.text?.trim()

            if (!clip.isNullOrBlank()) {
                val sb = StringBuilder()
                for (c in clip) {
                    if (c in '0'..'9' || c == '+' || c == '*' || c == '#') {
                        sb.append(c)
                    }
                }
                val dialable = sb.toString()
                if (dialable.isNotBlank()) {
                    val et = editTextRef.value
                    if (et != null) {
                        val sStart = et.selectionStart
                        val sEnd = et.selectionEnd
                        val text = et.text
                        if (text != null) {
                            val start = minOf(sStart, sEnd).coerceIn(0, text.length)
                            val end = maxOf(sStart, sEnd).coerceIn(0, text.length)
                            text.replace(start, end, dialable)
                            et.setSelection(start + dialable.length)
                        }
                    } else {
                        val current = numberFieldState.text
                        val sel = numberFieldState.selection
                        val start = sel.min.coerceIn(0, current.length)
                        val end = sel.max.coerceIn(0, current.length)
                        val updated = current.replaceRange(start, end, dialable)
                        val nextPos = start + dialable.length
                        numberFieldState = TextFieldValue(
                            text = updated,
                            selection = TextRange(nextPos)
                        )
                    }
                    isDialpadOpen = true
                    Toast.makeText(context, "Pasted: $dialable", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "No dialable number in clipboard", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Could not paste", Toast.LENGTH_SHORT).show()
        }
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    var keyboardEverOpened by remember { mutableStateOf(false) }

    LaunchedEffect(isSearchOpen) {
        onSearchActive(isSearchOpen)
        if (isSearchOpen) {
            keyboardEverOpened = false
            focusRequester.requestFocus()
        } else {
            keyboardEverOpened = false
        }
    }

    LaunchedEffect(imeBottom, isSearchOpen) {
        if (isSearchOpen) {
            if (imeBottom > 200) {
                keyboardEverOpened = true
            } else if (keyboardEverOpened && imeBottom == 0) {
                // When keyboard is hidden, automatically close search box (Req)
                isSearchOpen = false
                searchQuery = ""
                onSearchActive(false)
            }
        }
    }

    val hasMoreCallLogs by com.amitbharat.phonedialer.repository.CallLogRepository.hasMoreCallLogsFlow.collectAsState()
    val isLoadingMoreLogs by com.amitbharat.phonedialer.repository.CallLogRepository.isLoadingMoreFlow.collectAsState()

    // Non-cancelling scroll prefetch: loads older call records automatically when nearing bottom
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            Pair(total, lastVisible)
        }.collect { (total, lastVisible) ->
            if (total > 0 && lastVisible >= total - 5 && hasMoreCallLogs && !isLoadingMoreLogs && onLoadMoreCallLogs != null) {
                onLoadMoreCallLogs()
            }
        }
    }

    BackHandler(enabled = isDialpadOpen || isSearchOpen || enteredNumber.isNotEmpty()) {
        when {
            isDialpadOpen -> isDialpadOpen = false
            isSearchOpen -> {
                isSearchOpen = false
                searchQuery = ""
                onSearchActive(false)
            }
            enteredNumber.isNotEmpty() -> numberFieldState = TextFieldValue("")
        }
    }

    // Fast saved number lookup map
    val savedNumberMap = remember(allContacts) {
        val map = HashMap<String, Contact>()
        val count = allContacts.size
        for (i in 0 until count) {
            val c = allContacts[i]
            val nums = c.numbers
            val numCount = nums.size
            for (j in 0 until numCount) {
                val clean = extractCleanDigitsAndPlus(nums[j])
                if (clean.isNotBlank()) {
                    map[clean] = c
                    if (clean.length >= 10) map[clean.takeLast(10)] = c
                }
            }
        }
        map
    }

    // 1. Group call logs strictly BY DAY first, then BY CONTACT for date-specific counts
    val dayGroupedLogs = remember(callLogs, savedNumberMap) {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val todayMs = cal.timeInMillis
        val yesterdayMs = todayMs - 24 * 60 * 60 * 1000L

        val dateFormat = dialerDateFormat.get()!!
        val timeFormat = dialerTimeFormat.get()!!
        val dayBuckets = LinkedHashMap<String, MutableList<CallLogItem>>()

        for (item in callLogs) {
            val ts = item.timestamp
            val dayKey = when {
                ts >= todayMs -> "Today"
                ts >= yesterdayMs -> "Yesterday"
                else -> dateFormat.format(Date(ts))
            }
            dayBuckets.getOrPut(dayKey) { mutableListOf() }.add(item)
        }

        val result = LinkedHashMap<String, List<DayConsolidatedLog>>()

        dayBuckets.forEach { (dayKey, itemsInDay) ->
            // Group by contact identity + callType so all calls of same type to/from same contact consolidate into 1 entry
            val groupMap = LinkedHashMap<String, MutableList<CallLogItem>>()
            for (item in itemsInDay) {
                val cleanNum = extractCleanDigitsAndPlus(item.number)
                val digitsOnly = extractOnlyDigits(item.number)
                val last10 = if (digitsOnly.length >= 10) digitsOnly.takeLast(10) else digitsOnly

                // Canonical contact matching: Contact ID or last10 digits or cleaned number
                val matchedContact = savedNumberMap[cleanNum] ?: if (last10.isNotBlank()) savedNumberMap[last10] else null
                val contactIdentity = matchedContact?.id?.toString()
                    ?: if (last10.isNotBlank()) last10
                    else if (cleanNum.isNotBlank()) cleanNum
                    else (item.name?.trim()?.ifBlank { null } ?: item.number)

                val normalizedType = when (item.callType) {
                    CallType.REJECTED -> CallType.MISSED
                    else -> item.callType
                }
                val groupKey = "${contactIdentity}_${normalizedType.name}"
                groupMap.getOrPut(groupKey) { mutableListOf() }.add(item)
            }

            val consolidatedList = mutableListOf<DayConsolidatedLog>()
            groupMap.values.forEach { items ->
                val sortedItems = items.sortedByDescending { it.timestamp }
                val first = sortedItems.first()
                val cleanNum = extractCleanDigitsAndPlus(first.number)
                val digitsOnly = extractOnlyDigits(first.number)
                val last10 = if (digitsOnly.length >= 10) digitsOnly.takeLast(10) else digitsOnly
                val matchedContact = savedNumberMap[cleanNum] ?: if (last10.isNotBlank()) savedNumberMap[last10] else null
                val isSaved = matchedContact != null || sortedItems.any { it.isSavedContact }
                val recPath = sortedItems.firstOrNull { !it.recordingPath.isNullOrBlank() }?.recordingPath

                val bestName = matchedContact?.name
                    ?: sortedItems.firstOrNull { !it.name.isNullOrBlank() }?.name
                    ?: first.name

                consolidatedList.add(
                    DayConsolidatedLog(
                        dayKey = dayKey,
                        primaryId = first.id,
                        name = bestName,
                        number = first.number,
                        photoUri = matchedContact?.photoUri,
                        formattedTime = timeFormat.format(Date(first.timestamp)),
                        latestTimestamp = first.timestamp,
                        callType = first.callType,
                        count = sortedItems.size,
                        totalDuration = sortedItems.sumOf { it.duration },
                        hasRecording = recPath != null,
                        recordingPath = recPath,
                        isSavedContact = isSaved,
                        calls = sortedItems
                    )
                )
            }
            result[dayKey] = consolidatedList.sortedByDescending { it.latestTimestamp }
        }
        result
    }

    // T9 search matches
    val matchedContacts = remember(enteredNumber, allContacts) {
        if (enteredNumber.isEmpty()) emptyList()
        else T9SearchEngine.search(enteredNumber, allContacts)
    }

    var activeMediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            try {
                activeMediaPlayer?.stop()
                activeMediaPlayer?.release()
            } catch (e: Exception) {}
            activeMediaPlayer = null
        }
    }

    fun togglePlayAudio(path: String) {
        if (playingAudioPath == path) {
            try {
                activeMediaPlayer?.stop()
                activeMediaPlayer?.release()
            } catch (e: Exception) {}
            activeMediaPlayer = null
            playingAudioPath = null
            return
        }

        try {
            activeMediaPlayer?.release()
            activeMediaPlayer = null

            val file = File(path)
            if (file.exists() && file.length() > 0) {
                val mp = MediaPlayer().apply {
                    setDataSource(path)
                    prepare()
                    start()
                    setOnCompletionListener {
                        playingAudioPath = null
                        it.release()
                        activeMediaPlayer = null
                    }
                }
                activeMediaPlayer = mp
                playingAudioPath = path
                Toast.makeText(context, "Playing recorded call audio…", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Recording file empty or not found", Toast.LENGTH_SHORT).show()
                playingAudioPath = null
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Could not play recording: ${e.message}", Toast.LENGTH_SHORT).show()
            playingAudioPath = null
        }
    }

    Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize()) {

            // Horizontal Favorites Bar
            if (favorites.isNotEmpty() && searchQuery.isEmpty() && enteredNumber.isEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp)) {
                    Text(
                        text = "FAVORITES (${favorites.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(favorites, key = { it.id }, contentType = { "favorite_chip" }) { fav ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        val num = fav.numbers.firstOrNull() ?: ""
                                        if (num.isNotBlank()) onCallClick(num, -1)
                                    }
                                    .padding(4.dp)
                            ) {
                                ContactAvatar(name = fav.name, photoUri = fav.photoUri, size = 50.dp, fontSize = 19.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = fav.name.split(" ").firstOrNull() ?: fav.name,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.widthIn(max = 68.dp),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }

            // Main Body: All Call Logs or T9 Search Results
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                if (enteredNumber.isNotEmpty()) {
                    if (matchedContacts.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No contacts match '$enteredNumber'", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                Text(
                                    text = "SEARCH RESULTS (${matchedContacts.size})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                            items(matchedContacts, key = { it.id }) { contact ->
                                Card(
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onContactClick(contact.name, contact.numbers.firstOrNull() ?: enteredNumber, contact.photoUri)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        ContactAvatar(name = contact.name, photoUri = contact.photoUri, size = 40.dp, fontSize = 15.sp)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(contact.name, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                                            Text(contact.numbers.firstOrNull() ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        IconButton(
                                            onClick = { onCallClick(contact.numbers.firstOrNull() ?: enteredNumber, -1) },
                                            modifier = Modifier
                                                .size(40.dp)
                                                .background(AccentGreen.copy(alpha = 0.15f), CircleShape)
                                        ) {
                                            Icon(Icons.Default.Call, contentDescription = "Call", tint = AccentGreen, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val filteredLogs = remember(dayGroupedLogs, searchQuery, callLogFilter) {
                        val base = if (callLogFilter == "ALL") {
                            dayGroupedLogs
                        } else {
                            val map = LinkedHashMap<String, List<DayConsolidatedLog>>()
                            dayGroupedLogs.forEach { (dayKey, itemsInDay) ->
                                val matching = itemsInDay.filter { item ->
                                    when (callLogFilter) {
                                        "MISSED" -> item.callType == CallType.MISSED || item.callType == CallType.REJECTED || item.callType == CallType.BLOCKED
                                        "INCOMING" -> item.callType == CallType.INCOMING
                                        "OUTGOING" -> item.callType == CallType.OUTGOING
                                        else -> true
                                    }
                                }
                                if (matching.isNotEmpty()) {
                                    map[dayKey] = matching
                                }
                            }
                            map
                        }

                        if (searchQuery.isBlank()) {
                            base
                        } else {
                            val map = LinkedHashMap<String, List<DayConsolidatedLog>>()
                            base.forEach { (dayKey, itemsInDay) ->
                                val matching = itemsInDay.filter { item ->
                                    (item.name?.contains(searchQuery, ignoreCase = true) == true) ||
                                            item.number.contains(searchQuery)
                                }
                                if (matching.isNotEmpty()) {
                                    map[dayKey] = matching
                                }
                            }
                            map
                        }
                    }

                    Column(modifier = Modifier.fillMaxSize()) {
                        // Quick filter chips for Call History
                        if (searchQuery.isEmpty() && enteredNumber.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = callLogFilter == "ALL",
                                    onClick = { callLogFilter = "ALL" },
                                    label = { Text("All", fontSize = 12.sp) },
                                    shape = RoundedCornerShape(16.dp)
                                )
                                FilterChip(
                                    selected = callLogFilter == "MISSED",
                                    onClick = { callLogFilter = "MISSED" },
                                    label = { Text("Missed", fontSize = 12.sp) },
                                    shape = RoundedCornerShape(16.dp)
                                )
                                FilterChip(
                                    selected = callLogFilter == "INCOMING",
                                    onClick = { callLogFilter = "INCOMING" },
                                    label = { Text("Incoming", fontSize = 12.sp) },
                                    shape = RoundedCornerShape(16.dp)
                                )
                                FilterChip(
                                    selected = callLogFilter == "OUTGOING",
                                    onClick = { callLogFilter = "OUTGOING" },
                                    label = { Text("Outgoing", fontSize = 12.sp) },
                                    shape = RoundedCornerShape(16.dp)
                                )
                            }
                        }

                        if (filteredLogs.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Call, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), modifier = Modifier.size(54.dp))
                                    Spacer(Modifier.height(8.dp))
                                    Text("No call history", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        } else {
                        val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 2.dp).simpleScrollbar(listState),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 80.dp)
                        ) {
                            filteredLogs.forEach { (dayHeader, logsInDay) ->
                                item(key = "header_$dayHeader", contentType = "day_header") {
                                    Surface(
                                        color = MaterialTheme.colorScheme.background,
                                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp, start = 4.dp, end = 4.dp)
                                    ) {
                                        Text(
                                            text = dayHeader,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }

                                items(
                                    items = logsInDay,
                                    key = { it.primaryId.toString() + "_" + it.number + "_" + it.dayKey + "_" + it.callType.name },
                                    contentType = { "call_log_row" }
                                ) { group ->
                                    val (icon, tint) = when (group.callType) {
                                        CallType.INCOMING -> Pair(Icons.AutoMirrored.Filled.CallReceived, AccentGreen)
                                        CallType.OUTGOING -> Pair(Icons.AutoMirrored.Filled.CallMade, Color(0xFF3B82F6))
                                        CallType.MISSED -> Pair(Icons.AutoMirrored.Filled.CallMissed, AccentRed)
                                        CallType.REJECTED -> Pair(Icons.Default.CallEnd, AccentRed)
                                        CallType.BLOCKED -> Pair(Icons.Default.Block, Color.Gray)
                                    }

                                    val typeLabel = when (group.callType) {
                                        CallType.INCOMING -> "Received"
                                        CallType.OUTGOING -> "Dialed"
                                        CallType.MISSED -> "Missed"
                                        CallType.REJECTED -> "Rejected"
                                        CallType.BLOCKED -> "Blocked"
                                    }

                                    val formattedTime = group.formattedTime

                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp)
                                            .clickable {
                                                onContactClick(group.name ?: group.number, group.number, group.photoUri)
                                            },
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        shape = RoundedCornerShape(16.dp),
                                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                        border = if (isDarkTheme) BorderStroke(1.dp, Color(0xFF282D37).copy(alpha = 0.7f))
                                        else BorderStroke(0.75.dp, Color(0xFFE5E7EB))
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            ContactAvatar(
                                                name = group.name ?: group.number,
                                                photoUri = group.photoUri,
                                                size = 42.dp,
                                                fontSize = 16.sp
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        text = group.name ?: group.number,
                                                        fontWeight = FontWeight.Medium,
                                                        fontSize = 14.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        color = if (group.callType == CallType.MISSED || group.callType == CallType.REJECTED) AccentRed else MaterialTheme.colorScheme.onSurface
                                                    )
                                                    if (group.count > 1) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Surface(
                                                            shape = RoundedCornerShape(10.dp),
                                                            color = MaterialTheme.colorScheme.surfaceVariant
                                                        ) {
                                                            Text(
                                                                text = "(${group.count})",
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                                color = if (group.callType == CallType.MISSED || group.callType == CallType.REJECTED) AccentRed else MaterialTheme.colorScheme.primary
                                                            )
                                                        }
                                                    }

                                                    if (!group.isSavedContact) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = Color(0xFFF59E0B).copy(alpha = 0.2f)
                                                        ) {
                                                            Text(
                                                                text = "Unsaved",
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Medium,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                                color = Color(0xFFF59E0B)
                                                            )
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(2.dp))
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(
                                                        text = "$typeLabel • $formattedTime",
                                                        fontSize = 11.5.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        color = tint
                                                    )
                                                }
                                            }

                                            // Action buttons: WhatsApp -> Message -> Call + Unsaved Red Bar Indicator
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                ContactActionButtons(
                                                    number = group.number,
                                                    onMessageClick = { onMessageClick(group.number) },
                                                    onCallClick = { onCallClick(group.number, -1) }
                                                )
                                                if (!group.isSavedContact) {
                                                    Spacer(Modifier.width(6.dp))
                                                    Box(
                                                        modifier = Modifier
                                                            .width(4.dp)
                                                            .height(28.dp)
                                                            .clip(RoundedCornerShape(2.dp))
                                                            .background(AccentRed)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                        if (onLoadMoreCallLogs != null && callLogs.isNotEmpty() && hasMoreCallLogs) {
                            item(key = "btn_load_more_call_logs") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                        .clickable(enabled = !isLoadingMoreLogs) { onLoadMoreCallLogs() },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isLoadingMoreLogs) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "Loading older calls…",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        } else {
                                            Icon(
                                                Icons.Default.History,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "Load Older Calls",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

        val handleKeyPress: (String) -> Unit = { digit ->
            val et = editTextRef.value
            if (et != null) {
                val sStart = et.selectionStart
                val sEnd = et.selectionEnd
                val text = et.text
                if (text != null) {
                    val start = minOf(sStart, sEnd).coerceIn(0, text.length)
                    val end = maxOf(sStart, sEnd).coerceIn(0, text.length)
                    text.replace(start, end, digit)
                    et.setSelection(start + digit.length)
                }
            } else {
                val current = numberFieldState.text
                val sel = numberFieldState.selection
                val start = sel.min.coerceIn(0, current.length)
                val end = sel.max.coerceIn(0, current.length)
                val updated = current.replaceRange(start, end, digit)
                val nextPos = start + digit.length
                numberFieldState = TextFieldValue(
                    text = updated,
                    selection = TextRange(nextPos)
                )
            }
        }

        val handleBackspace: () -> Unit = {
            val et = editTextRef.value
            if (et != null) {
                val sStart = et.selectionStart
                val sEnd = et.selectionEnd
                val text = et.text
                if (text != null && text.isNotEmpty()) {
                    val start = minOf(sStart, sEnd)
                    val end = maxOf(sStart, sEnd)
                    if (start != end && start >= 0 && end <= text.length) {
                        // User selected text (whether all or part)! Delete entire selection in one click!
                        text.delete(start, end)
                    } else if (start > 0) {
                        // No selection: delete character-by-character
                        text.delete(start - 1, start)
                    } else {
                        text.delete(text.length - 1, text.length)
                    }
                }
            } else {
                val current = numberFieldState.text
                if (current.isNotEmpty()) {
                    val sel = numberFieldState.selection
                    if (!sel.collapsed) {
                        val start = sel.min
                        val end = sel.max
                        val updated = current.removeRange(start, end)
                        numberFieldState = TextFieldValue(
                            text = updated,
                            selection = TextRange(start.coerceIn(0, updated.length))
                        )
                    } else {
                        val cursor = sel.start
                        if (cursor > 0) {
                            val updated = current.removeRange(cursor - 1, cursor)
                            numberFieldState = TextFieldValue(
                                text = updated,
                                selection = TextRange(cursor - 1)
                            )
                        } else if (current.isNotEmpty()) {
                            val updated = current.dropLast(1)
                            numberFieldState = TextFieldValue(
                                text = updated,
                                selection = TextRange(updated.length)
                            )
                        }
                    }
                }
            }
        }

        val handleClearAll: () -> Unit = {
            editTextRef.value?.text?.clear()
            numberFieldState = TextFieldValue("")
        }

        val handleLongPressDigit: (Int) -> Unit = { speedIndex ->
            if (speedIndex == 0) {
                val et = editTextRef.value
                if (et != null) {
                    val sStart = et.selectionStart
                    val sEnd = et.selectionEnd
                    val text = et.text
                    if (text != null) {
                        val start = minOf(sStart, sEnd).coerceIn(0, text.length)
                        val end = maxOf(sStart, sEnd).coerceIn(0, text.length)
                        text.replace(start, end, "+")
                        et.setSelection(start + 1)
                    }
                } else {
                    val current = numberFieldState.text
                    val sel = numberFieldState.selection
                    val start = sel.min.coerceIn(0, current.length)
                    val end = sel.max.coerceIn(0, current.length)
                    val updated = current.replaceRange(start, end, "+")
                    numberFieldState = TextFieldValue(
                        text = updated,
                        selection = TextRange(start + 1)
                    )
                }
            } else {
                val sp = speedDials.find { it.digit == speedIndex }
                if (sp != null) {
                    onCallClick(sp.number, -1)
                }
            }
        }

        // Dual Floating Action Buttons: Search FAB + Keypad FAB
        if (!isDialpadOpen && !isSearchOpen) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FloatingActionButton(
                    onClick = {
                        isSearchOpen = true
                        onSearchActive(true)
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.primary,
                    shape = CircleShape,
                    modifier = Modifier.size(52.dp).shadow(6.dp, CircleShape)
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search", modifier = Modifier.size(24.dp))
                }

                FloatingActionButton(
                    onClick = { isDialpadOpen = true },
                    containerColor = AccentGreen,
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.size(64.dp).shadow(12.dp, CircleShape)
                ) {
                    Icon(Icons.Default.Dialpad, contentDescription = "Open Dialpad", modifier = Modifier.size(30.dp))
                }
            }
        }

        // Bottom-Anchored Search Bar directly above the keyboard when isSearchOpen is true (Zero gap with keyboard)
        if (isSearchOpen) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 16.dp,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            androidx.compose.foundation.text.BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Search
                                ),
                                decorationBox = { innerTextField ->
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "Search call history or contacts…",
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                        )
                                    }
                                    innerTextField()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(focusRequester)
                                    .padding(vertical = 4.dp)
                            )
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            isSearchOpen = false
                            searchQuery = ""
                            onSearchActive(false)
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Search",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Keypad Sheet with smooth Apple-like spring transition
        AnimatedVisibility(
            visible = isDialpadOpen,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = androidx.compose.animation.core.spring(
                    dampingRatio = 0.86f,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                )
            ) + fadeIn(animationSpec = androidx.compose.animation.core.tween(150)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = androidx.compose.animation.core.tween(180)
            ) + fadeOut(animationSpec = androidx.compose.animation.core.tween(120)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Card(
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DIALPAD",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        IconButton(onClick = { isDialpadOpen = false }) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Close Keypad", modifier = Modifier.size(30.dp))
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (enteredNumber.isNotEmpty()) {
                            Spacer(Modifier.size(36.dp))
                        }

                        val onSurface = MaterialTheme.colorScheme.onSurface
                        val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
                        val primaryColor = MaterialTheme.colorScheme.primary
                        val textColorArgb = remember(onSurface) { onSurface.toArgb() }
                        val hintColorArgb = remember(onSurfaceVariant) { onSurfaceVariant.copy(alpha = 0.45f).toArgb() }
                        val primaryColorArgb = remember(primaryColor) { primaryColor.toArgb() }

                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            AndroidView(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                factory = { ctx ->
                                    androidx.appcompat.widget.AppCompatEditText(ctx).apply {
                                        showSoftInputOnFocus = false
                                        isFocusable = true
                                        isFocusableInTouchMode = true
                                        setTextIsSelectable(true)
                                        gravity = android.view.Gravity.CENTER
                                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                        setTextColor(textColorArgb)
                                        setHintTextColor(hintColorArgb)
                                        highlightColor = primaryColorArgb and 0x00FFFFFF or 0x44000000
                                        hint = "Dial a number"
                                        textSize = 28f
                                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                                        maxLines = 1
                                        isSingleLine = true

                                        // Suppress system insertion action mode so "Paste" is never shown below the input box on tap
                                        customInsertionActionModeCallback = object : android.view.ActionMode.Callback {
                                            override fun onCreateActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?): Boolean = false
                                            override fun onPrepareActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?): Boolean = false
                                            override fun onActionItemClicked(mode: android.view.ActionMode?, item: android.view.MenuItem?): Boolean = false
                                            override fun onDestroyActionMode(mode: android.view.ActionMode?) {}
                                        }

                                        // Long press in input box shows the Paste menu
                                        setOnLongClickListener {
                                            showPasteMenu = true
                                            true
                                        }

                                        addTextChangedListener(object : android.text.TextWatcher {
                                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                                                val newText = s?.toString() ?: ""
                                                if (numberFieldState.text != newText) {
                                                    val sStart = selectionStart
                                                    val sEnd = selectionEnd
                                                    numberFieldState = TextFieldValue(
                                                        text = newText,
                                                        selection = TextRange(
                                                            sStart.coerceIn(0, newText.length),
                                                            sEnd.coerceIn(0, newText.length)
                                                        )
                                                    )
                                                }
                                            }
                                            override fun afterTextChanged(s: android.text.Editable?) {}
                                        })
                                        editTextRef.value = this
                                    }
                                },
                                update = { et ->
                                    if (et.text?.toString() != numberFieldState.text) {
                                        val sStart = et.selectionStart
                                        val sEnd = et.selectionEnd
                                        et.setText(numberFieldState.text)
                                        val len = numberFieldState.text.length
                                        et.setSelection(sStart.coerceIn(0, len), sEnd.coerceIn(0, len))
                                    }
                                    val len = et.text?.length ?: 0
                                    et.textSize = if (len > 14) 20f else if (len > 10) 24f else 28f
                                    et.setTextColor(textColorArgb)
                                    et.setHintTextColor(hintColorArgb)
                                }
                            )

                            // Clean floating menu shown ONLY on long press in the input box
                            DropdownMenu(
                                expanded = showPasteMenu,
                                onDismissRequest = { showPasteMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(8.dp))
                                            Text("Paste", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }
                                    },
                                    onClick = {
                                        showPasteMenu = false
                                        pasteToDialer()
                                    }
                                )
                                if (enteredNumber.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("Select All", fontSize = 14.sp)
                                            }
                                        },
                                        onClick = {
                                            showPasteMenu = false
                                            editTextRef.value?.selectAll()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("Copy", fontSize = 14.sp)
                                            }
                                        },
                                        onClick = {
                                            showPasteMenu = false
                                            copyCurrentNumber()
                                        }
                                    )
                                }
                            }
                        }

                        if (enteredNumber.isNotEmpty()) {
                            IconButton(
                                onClick = { copyCurrentNumber() },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .combinedClickable(
                                        onClick = { handleBackspace() },
                                        onLongClick = { handleClearAll() }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Backspace,
                                    contentDescription = "Backspace",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else {
                            Spacer(Modifier.width(38.dp))
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        DIALPAD_ROWS.forEach { row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                row.forEach { (digit, speedIndex) ->
                                    DialKeyModern(
                                        digit = digit,
                                        isVibrationEnabled = isVibrationEnabled,
                                        modifier = Modifier.weight(1f),
                                        onClick = { handleKeyPress(digit) },
                                        onLongClick = { if (speedIndex > 0 || digit == "0") handleLongPressDigit(speedIndex) }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    if (!hasDefaultSim && simCards.size >= 2) {
                        // If default call is not set: 2 call buttons for SIM 1 and SIM 2
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val sim1 = simCards[0]
                            val sim1Text = if (sim1.number.isNotBlank()) "${sim1.carrierName} — ${sim1.number}" else sim1.carrierName

                            Button(
                                onClick = {
                                    if (enteredNumber.isNotBlank()) {
                                        onCallClick(enteredNumber, 0)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                                shape = RoundedCornerShape(22.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .shadow(6.dp, RoundedCornerShape(22.dp))
                            ) {
                                Icon(Icons.Default.Call, contentDescription = "Call SIM 1", tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = sim1Text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            val sim2 = simCards[1]
                            val sim2Text = if (sim2.number.isNotBlank()) "${sim2.carrierName} — ${sim2.number}" else sim2.carrierName

                            Button(
                                onClick = {
                                    if (enteredNumber.isNotBlank()) {
                                        onCallClick(enteredNumber, 1)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                                shape = RoundedCornerShape(22.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .shadow(6.dp, RoundedCornerShape(22.dp))
                            ) {
                                Icon(Icons.Default.Call, contentDescription = "Call SIM 2", tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = sim2Text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        // If default call is set: call button in small size with sim slot number and contact number inside that
                        val activeSim = defaultSim ?: simCards.firstOrNull()
                        val slotNum = (activeSim?.slotIndex ?: 0) + 1
                        val activeNum = activeSim?.number?.takeIf { it.isNotBlank() } ?: ""
                        val defaultButtonText = buildString {
                            append("SIM $slotNum")
                            if (activeSim?.carrierName?.isNotBlank() == true) {
                                append(" — ${activeSim.carrierName}")
                            }
                            if (activeNum.isNotBlank()) {
                                append(" $activeNum")
                            }
                        }

                        Button(
                            onClick = {
                                if (enteredNumber.isNotBlank()) {
                                    onCallClick(enteredNumber, activeSim?.slotIndex ?: 0)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier
                                .fillMaxWidth(0.75f)
                                .height(48.dp)
                                .shadow(6.dp, RoundedCornerShape(24.dp))
                        ) {
                            Icon(Icons.Default.Call, contentDescription = "Call", tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = defaultButtonText,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun dialpadSubLabel(digit: String): String = when (digit) {
    "2" -> "ABC"
    "3" -> "DEF"
    "4" -> "GHI"
    "5" -> "JKL"
    "6" -> "MNO"
    "7" -> "PQRS"
    "8" -> "TUV"
    "9" -> "WXYZ"
    "0" -> "+"
    else -> ""
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DialKeyModern(
    digit: String,
    isVibrationEnabled: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = androidx.compose.ui.platform.LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isPressed) 0.93f else 1f,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.7f,
            stiffness = androidx.compose.animation.core.Spring.StiffnessHigh
        ),
        label = "dialKeyScale"
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val boxBg = if (isDark) Color(0xFF222631) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val boxBorder = if (isDark) BorderStroke(1.dp, Color(0xFF313745)) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    val subLabel = dialpadSubLabel(digit)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = boxBg,
        border = boxBorder,
        modifier = modifier
            .height(58.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = {
                    if (isVibrationEnabled) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    onClick()
                },
                onLongClick = {
                    if (isVibrationEnabled) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                    onLongClick()
                }
            )
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            Text(
                text = digit,
                fontSize = 23.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 24.sp
            )
            if (subLabel.isNotEmpty()) {
                Text(
                    text = subLabel,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    lineHeight = 10.sp
                )
            }
        }
    }
}

