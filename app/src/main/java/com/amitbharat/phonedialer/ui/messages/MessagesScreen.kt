package com.amitbharat.phonedialer.ui.messages

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony
import android.telephony.SmsManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import com.amitbharat.phonedialer.ui.components.simpleScrollbar
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.ui.theme.AccentGreen
import com.amitbharat.phonedialer.utils.ContactAvatar
import com.amitbharat.phonedialer.utils.PreferencesManager
import androidx.compose.ui.text.style.TextAlign
import java.text.SimpleDateFormat
import java.util.*

private val smsTimeFormat = java.lang.ThreadLocal.withInitial { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
private val smsDateFormat = java.lang.ThreadLocal.withInitial { SimpleDateFormat("dd MMM", Locale.getDefault()) }

data class MessageThread(
    val normalizedNumber: String,
    val displayAddress: String,
    val contactName: String?,
    val latestBody: String,
    val latestTimestamp: Long,
    val unreadCount: Int,
    val threadIds: List<Long>,
    val isOutgoing: Boolean = false,
    val isDelivered: Boolean = false
)

data class SmsMessageItem(
    val id: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val isOutgoing: Boolean,
    val isRead: Boolean = true,
    val status: Int = -1,
    val isDelivered: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MessagesScreen(
    contacts: List<Contact>,
    onCallClick: (String) -> Unit,
    onOpenThread: ((MessageThread) -> Unit)? = null,
    onSearchActive: (Boolean) -> Unit = {},
    scrollToTopTrigger: Int = 0,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger > 0) {
            listState.animateScrollToItem(0)
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchOpen by remember { mutableStateOf(false) }
    var selectedThread by remember { mutableStateOf<MessageThread?>(null) }
    var showNewComposer by remember { mutableStateOf(false) }
    var threadToDelete by remember { mutableStateOf<MessageThread?>(null) }
    val focusRequester = remember { FocusRequester() }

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

    BackHandler(enabled = showNewComposer || selectedThread != null || isSearchOpen) {
        when {
            showNewComposer -> showNewComposer = false
            selectedThread != null -> selectedThread = null
            isSearchOpen -> {
                isSearchOpen = false
                searchQuery = ""
                onSearchActive(false)
            }
        }
    }

    fun normalizeNumber(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (i in 0 until raw.length) {
            val c = raw[i]
            if (c in '0'..'9') sb.append(c)
        }
        val digits = sb.toString()
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    var syncTrigger by remember { mutableStateOf(0) }
    val msgCoroutineScope = rememberCoroutineScope()

    val smsRepo = remember { com.amitbharat.phonedialer.repository.SmsRepository.getInstance(context) }
    val threads by smsRepo.threads.collectAsState()

    val contactNameMap = remember(contacts) {
        val map = HashMap<String, String>(contacts.size * 2)
        for (c in contacts) {
            if (c.name.isNotBlank()) {
                for (num in c.numbers) {
                    val norm = smsRepo.normalizeNumber(num)
                    if (norm.isNotBlank() && !map.containsKey(norm)) {
                        map[norm] = c.name
                    }
                }
            }
        }
        map
    }

    LaunchedEffect(contacts, syncTrigger) {
        smsRepo.loadThreads(contacts, forceRefresh = syncTrigger > 0)
    }

    val filteredThreads = remember(searchQuery, threads) {
        if (searchQuery.isBlank()) threads
        else threads.filter {
            (it.contactName?.contains(searchQuery, ignoreCase = true) == true) ||
                    it.displayAddress.contains(searchQuery) ||
                    it.latestBody.contains(searchQuery, ignoreCase = true)
        }
    }

    val prefs = remember { PreferencesManager.getInstance(context) }
    var archivedThreadKeys by remember { mutableStateOf(prefs.getArchivedMessageThreadKeys()) }
    var selectedTab by remember { mutableIntStateOf(0) } // 0: All Messages, 1: Archived

    val unarchivedThreads = remember(filteredThreads, archivedThreadKeys) {
        filteredThreads.filter { !archivedThreadKeys.contains(it.normalizedNumber) && !archivedThreadKeys.contains(it.displayAddress) }
    }
    val archivedThreads = remember(filteredThreads, archivedThreadKeys) {
        filteredThreads.filter { archivedThreadKeys.contains(it.normalizedNumber) || archivedThreadKeys.contains(it.displayAddress) }
    }
    val activeThreads = if (selectedTab == 0) unarchivedThreads else archivedThreads

    if (showNewComposer) {
        NewMessageComposerScreen(
            contacts = contacts,
            onBack = { showNewComposer = false },
            onSend = { targetNum, text ->
                showNewComposer = false
                val norm = normalizeNumber(targetNum)
                val existing = threads.find { it.normalizedNumber == norm }
                val targetThread = existing ?: run {
                    val matchingContact = contacts.find { c -> c.numbers.any { n -> normalizeNumber(n) == norm } }
                    MessageThread(
                        normalizedNumber = norm,
                        displayAddress = targetNum,
                        contactName = matchingContact?.name,
                        latestBody = text,
                        latestTimestamp = System.currentTimeMillis(),
                        unreadCount = 0,
                        threadIds = emptyList()
                    )
                }
                if (onOpenThread != null) {
                    onOpenThread(targetThread)
                } else {
                    selectedThread = targetThread
                }
            }
        )
    } else if (selectedThread != null) {
        ChatThreadScreen(
            thread = selectedThread!!,
            contacts = contacts,
            onBack = {
                selectedThread = null
                archivedThreadKeys = prefs.getArchivedMessageThreadKeys()
            },
            onCallClick = { onCallClick(selectedThread!!.displayAddress) }
        )
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            ) {

                // Standard Header (When search is inactive)
                if (!isSearchOpen) {
                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = MaterialTheme.colorScheme.background,
                        divider = {}
                    ) {
                        Tab(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            text = {
                                Text(
                                    "Messages (${unarchivedThreads.size})",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        )
                        Tab(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Archive,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = if (selectedTab == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Archived (${archivedThreads.size})",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = if (selectedTab == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }

                if (activeThreads.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                            Icon(
                                if (selectedTab == 1) Icons.Default.Archive else Icons.Default.Message,
                                contentDescription = null,
                                modifier = Modifier.size(54.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (selectedTab == 1) "No archived messages" else "No messages found",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (selectedTab == 1) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Archive important conversations using the archive button on any message to keep them saved here.",
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp).simpleScrollbar(listState),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 80.dp)
                    ) {
                        items(activeThreads, key = { it.normalizedNumber }, contentType = { "thread_row" }) { thread ->
                            val formattedTime = remember(thread.latestTimestamp) {
                                val diff = System.currentTimeMillis() - thread.latestTimestamp
                                if (diff < 24 * 60 * 60 * 1000) {
                                    smsTimeFormat.get()!!.format(Date(thread.latestTimestamp))
                                } else {
                                    smsDateFormat.get()!!.format(Date(thread.latestTimestamp))
                                }
                            }

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clickable {
                                        msgCoroutineScope.launch(Dispatchers.IO) {
                                            smsRepo.markThreadAsRead(thread.displayAddress)
                                        }
                                        if (onOpenThread != null) {
                                            onOpenThread(thread)
                                        } else {
                                            selectedThread = thread
                                        }
                                    },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                val resolvedName = thread.contactName ?: contactNameMap[thread.normalizedNumber]
                                val hasSavedName = !resolvedName.isNullOrBlank() && resolvedName != thread.displayAddress

                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ContactAvatar(name = if (hasSavedName) resolvedName!! else thread.displayAddress, size = 42.dp, fontSize = 16.sp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = if (hasSavedName) resolvedName!! else thread.displayAddress,
                                                    fontWeight = if (thread.unreadCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                                                    fontSize = 14.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (hasSavedName) {
                                                    Text(
                                                        text = thread.displayAddress,
                                                        fontSize = 12.sp,
                                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            Text(
                                                text = formattedTime,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.height(3.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (thread.isOutgoing) {
                                                Icon(
                                                    imageVector = if (thread.isDelivered) Icons.Default.DoneAll else Icons.Default.Check,
                                                    contentDescription = if (thread.isDelivered) "Delivered" else "Sent",
                                                    tint = if (thread.isDelivered) AccentGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Default.DoneAll,
                                                    contentDescription = "Received",
                                                    tint = AccentGreen,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Text(
                                                text = thread.latestBody,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (thread.unreadCount > 0) FontWeight.Medium else FontWeight.Normal,
                                                color = if (thread.unreadCount > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    // Archive / Unarchive button
                                    IconButton(
                                        onClick = {
                                            if (selectedTab == 0) {
                                                prefs.archiveMessageThread(thread.normalizedNumber)
                                                archivedThreadKeys = prefs.getArchivedMessageThreadKeys()
                                                Toast.makeText(context, "Thread archived", Toast.LENGTH_SHORT).show()
                                            } else {
                                                prefs.unarchiveMessageThread(thread.normalizedNumber)
                                                archivedThreadKeys = prefs.getArchivedMessageThreadKeys()
                                                Toast.makeText(context, "Thread unarchived", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (selectedTab == 0) Icons.Default.Archive else Icons.Default.Unarchive,
                                            contentDescription = if (selectedTab == 0) "Archive conversation" else "Unarchive conversation",
                                            tint = if (selectedTab == 0) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f) else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    // Delete thread button
                                    IconButton(
                                        onClick = {
                                            threadToDelete = thread
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete conversation",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    // Vertical red line on right side for unread messages (Req 3)
                                    if (thread.unreadCount > 0) {
                                        Spacer(Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .width(4.dp)
                                                .height(42.dp)
                                                .background(Color(0xFFE53935), RoundedCornerShape(2.dp))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Dual Floating Action Buttons: Search FAB + New Message FAB on Bottom Right (Hidden when search is open)
            if (!isSearchOpen) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FloatingActionButton(
                        onClick = { isSearchOpen = true },
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.primary,
                        shape = CircleShape,
                        modifier = Modifier.size(52.dp).shadow(6.dp, CircleShape)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = "Search", modifier = Modifier.size(24.dp))
                    }

                    FloatingActionButton(
                        onClick = { showNewComposer = true },
                        containerColor = AccentGreen,
                        contentColor = Color.White,
                        shape = CircleShape,
                        modifier = Modifier.size(64.dp).shadow(12.dp, CircleShape)
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = "New Message", modifier = Modifier.size(28.dp))
                    }
                }
            }

            // Bottom-Anchored Search Bar directly above keyboard when isSearchOpen is true (Zero gap with keyboard)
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
                                                text = "Search messages…",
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

            if (threadToDelete != null) {
                val target = threadToDelete!!
                val coroutineScope = rememberCoroutineScope()
                AlertDialog(
                    onDismissRequest = { threadToDelete = null },
                    title = { Text("Delete Conversation?", fontWeight = FontWeight.Bold) },
                    text = {
                        val nameOrNum = target.contactName ?: target.displayAddress
                        Text("Are you sure you want to delete all messages with $nameOrNum?")
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val addr = target.displayAddress
                                threadToDelete = null
                                coroutineScope.launch(Dispatchers.IO) {
                                    smsRepo.deleteThread(addr)
                                }
                                Toast.makeText(context, "Conversation deleted", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("Delete", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { threadToDelete = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }
        }
    }
}

// Dedicated New Message Composer Screen (Item 9)
// Recipient data model for multi-contact messaging
data class MessageRecipient(
    val name: String?,
    val number: String
) {
    val displayName: String
        get() = if (!name.isNullOrBlank()) name else number
}

// Dedicated New Message Composer Screen with Inline Searchable Dropdown & Multi-Recipient Support (Req 6 & 7)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewMessageComposerScreen(
    contacts: List<Contact>,
    onBack: () -> Unit,
    onSend: (recipientNumber: String, messageText: String) -> Unit
) {
    val context = LocalContext.current
    var selectedRecipients by remember { mutableStateOf<List<MessageRecipient>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var messageText by remember { mutableStateOf("") }
    var isDropdownExpanded by remember { mutableStateOf(false) }

    val filteredContacts = remember(searchQuery, contacts) {
        val q = searchQuery.trim()
        if (q.isBlank()) {
            contacts.take(25)
        } else {
            val qClean = q.replace(Regex("[^0-9+]"), "")
            contacts.filter { contact ->
                contact.name.contains(q, ignoreCase = true) ||
                (qClean.isNotBlank() && contact.numbers.any { num ->
                    num.replace(Regex("[^0-9+]"), "").contains(qClean)
                })
            }.take(30)
        }
    }

    val cleanSearchDigits = searchQuery.replace(Regex("[^0-9+]"), "")
    val isManualNumberInput = cleanSearchDigits.length >= 3 && filteredContacts.none { c ->
        c.numbers.any { it.replace(Regex("[^0-9+]"), "") == cleanSearchDigits }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0.dp),
                title = { Text("New Message", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Selected Recipient Chips (Multi-contact support)
            if (selectedRecipients.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)
                ) {
                    selectedRecipients.forEach { recipient ->
                        InputChip(
                            selected = false,
                            onClick = {},
                            label = {
                                Text(
                                    text = recipient.displayName,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        selectedRecipients = selectedRecipients.filter { it.number != recipient.number }
                                    },
                                    modifier = Modifier.size(18.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = InputChipDefaults.inputChipColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                labelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        )
                    }
                }
            }

            // Recipient Field with search as you type
            OutlinedTextField(
                value = searchQuery,
                onValueChange = {
                    searchQuery = it
                    isDropdownExpanded = true
                },
                label = { Text("To: Name or phone number") },
                placeholder = { Text(if (selectedRecipients.isEmpty()) "Search by name or number…" else "Add another recipient…") },
                trailingIcon = {
                    IconButton(onClick = { isDropdownExpanded = !isDropdownExpanded }) {
                        Icon(
                            imageVector = if (isDropdownExpanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                            contentDescription = "Toggle Contacts",
                            tint = AccentGreen,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            isDropdownExpanded = true
                        }
                    }
            )

            // Inline Searchable Dropdown (NOT in a modal dialog!)
            AnimatedVisibility(
                visible = isDropdownExpanded && (filteredContacts.isNotEmpty() || isManualNumberInput),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    elevation = CardDefaults.cardElevation(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                ) {
                    LazyColumn(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
                        if (isManualNumberInput) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val newRecipient = MessageRecipient(name = null, number = cleanSearchDigits)
                                            if (selectedRecipients.none { it.number == newRecipient.number }) {
                                                selectedRecipients = selectedRecipients + newRecipient
                                            }
                                            searchQuery = ""
                                            isDropdownExpanded = false
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, tint = AccentGreen)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "Add number: $cleanSearchDigits",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            }
                        }

                        items(filteredContacts, key = { it.id.toString() + "_" + it.name }) { contact ->
                            val primaryNumber = contact.numbers.firstOrNull() ?: ""
                            val isSelected = selectedRecipients.any { r ->
                                contact.numbers.any { num ->
                                    num.replace(Regex("[^0-9+]"), "") == r.number.replace(Regex("[^0-9+]"), "")
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (primaryNumber.isNotBlank()) {
                                            if (isSelected) {
                                                selectedRecipients = selectedRecipients.filter { r ->
                                                    !contact.numbers.any { n ->
                                                        n.replace(Regex("[^0-9+]"), "") == r.number.replace(Regex("[^0-9+]"), "")
                                                    }
                                                }
                                            } else {
                                                val newRecipient = MessageRecipient(name = contact.name, number = primaryNumber)
                                                selectedRecipients = selectedRecipients + newRecipient
                                            }
                                            searchQuery = ""
                                            isDropdownExpanded = false
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ContactAvatar(name = contact.name, photoUri = contact.photoUri, size = 36.dp, fontSize = 15.sp)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        contact.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        contact.numbers.joinToString(", "),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = AccentGreen,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Message Body Text Area
            OutlinedTextField(
                value = messageText,
                onValueChange = { messageText = it },
                label = { Text("Type your message…") },
                minLines = 4,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            // Send Action Button (Sends to all selected recipients)
            Button(
                onClick = {
                    val finalRecipients = selectedRecipients.toMutableList()
                    if (finalRecipients.isEmpty() && searchQuery.isNotBlank()) {
                        val clean = searchQuery.replace(Regex("[^0-9+]"), "")
                        val matched = contacts.find { c ->
                            c.name.equals(searchQuery.trim(), ignoreCase = true) ||
                            c.numbers.any { n -> n.replace(Regex("[^0-9+]"), "") == clean }
                        }
                        val num = if (clean.isNotBlank()) clean else searchQuery.trim()
                        finalRecipients.add(MessageRecipient(name = matched?.name, number = num))
                    }

                    if (finalRecipients.isEmpty()) {
                        Toast.makeText(context, "Please select at least one recipient", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (messageText.isBlank()) {
                        Toast.makeText(context, "Please enter message text", Toast.LENGTH_SHORT).show()
                        return@Button
                    }

                    val repo = com.amitbharat.phonedialer.repository.SmsRepository.getInstance(context)

                    try {
                        val smsManager = SmsManager.getDefault()
                        for (r in finalRecipients) {
                            smsManager.sendTextMessage(r.number, null, messageText, null, null)

                            // Save to Sent box and in-memory cache so thread immediately displays it
                            try {
                                val values = android.content.ContentValues().apply {
                                    put(Telephony.Sms.ADDRESS, r.number)
                                    put(Telephony.Sms.BODY, messageText)
                                    put(Telephony.Sms.DATE, System.currentTimeMillis())
                                    put(Telephony.Sms.READ, 1)
                                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                                }
                                context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
                            } catch (e: Exception) {}

                            val sentItem = SmsMessageItem(
                                id = System.currentTimeMillis(),
                                address = r.number,
                                body = messageText,
                                timestamp = System.currentTimeMillis(),
                                isOutgoing = true,
                                isRead = true,
                                status = 0,
                                isDelivered = true
                            )
                            repo.addSentMessage(sentItem)
                            repo.updateThreadOptimistic(r.number, messageText, r.name)
                        }
                        Toast.makeText(context, "Message sent to ${finalRecipients.size} recipient(s)", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        val numbers = finalRecipients.joinToString(";") { it.number }
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("sms:$numbers")).apply {
                            putExtra("sms_body", messageText)
                        }
                        context.startActivity(intent)
                    }
                    onSend(finalRecipients.first().number, messageText)
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                val sendLabel = if (selectedRecipients.size > 1) "SEND TO ALL (${selectedRecipients.size})" else "SEND MESSAGE"
                Text(sendLabel, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatThreadScreen(
    thread: MessageThread,
    contacts: List<Contact> = emptyList(),
    onBack: () -> Unit,
    onCallClick: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val smsRepo = remember { com.amitbharat.phonedialer.repository.SmsRepository.getInstance(context) }

    val resolvedName = thread.contactName ?: remember(thread.displayAddress, contacts) {
        val norm = smsRepo.normalizeNumber(thread.displayAddress)
        val match = contacts.find { c -> c.numbers.any { smsRepo.normalizeNumber(it) == norm } }
        match?.name ?: smsRepo.resolveContactName(thread.displayAddress, contacts)
    }
    val hasSavedName = !resolvedName.isNullOrBlank() && resolvedName != thread.displayAddress

    var messageInput by remember { mutableStateOf("") }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(thread.displayAddress) {
        smsRepo.markThreadAsRead(thread.displayAddress)
    }
    var localSentMessages by remember(thread.normalizedNumber) { mutableStateOf<List<SmsMessageItem>>(emptyList()) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    val isImeVisible = imeBottom > 0
    var isInputFocused by remember { mutableStateOf(false) }

    fun normalizeNumber(raw: String): String {
        val digits = raw.replace(Regex("[^0-9]"), "")
        return if (digits.length >= 7) digits.takeLast(10) else digits
    }

    // Fetch all SMS messages for this normalized number
    val messages = remember(thread.normalizedNumber, refreshTrigger) {
        val list = mutableListOf<SmsMessageItem>()
        try {
            val cursor: Cursor? = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "type", "status"),
                null,
                null,
                "date ASC"
            )
            cursor?.use {
                val idIdx = it.getColumnIndex("_id")
                val addrIdx = it.getColumnIndex("address")
                val bodyIdx = it.getColumnIndex("body")
                val dateIdx = it.getColumnIndex("date")
                val typeIdx = it.getColumnIndex("type")
                val statusIdx = it.getColumnIndex("status")

                val targetNorm = thread.normalizedNumber

                while (it.moveToNext()) {
                    val addr = if (addrIdx >= 0) it.getString(addrIdx) ?: "" else ""
                    val key = smsRepo.getThreadKey(addr)
                    if (key == targetNorm || normalizeNumber(addr) == targetNorm) {
                        val id = if (idIdx >= 0) it.getLong(idIdx) else 0L
                        val body = if (bodyIdx >= 0) it.getString(bodyIdx) ?: "" else ""
                        val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                        val type = if (typeIdx >= 0) it.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                        val status = if (statusIdx >= 0) it.getInt(statusIdx) else -1
                        val isOut = type == Telephony.Sms.MESSAGE_TYPE_SENT || type == Telephony.Sms.MESSAGE_TYPE_OUTBOX
                        val isDelivered = status == 0

                        list.add(
                            SmsMessageItem(
                                id = id,
                                address = addr,
                                body = body,
                                timestamp = date,
                                isOutgoing = isOut,
                                status = status,
                                isDelivered = isDelivered
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        list
    }

    val repoSentMessages = remember(thread.displayAddress, refreshTrigger) {
        smsRepo.getRecentSentMessages(thread.displayAddress)
    }

    val allMessages = remember(messages, localSentMessages, repoSentMessages) {
        (messages + localSentMessages + repoSentMessages)
            .distinctBy { "${it.address}_${it.body}_${it.timestamp / 3000}" }
            .sortedBy { it.timestamp }
    }

    // Keep recent messages visible above keyboard whenever keyboard opens or input is focused (Req 4)
    LaunchedEffect(isImeVisible, imeBottom) {
        if (allMessages.isNotEmpty()) {
            kotlinx.coroutines.delay(60)
            listState.animateScrollToItem(allMessages.size - 1)
        }
    }

    LaunchedEffect(isInputFocused) {
        if (isInputFocused && allMessages.isNotEmpty()) {
            kotlinx.coroutines.delay(80)
            listState.animateScrollToItem(allMessages.size - 1)
        }
    }

    LaunchedEffect(allMessages.size) {
        if (allMessages.isNotEmpty()) {
            kotlinx.coroutines.delay(50)
            listState.animateScrollToItem(allMessages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ContactAvatar(name = if (hasSavedName) resolvedName!! else thread.displayAddress, size = 38.dp, fontSize = 15.sp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(if (hasSavedName) resolvedName!! else thread.displayAddress, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            if (hasSavedName) {
                                Text(thread.displayAddress, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    val prefs = remember { PreferencesManager.getInstance(context) }
                    var isArchived by remember(thread.normalizedNumber) {
                        mutableStateOf(prefs.isMessageThreadArchived(thread.normalizedNumber))
                    }
                    IconButton(onClick = {
                        if (isArchived) {
                            prefs.unarchiveMessageThread(thread.normalizedNumber)
                            isArchived = false
                            Toast.makeText(context, "Thread unarchived", Toast.LENGTH_SHORT).show()
                        } else {
                            prefs.archiveMessageThread(thread.normalizedNumber)
                            isArchived = true
                            Toast.makeText(context, "Thread archived", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(
                            imageVector = if (isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                            contentDescription = if (isArchived) "Unarchive" else "Archive",
                            tint = if (isArchived) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    var showDeleteThreadDialog by remember { mutableStateOf(false) }
                    IconButton(onClick = { showDeleteThreadDialog = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete Thread", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onCallClick) {
                        Icon(Icons.Default.Call, contentDescription = "Call", tint = AccentGreen)
                    }

                    if (showDeleteThreadDialog) {
                        AlertDialog(
                            onDismissRequest = { showDeleteThreadDialog = false },
                            title = { Text("Delete Conversation?", fontWeight = FontWeight.Bold) },
                            text = { Text("Are you sure you want to delete all messages in this conversation?") },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        showDeleteThreadDialog = false
                                        coroutineScope.launch(Dispatchers.IO) {
                                            smsRepo.deleteThread(thread.displayAddress)
                                        }
                                        onBack()
                                        Toast.makeText(context, "Conversation deleted", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showDeleteThreadDialog = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            Surface(
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = messageInput,
                        onValueChange = { messageInput = it },
                        placeholder = { Text("Type a message…") },
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { focusState ->
                                isInputFocused = focusState.isFocused
                            },
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            val textToSend = messageInput.trim()
                            if (textToSend.isNotBlank()) {
                                val immediateItem = SmsMessageItem(
                                    id = System.currentTimeMillis(),
                                    address = thread.displayAddress,
                                    body = textToSend,
                                    timestamp = System.currentTimeMillis(),
                                    isOutgoing = true
                                )
                                localSentMessages = localSentMessages + immediateItem
                                messageInput = ""

                                try {
                                    val smsManager = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                        context.getSystemService(android.telephony.SmsManager::class.java)
                                    } else {
                                        @Suppress("DEPRECATION")
                                        android.telephony.SmsManager.getDefault()
                                    }
                                    smsManager.sendTextMessage(thread.displayAddress, null, textToSend, null, null)
                                    Toast.makeText(context, "Message sent", Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    try {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("sms:${thread.displayAddress}")).apply {
                                            putExtra("sms_body", textToSend)
                                        }
                                        context.startActivity(intent)
                                    } catch (ex: Exception) {}
                                }

                                try {
                                    val values = android.content.ContentValues().apply {
                                        put(Telephony.Sms.ADDRESS, thread.displayAddress)
                                        put(Telephony.Sms.BODY, textToSend)
                                        put(Telephony.Sms.DATE, System.currentTimeMillis())
                                        put(Telephony.Sms.READ, 1)
                                        put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                                    }
                                    context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
                                } catch (e: Exception) {}

                                smsRepo.addSentMessage(immediateItem)
                                smsRepo.updateThreadOptimistic(thread.displayAddress, textToSend, thread.contactName)

                                refreshTrigger++
                                coroutineScope.launch {
                                    kotlinx.coroutines.delay(60)
                                    listState.animateScrollToItem(allMessages.size - 1)
                                }
                            }
                        },
                        modifier = Modifier.size(46.dp).background(AccentGreen, CircleShape)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    ) { innerPadding ->
        var selectedMessageForOptions by remember { mutableStateOf<SmsMessageItem?>(null) }
        val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(allMessages, key = { it.id.toString() + "_" + it.timestamp + "_" + it.isOutgoing }) { msg ->
                val align = if (msg.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
                val bg = if (msg.isOutgoing) AccentGreen.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant

                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = align) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = bg,
                        modifier = Modifier
                            .widthIn(max = 280.dp)
                            .clickable {
                                selectedMessageForOptions = msg
                            }
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(msg.body, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.align(Alignment.End),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(msg.timestamp)),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(4.dp))
                                if (msg.isOutgoing) {
                                    if (msg.isDelivered) {
                                        Icon(
                                            imageVector = Icons.Default.DoneAll,
                                            contentDescription = "Delivered",
                                            tint = AccentGreen,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Sent",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.DoneAll,
                                        contentDescription = "Received",
                                        tint = AccentGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selectedMessageForOptions != null) {
            val msg = selectedMessageForOptions!!
            AlertDialog(
                onDismissRequest = { selectedMessageForOptions = null },
                title = { Text("Message Options", fontWeight = FontWeight.Bold) },
                text = {
                    Text(msg.body, maxLines = 6, overflow = TextOverflow.Ellipsis)
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(msg.body))
                            selectedMessageForOptions = null
                            Toast.makeText(context, "Message copied to clipboard", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("Copy Text", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(
                            onClick = {
                                val msgId = msg.id
                                selectedMessageForOptions = null
                                coroutineScope.launch(Dispatchers.IO) {
                                    smsRepo.deleteMessage(msgId)
                                }
                                localSentMessages = localSentMessages.filter { it.id != msgId }
                                refreshTrigger++
                                Toast.makeText(context, "Message deleted", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = { selectedMessageForOptions = null }) {
                            Text("Close")
                        }
                    }
                }
            )
        }
    }
}
