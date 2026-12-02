package com.amitbharat.phonedialer.ui.contacts

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amitbharat.phonedialer.model.CallLogItem
import com.amitbharat.phonedialer.model.CallType
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.ui.theme.AccentGreen
import com.amitbharat.phonedialer.ui.theme.AccentRed
import com.amitbharat.phonedialer.utils.ContactAvatar
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

private val detailsDateFormat = java.lang.ThreadLocal.withInitial {
    SimpleDateFormat("EEEE, dd MMM yyyy • hh:mm:ss a", Locale.getDefault())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactDetailsScreen(
    name: String,
    number: String,
    photoUri: String? = null,
    contact: Contact? = null,
    callLogs: List<CallLogItem>,
    onBack: () -> Unit,
    onCallClick: (String) -> Unit,
    onMessageClick: (String) -> Unit,
    onToggleFavorite: ((Contact) -> Unit)? = null,
    onEditContact: ((Contact) -> Unit)? = null
) {
    val context = LocalContext.current
    BackHandler { onBack() }

    val callLogRepo = remember(context) { com.amitbharat.phonedialer.repository.CallLogRepository(context) }

    // Instant seed from in-memory callLogs (capped at 15) while device page 1 loads asynchronously
    val initialSeed = remember(number, callLogs) {
        val cleanNum = number.replace("[^0-9+]".toRegex(), "")
        val l10 = cleanNum.filter { it in '0'..'9' }.takeLast(10)
        callLogs.asSequence()
            .filter {
                val c = it.number.replace("[^0-9+]".toRegex(), "")
                c == cleanNum || (l10.length >= 7 && c.endsWith(l10)) ||
                    (it.name != null && it.name.equals(name, ignoreCase = true))
            }
            .sortedByDescending { it.timestamp }
            .take(15)
            .toList()
    }

    var fetchedLogs by remember(number) { mutableStateOf(initialSeed) }
    var hasMoreFromDevice by remember(number) { mutableStateOf(true) }
    var isLoadingMore by remember(number) { mutableStateOf(false) }
    var initialLoaded by remember(number) { mutableStateOf(false) }
    var currentOffset by remember(number) { mutableIntStateOf(0) }
    val coroutineScope = rememberCoroutineScope()

    suspend fun loadNextNumberPage() {
        if (!hasMoreFromDevice || isLoadingMore) return
        isLoadingMore = true
        try {
            val page = callLogRepo.fetchCallLogsForNumber(number, limit = 15, offset = currentOffset)
            if (page.items.isNotEmpty()) {
                fetchedLogs = (fetchedLogs + page.items).distinctBy { "${it.id}_${it.timestamp}_${it.callType}" }
            }
            currentOffset += page.rawRowsConsumed
            hasMoreFromDevice = page.hasMore && page.rawRowsConsumed > 0
        } finally {
            isLoadingMore = false
        }
    }

    LaunchedEffect(number) {
        isLoadingMore = true
        try {
            val page1 = callLogRepo.fetchCallLogsForNumber(number, limit = 15, offset = 0)
            if (page1.items.isNotEmpty() || !page1.hasMore) {
                fetchedLogs = page1.items
            }
            currentOffset = page1.rawRowsConsumed
            hasMoreFromDevice = page1.hasMore && page1.rawRowsConsumed > 0
            initialLoaded = true
        } finally {
            isLoadingMore = false
        }
    }

    val filteredLogs = remember(fetchedLogs) {
        fetchedLogs.distinctBy { item ->
            "${item.id}_${item.timestamp}_${item.callType}"
        }.sortedByDescending { it.timestamp }
    }

    var selectedFilter by remember { mutableStateOf<CallType?>(null) } // null = All

    val missedCount = remember(filteredLogs) {
        filteredLogs.count { it.callType == CallType.MISSED || it.callType == CallType.REJECTED }
    }
    val outgoingCount = remember(filteredLogs) {
        filteredLogs.count { it.callType == CallType.OUTGOING }
    }
    val incomingCount = remember(filteredLogs) {
        filteredLogs.count { it.callType == CallType.INCOMING }
    }

    val displayedLogs = remember(filteredLogs, selectedFilter) {
        when (selectedFilter) {
            null -> filteredLogs
            CallType.MISSED -> filteredLogs.filter { it.callType == CallType.MISSED || it.callType == CallType.REJECTED }
            CallType.OUTGOING -> filteredLogs.filter { it.callType == CallType.OUTGOING }
            CallType.INCOMING -> filteredLogs.filter { it.callType == CallType.INCOMING }
            else -> filteredLogs.filter { it.callType == selectedFilter }
        }
    }

    val pagedLogs = displayedLogs

    val listState = rememberLazyListState()
    // Non-cancelling scroll pagination: triggers smoothly as user scrolls near bottom
    LaunchedEffect(listState, number, initialLoaded) {
        if (!initialLoaded) return@LaunchedEffect
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val total = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            Pair(total, lastVisible)
        }.collect { (total, lastVisible) ->
            if (total > 0 && lastVisible >= total - 3 && hasMoreFromDevice && !isLoadingMore) {
                loadNextNumberPage()
            }
        }
    }

    val totalDuration = remember(filteredLogs) { filteredLogs.sumOf { it.duration } }
    val totalMins = totalDuration / 60
    val totalSecs = totalDuration % 60
    val durationText = if (totalMins > 0) "${totalMins}m ${totalSecs}s" else "${totalSecs}s"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Contact Details", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (onToggleFavorite != null) {
                        val isFav = contact?.isFavorite ?: false
                        IconButton(onClick = {
                            val c = contact ?: Contact(name = name, numbers = listOf(number), photoUri = photoUri, isFavorite = false)
                            onToggleFavorite(c)
                        }) {
                            Icon(
                                if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = "Favorite",
                                tint = if (isFav) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (onEditContact != null) {
                        IconButton(onClick = {
                            val contactToEdit = contact ?: Contact(
                                id = 0L,
                                name = if (name != number) name else "",
                                numbers = listOf(number),
                                photoUri = photoUri
                            )
                            onEditContact(contactToEdit)
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Contact")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 100.dp)
        ) {
            // Header Hero Section
            item {
                val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (isDark) 0.dp else 2.dp),
                    border = if (isDark) BorderStroke(1.dp, Color(0xFF282D37).copy(alpha = 0.7f)) else null,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ContactAvatar(name = name, photoUri = photoUri, size = 72.dp, fontSize = 26.sp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = name,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = number,
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(Modifier.height(18.dp))

                        // Quick Action Buttons Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            // Call Action
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = { onCallClick(number) },
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(AccentGreen, CircleShape)
                                ) {
                                    Icon(Icons.Default.Call, contentDescription = "Call", tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("Call", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            // SMS Action
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = { onMessageClick(number) },
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                ) {
                                    Icon(Icons.Default.Message, contentDescription = "SMS", tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("Message", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            // WhatsApp Action
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = {
                                        val clean = number.replace("[^0-9+]".toRegex(), "")
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$clean"))
                                        context.startActivity(intent)
                                    },
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(Color(0xFF25D366), CircleShape)
                                ) {
                                    Icon(
                                        painter = painterResource(id = com.amitbharat.phonedialer.R.drawable.ic_whatsapp),
                                        contentDescription = "WhatsApp",
                                        tint = Color.White,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("WhatsApp", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            // Copy Action
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = {
                                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cb.setPrimaryClip(ClipData.newPlainText("Phone Number", number))
                                        Toast.makeText(context, "Number copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("Copy", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        FilledTonalButton(
                            onClick = {
                                val contactToEdit = contact ?: Contact(
                                    id = 0L,
                                    name = if (name != number) name else "",
                                    numbers = listOf(number),
                                    photoUri = photoUri
                                )
                                onEditContact?.invoke(contactToEdit)
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Icon(
                                if (contact != null) Icons.Default.Edit else Icons.Default.PersonAdd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (contact != null) "Edit Contact Details" else "Save as New Contact",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }

            // Summary Stats Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Total Calls", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${filteredLogs.size}", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        Column {
                            Text("Total Duration", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(durationText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        Column {
                            Text("Missed Calls", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${filteredLogs.count { it.callType == CallType.MISSED || it.callType == CallType.REJECTED }}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AccentRed)
                        }
                    }
                }
            }

            // Timeline Header & Filters
            item {
                Column(modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)) {
                    Text(
                        text = "CALL HISTORY (${displayedLogs.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                    )

                    // Filter Chips Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedFilter == null,
                            onClick = { selectedFilter = null },
                            label = { Text("All (${filteredLogs.size})", fontSize = 12.sp) }
                        )
                        if (missedCount > 0) {
                            FilterChip(
                                selected = selectedFilter == CallType.MISSED,
                                onClick = { selectedFilter = CallType.MISSED },
                                label = { Text("Missed ($missedCount)", fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AccentRed.copy(alpha = 0.2f),
                                    selectedLabelColor = AccentRed
                                )
                            )
                        }
                        if (outgoingCount > 0) {
                            FilterChip(
                                selected = selectedFilter == CallType.OUTGOING,
                                onClick = { selectedFilter = CallType.OUTGOING },
                                label = { Text("Dialed ($outgoingCount)", fontSize = 12.sp) }
                            )
                        }
                        if (incomingCount > 0) {
                            FilterChip(
                                selected = selectedFilter == CallType.INCOMING,
                                onClick = { selectedFilter = CallType.INCOMING },
                                label = { Text("Received ($incomingCount)", fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }

            if (displayedLogs.isEmpty() && !isLoadingMore) {
                item(contentType = "empty_state") {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("No call history recorded for this filter", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                    }
                }
            } else {
                items(
                    items = pagedLogs,
                    key = { "${it.id}_${it.timestamp}_${it.callType}" },
                    contentType = { "detail_call_row" }
                ) { log ->
                    val (icon, tint, label) = when (log.callType) {
                        CallType.INCOMING -> Triple(Icons.AutoMirrored.Filled.CallReceived, AccentGreen, "Incoming Call")
                        CallType.OUTGOING -> Triple(Icons.AutoMirrored.Filled.CallMade, Color(0xFF3B82F6), "Outgoing Call")
                        CallType.MISSED -> Triple(Icons.AutoMirrored.Filled.CallMissed, AccentRed, "Missed Call")
                        CallType.REJECTED -> Triple(Icons.Default.CallEnd, AccentRed, "Rejected Call")
                        CallType.BLOCKED -> Triple(Icons.Default.Block, Color.Gray, "Blocked Call")
                    }

                    val formattedDateTime = remember(log.timestamp) {
                        detailsDateFormat.get()!!.format(Date(log.timestamp))
                    }

                    val logDurationText = remember(log.duration) {
                        if (log.duration <= 0) "No answer"
                        else {
                            val m = log.duration / 60
                            val s = log.duration % 60
                            if (m > 0) "${m}m ${s}s" else "${s}s"
                        }
                    }

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(tint.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(label, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(2.dp))
                                Text(formattedDateTime, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                logDurationText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (log.duration > 0) MaterialTheme.colorScheme.onSurface else AccentRed
                            )
                        }
                    }
                }

                // Loading / Scroll for more indicator (also clickable as fallback)
                if (isLoadingMore || hasMoreFromDevice) {
                    item(key = "detail_load_more", contentType = "load_more_footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isLoadingMore) {
                                    coroutineScope.launch { loadNextNumberPage() }
                                }
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isLoadingMore) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Loading older calls…",
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                Text(
                                    text = "Scroll down to load older calls (${pagedLogs.size} loaded)",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
