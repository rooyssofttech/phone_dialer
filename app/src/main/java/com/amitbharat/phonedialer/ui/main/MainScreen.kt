package com.amitbharat.phonedialer.ui.main

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amitbharat.phonedialer.model.CallLogItem
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.model.SpeedDialItem
import com.amitbharat.phonedialer.ui.contacts.ContactDetailsScreen
import com.amitbharat.phonedialer.ui.contacts.ContactsScreen
import com.amitbharat.phonedialer.ui.dialer.DialerScreen
import com.amitbharat.phonedialer.ui.favorites.FavoritesScreen
import com.amitbharat.phonedialer.ui.messages.MessagesScreen
import com.amitbharat.phonedialer.ui.settings.SettingsScreen
import com.amitbharat.phonedialer.utils.ThemeMode

enum class MainTab {
    DIALER,
    CONTACTS,
    MESSAGES,
    FAVORITES
}

data class ContactDetailSelection(
    val name: String,
    val number: String,
    val photoUri: String?,
    val contact: Contact? = null
)

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    contacts: List<Contact>,
    favorites: List<Contact>,
    callLogs: List<CallLogItem>,
    speedDials: List<SpeedDialItem>,
    googleAccounts: List<String> = emptyList(),
    selectedGoogleAccount: String? = null,
    onSelectGoogleAccount: (String) -> Unit = {},
    onCallClick: (String, Int) -> Unit,
    onAddContact: (Contact, String?) -> Unit,
    onToggleFavorite: (Contact) -> Unit,
    onDeleteCallLog: (Long) -> Unit,
    onSyncDeviceContacts: () -> Unit,
    onThemeChange: (ThemeMode) -> Unit,
    onLoadMoreCallLogs: (() -> Unit)? = null,
    initialTab: MainTab = MainTab.DIALER,
    initialChatAddress: String? = null,
    prefillDialNumber: String? = null,
    prefillDialTrigger: Int = 0,
    isDefaultDialer: Boolean = true,
    onRequestDefaultDialer: () -> Unit = {}
) {
    val context = LocalContext.current
    val activeCallState by com.amitbharat.phonedialer.telecom.CallManager.callState.collectAsState()
    var dismissDefaultBanner by remember { mutableStateOf(false) }
    var currentTab by remember { mutableStateOf(initialTab) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showAboutScreen by remember { mutableStateOf(false) }
    var showSettingsScreen by remember { mutableStateOf(false) }
    var selectedContactDetails by remember { mutableStateOf<ContactDetailSelection?>(null) }
    var editingContact by remember { mutableStateOf<Contact?>(null) }
    var activeChatThread by remember { mutableStateOf<com.amitbharat.phonedialer.ui.messages.MessageThread?>(null) }
    var isSearchActive by remember { mutableStateOf(false) }

    var dialerScrollToTopTrigger by remember { mutableIntStateOf(0) }
    var contactsScrollToTopTrigger by remember { mutableIntStateOf(0) }
    var messagesScrollToTopTrigger by remember { mutableIntStateOf(0) }
    var favoritesScrollToTopTrigger by remember { mutableIntStateOf(0) }

    val dialerListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val contactsListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val messagesListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val favoritesListState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(initialTab) {
        if (initialTab != MainTab.DIALER) {
            currentTab = initialTab
        }
    }

    LaunchedEffect(prefillDialTrigger) {
        if (prefillDialTrigger > 0 && !prefillDialNumber.isNullOrBlank()) {
            activeChatThread = null
            editingContact = null
            selectedContactDetails = null
            showAboutScreen = false
            showSettingsScreen = false
            currentTab = MainTab.DIALER
        }
    }

    LaunchedEffect(initialChatAddress) {
        if (!initialChatAddress.isNullOrBlank()) {
            currentTab = MainTab.MESSAGES
            val digits = initialChatAddress.replace(Regex("[^0-9]"), "")
            val norm = if (digits.length >= 10) digits.takeLast(10) else digits
            val cached = com.amitbharat.phonedialer.repository.SmsRepository.getInstance(context).getCachedThreads()
            val thread = cached.find { it.normalizedNumber == norm || it.displayAddress == initialChatAddress }
                ?: com.amitbharat.phonedialer.ui.messages.MessageThread(
                    normalizedNumber = norm,
                    displayAddress = initialChatAddress,
                    contactName = contacts.find { c -> c.numbers.any { n -> n.replace(Regex("[^0-9]"), "").takeLast(10) == norm } }?.name,
                    latestBody = "",
                    latestTimestamp = System.currentTimeMillis(),
                    unreadCount = 0,
                    threadIds = emptyList()
                )
            activeChatThread = thread
        }
    }

    fun navigateToTab(tab: MainTab) {
        isSearchActive = false
        currentTab = tab
    }

    // Root Level Back Handler: No navigation trail; pressing back from any tab directly returns to DIALER
    BackHandler {
        when {
            isSearchActive -> isSearchActive = false
            activeChatThread != null -> activeChatThread = null
            editingContact != null -> editingContact = null
            selectedContactDetails != null -> selectedContactDetails = null
            showAboutScreen -> showAboutScreen = false
            showSettingsScreen -> showSettingsScreen = false
            currentTab != MainTab.DIALER -> {
                currentTab = MainTab.DIALER
            }
            else -> {
                // Move task to background so app stays alive in RAM for instant 0s re-opening
                (context as? Activity)?.moveTaskToBack(true)
            }
        }
    }

    if (activeChatThread != null) {
        com.amitbharat.phonedialer.ui.messages.ChatThreadScreen(
            thread = activeChatThread!!,
            contacts = contacts,
            onBack = { activeChatThread = null },
            onCallClick = { onCallClick(activeChatThread!!.displayAddress, -1) }
        )
    } else if (editingContact != null) {
        com.amitbharat.phonedialer.ui.contacts.AddEditContactScreen(
            initialContact = editingContact,
            googleAccounts = googleAccounts,
            selectedGoogleAccount = selectedGoogleAccount,
            onBack = { editingContact = null },
            onSave = { updated, targetAccount ->
                onAddContact(updated, targetAccount)
                editingContact = null
            }
        )
    } else if (selectedContactDetails != null) {
        val details = selectedContactDetails!!
        ContactDetailsScreen(
            name = details.name,
            number = details.number,
            photoUri = details.photoUri,
            contact = details.contact ?: contacts.find { it.name == details.name || it.numbers.contains(details.number) },
            callLogs = callLogs,
            onBack = { selectedContactDetails = null },
            onCallClick = { num -> onCallClick(num, -1) },
            onMessageClick = { num ->
                val digits = num.replace(Regex("[^0-9]"), "")
                val norm = if (digits.length >= 10) digits.takeLast(10) else digits
                val thread = com.amitbharat.phonedialer.ui.messages.MessageThread(
                    normalizedNumber = norm,
                    displayAddress = num,
                    contactName = details.name,
                    latestBody = "",
                    latestTimestamp = System.currentTimeMillis(),
                    unreadCount = 0,
                    threadIds = emptyList()
                )
                selectedContactDetails = null
                activeChatThread = thread
            },
            onToggleFavorite = onToggleFavorite,
            onEditContact = { c ->
                selectedContactDetails = null
                editingContact = c
            }
        )
    } else if (showAboutScreen) {
        com.amitbharat.phonedialer.ui.settings.AboutScreen(
            onBack = { showAboutScreen = false }
        )
    } else if (showSettingsScreen) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Settings", fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = { showSettingsScreen = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
            }
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                SettingsScreen(
                    onThemeChange = onThemeChange,
                    onOpenAbout = { showAboutScreen = true },
                    googleAccounts = googleAccounts,
                    selectedGoogleAccount = selectedGoogleAccount,
                    onSelectGoogleAccount = onSelectGoogleAccount,
                    onSyncGoogleContacts = onSyncDeviceContacts
                )
            }
        }
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = when (currentTab) {
                                    MainTab.DIALER -> "Phone Dialer"
                                    MainTab.CONTACTS -> "Contacts"
                                    MainTab.MESSAGES -> "Messages"
                                    MainTab.FAVORITES -> "Favorites"
                                },
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "by Amit Bharat",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        val voiceLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
                        ) { res ->
                            val spoken = res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                                ?.firstOrNull()?.lowercase(java.util.Locale.ROOT)?.trim()
                            if (!spoken.isNullOrBlank()) {
                                when {
                                    spoken.startsWith("call ") -> {
                                        val target = spoken.removePrefix("call ").trim()
                                        val digits = target.filter { it.isDigit() || it == '+' }
                                        val matched = contacts.firstOrNull {
                                            it.name.contains(target, ignoreCase = true)
                                        }?.numbers?.firstOrNull() ?: digits.takeIf { it.length >= 3 }
                                        if (!matched.isNullOrBlank()) {
                                            onCallClick(matched, -1)
                                        } else {
                                            Toast.makeText(context, "No contact found for \"$target\"", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    spoken.contains("contact") -> currentTab = MainTab.CONTACTS
                                    spoken.contains("message") || spoken.contains("sms") -> currentTab = MainTab.MESSAGES
                                    spoken.contains("favorite") -> currentTab = MainTab.FAVORITES
                                    spoken.contains("dialer") || spoken.contains("keypad") -> currentTab = MainTab.DIALER
                                    else -> Toast.makeText(context, "Heard: \"$spoken\" (try: call <name>, contacts, messages)", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        IconButton(onClick = {
                            val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a command (e.g., Call Mom, Contacts)")
                            }
                            try {
                                voiceLauncher.launch(intent)
                            } catch (_: Exception) {
                                Toast.makeText(context, "Voice recognition unavailable", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(Icons.Default.Mic, contentDescription = "Voice Command")
                        }
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More Options")
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showSettingsScreen = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(com.amitbharat.phonedialer.R.string.action_about)) },
                                leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showAboutScreen = true
                                }
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
            bottomBar = {
                if (!isSearchActive && !WindowInsets.isImeVisible) {
                    val navItemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        // 1. Dialer
                        NavigationBarItem(
                            selected = currentTab == MainTab.DIALER,
                            onClick = {
                                if (currentTab != MainTab.DIALER) {
                                    navigateToTab(MainTab.DIALER)
                                }
                                dialerScrollToTopTrigger++
                            },
                            icon = { Icon(Icons.Default.Call, contentDescription = "Dialer") },
                            label = {
                                Text(
                                    "Dialer",
                                    fontSize = 11.sp,
                                    fontWeight = if (currentTab == MainTab.DIALER) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            colors = navItemColors
                        )
                        // 2. Contacts
                        NavigationBarItem(
                            selected = currentTab == MainTab.CONTACTS,
                            onClick = {
                                if (currentTab != MainTab.CONTACTS) {
                                    navigateToTab(MainTab.CONTACTS)
                                }
                                contactsScrollToTopTrigger++
                            },
                            icon = { Icon(Icons.Default.People, contentDescription = "Contacts") },
                            label = {
                                Text(
                                    "Contacts",
                                    fontSize = 11.sp,
                                    fontWeight = if (currentTab == MainTab.CONTACTS) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            colors = navItemColors
                        )
                        // 3. Messages
                        NavigationBarItem(
                            selected = currentTab == MainTab.MESSAGES,
                            onClick = {
                                if (currentTab != MainTab.MESSAGES) {
                                    navigateToTab(MainTab.MESSAGES)
                                }
                                messagesScrollToTopTrigger++
                            },
                            icon = { Icon(Icons.Default.Message, contentDescription = "Messages") },
                            label = {
                                Text(
                                    "Messages",
                                    fontSize = 11.sp,
                                    fontWeight = if (currentTab == MainTab.MESSAGES) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            colors = navItemColors
                        )
                        // 4. Favorites
                        NavigationBarItem(
                            selected = currentTab == MainTab.FAVORITES,
                            onClick = {
                                if (currentTab != MainTab.FAVORITES) {
                                    navigateToTab(MainTab.FAVORITES)
                                }
                                favoritesScrollToTopTrigger++
                            },
                            icon = { Icon(Icons.Default.Star, contentDescription = "Favorites") },
                            label = {
                                Text(
                                    "Favorites",
                                    fontSize = 11.sp,
                                    fontWeight = if (currentTab == MainTab.FAVORITES) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            colors = navItemColors
                        )
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        top = innerPadding.calculateTopPadding(),
                        bottom = innerPadding.calculateBottomPadding()
                    )
            ) {
                if (activeCallState.hasCall) {
                    val mins = activeCallState.callDurationSeconds / 60
                    val secs = activeCallState.callDurationSeconds % 60
                    val timerText = String.format("%02d:%02d", mins, secs)
                    val callLabel = when (activeCallState.callState) {
                        android.telecom.Call.STATE_RINGING -> "Incoming call"
                        android.telecom.Call.STATE_DIALING,
                        android.telecom.Call.STATE_CONNECTING -> "Calling"
                        android.telecom.Call.STATE_HOLDING -> "On hold"
                        else -> "Ongoing call • $timerText"
                    }
                    Surface(
                        onClick = {
                            val inCallIntent = android.content.Intent(
                                context,
                                com.amitbharat.phonedialer.ui.incall.InCallActivity::class.java
                            ).apply {
                                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            context.startActivity(inCallIntent)
                        },
                        color = com.amitbharat.phonedialer.ui.theme.AccentGreen,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Call,
                                contentDescription = null,
                                tint = androidx.compose.ui.graphics.Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${activeCallState.callerName ?: activeCallState.number} • $callLabel",
                                    color = androidx.compose.ui.graphics.Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Tap to return to call",
                                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                } else if (!isDefaultDialer && !dismissDefaultBanner && currentTab == MainTab.DIALER) {
                    Surface(
                        onClick = onRequestDefaultDialer,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.PhoneInTalk,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Set Phone Dialer as default app for calls & notifications",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onRequestDefaultDialer) {
                                Text("Set", fontWeight = FontWeight.Bold)
                            }
                            IconButton(
                                onClick = { dismissDefaultBanner = true },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                androidx.compose.animation.AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = {
                        androidx.compose.animation.fadeIn(
                            animationSpec = androidx.compose.animation.core.tween(120)
                        ) togetherWith androidx.compose.animation.fadeOut(
                            animationSpec = androidx.compose.animation.core.tween(90)
                        )
                    },
                    label = "MainTabTransition"
                ) { activeTab ->
                when (activeTab) {
                    MainTab.DIALER -> DialerScreen(
                        allContacts = contacts,
                        favorites = favorites,
                        callLogs = callLogs,
                        speedDials = speedDials,
                        onCallClick = onCallClick,
                        onMessageClick = { num ->
                            val digits = num.replace(Regex("[^0-9]"), "")
                            val norm = if (digits.length >= 10) digits.takeLast(10) else digits
                            val thread = com.amitbharat.phonedialer.ui.messages.MessageThread(
                                normalizedNumber = norm,
                                displayAddress = num,
                                contactName = contacts.find { it.numbers.contains(num) }?.name,
                                latestBody = "",
                                latestTimestamp = System.currentTimeMillis(),
                                unreadCount = 0,
                                threadIds = emptyList()
                            )
                            activeChatThread = thread
                        },
                        onDeleteCallLog = onDeleteCallLog,
                        onContactClick = { name, number, photoUri ->
                            selectedContactDetails = ContactDetailSelection(name, number, photoUri)
                        },
                        onSearchActive = { isSearchActive = it },
                        onLoadMoreCallLogs = onLoadMoreCallLogs,
                        scrollToTopTrigger = dialerScrollToTopTrigger,
                        listState = dialerListState,
                        prefillDialNumber = prefillDialNumber,
                        prefillDialTrigger = prefillDialTrigger
                    )
                    MainTab.CONTACTS -> ContactsScreen(
                        contacts = contacts,
                        googleAccounts = googleAccounts,
                        selectedGoogleAccount = selectedGoogleAccount,
                        onSelectGoogleAccount = onSelectGoogleAccount,
                        onCallClick = { num -> onCallClick(num, -1) },
                        onMessageClick = { num ->
                            val digits = num.replace(Regex("[^0-9]"), "")
                            val norm = if (digits.length >= 10) digits.takeLast(10) else digits
                            val thread = com.amitbharat.phonedialer.ui.messages.MessageThread(
                                normalizedNumber = norm,
                                displayAddress = num,
                                contactName = contacts.find { it.numbers.contains(num) }?.name,
                                latestBody = "",
                                latestTimestamp = System.currentTimeMillis(),
                                unreadCount = 0,
                                threadIds = emptyList()
                            )
                            activeChatThread = thread
                        },
                        onAddContact = onAddContact,
                        onToggleFavorite = onToggleFavorite,
                        onSyncDeviceContacts = onSyncDeviceContacts,
                        onContactClick = { name, number, photoUri, contact ->
                            selectedContactDetails = ContactDetailSelection(name, number, photoUri, contact)
                        },
                        onSearchActive = { isSearchActive = it },
                        scrollToTopTrigger = contactsScrollToTopTrigger,
                        listState = contactsListState
                    )
                    MainTab.MESSAGES -> MessagesScreen(
                        contacts = contacts,
                        onCallClick = { num -> onCallClick(num, -1) },
                        onOpenThread = { thread -> activeChatThread = thread },
                        onSearchActive = { isSearchActive = it },
                        scrollToTopTrigger = messagesScrollToTopTrigger,
                        listState = messagesListState
                    )
                    MainTab.FAVORITES -> FavoritesScreen(
                        favorites = favorites,
                        onCallClick = { num -> onCallClick(num, -1) },
                        onMessageClick = { num ->
                            val digits = num.replace(Regex("[^0-9]"), "")
                            val norm = if (digits.length >= 10) digits.takeLast(10) else digits
                            val thread = com.amitbharat.phonedialer.ui.messages.MessageThread(
                                normalizedNumber = norm,
                                displayAddress = num,
                                contactName = contacts.find { it.numbers.contains(num) }?.name,
                                latestBody = "",
                                latestTimestamp = System.currentTimeMillis(),
                                unreadCount = 0,
                                threadIds = emptyList()
                            )
                            activeChatThread = thread
                        },
                        onContactClick = { name, number, photoUri, contact ->
                            selectedContactDetails = ContactDetailSelection(name, number, photoUri, contact)
                        },
                        scrollToTopTrigger = favoritesScrollToTopTrigger,
                        listState = favoritesListState
                    )
                }
                }
                }
            }
        }
    }
}
