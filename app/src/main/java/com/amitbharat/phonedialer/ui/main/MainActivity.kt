package com.amitbharat.phonedialer.ui.main

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.lifecycle.lifecycleScope
import com.amitbharat.phonedialer.R
import com.amitbharat.phonedialer.model.CallLogItem
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.repository.CallLogRepository
import com.amitbharat.phonedialer.repository.ContactsRepository
import com.amitbharat.phonedialer.telecom.TelecomHelper
import com.amitbharat.phonedialer.ui.theme.PhoneDialerTheme
import com.amitbharat.phonedialer.utils.PreferencesManager
import com.amitbharat.phonedialer.utils.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val EXTRA_CHAT_ADDRESS = "extra_chat_address"
    }

    private lateinit var contactsRepo: ContactsRepository
    private lateinit var callLogRepo: CallLogRepository
    private lateinit var prefs: PreferencesManager

    private var targetTabState = mutableStateOf(com.amitbharat.phonedialer.ui.main.MainTab.DIALER)
    private var targetChatAddressState = mutableStateOf<String?>(null)
    private var targetDialNumberState = mutableStateOf<String?>(null)
    private var targetDialTriggerState = mutableIntStateOf(0)
    private var isDefaultDialerState = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.READ_CONTACTS] == true) {
            lifecycleScope.launch(Dispatchers.IO) {
                contactsRepo.syncDeviceContacts()
                com.amitbharat.phonedialer.utils.WhatsAppHelper.refreshWhatsAppContacts(this@MainActivity)
            }
        }
        if (permissions[Manifest.permission.READ_CALL_LOG] == true) {
            lifecycleScope.launch(Dispatchers.IO) { callLogRepo.syncDeviceCallLogs() }
        }
        if (permissions[Manifest.permission.READ_SMS] == true) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.amitbharat.phonedialer.repository.SmsRepository.getInstance(this@MainActivity)
                    .loadThreads(contactsRepo.getCachedContacts(), forceRefresh = true)
            }
        }
        autoSyncAllData(force = true)
        checkDefaultDialerRole()
    }

    private val defaultDialerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultDialerState.value = TelecomHelper.isDefaultDialer(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        contactsRepo = ContactsRepository(this)
        callLogRepo = CallLogRepository(this)
        prefs = PreferencesManager.getInstance(this)
        isDefaultDialerState.value = TelecomHelper.isDefaultDialer(this)

        handleIntent(intent)
        requestRequiredPermissions()

        if (prefs.isKeepAliveEnabled()) {
            com.amitbharat.phonedialer.service.DialerKeepAliveService.startService(this)
        } else {
            com.amitbharat.phonedialer.service.DialerKeepAliveService.stopService(this)
        }

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })

        lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(400)
            // Defer SMS thread pre-load slightly so cold-start dialer UI renders immediately
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
                com.amitbharat.phonedialer.repository.SmsRepository.getInstance(this@MainActivity)
                    .loadThreads(contactsRepo.getCachedContacts())
            }
        }

        setContent {
            var themeMode by remember { mutableStateOf(prefs.getThemeMode()) }

            val contacts by contactsRepo.getAllContacts().collectAsState(initial = emptyList())
            val favorites = remember(contacts) { contacts.filter { it.isFavorite } }
            val callLogs by callLogRepo.getAllCallLogs().collectAsState(initial = emptyList())
            val speedDials by callLogRepo.getSpeedDials().collectAsState(initial = emptyList())
            val selectedGoogleAccount by ContactsRepository.selectedAccountFlow.collectAsState()
            var googleAccounts by remember { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(contacts) {
                val accs = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    contactsRepo.resolveActiveGoogleAccount()
                    contactsRepo.getGoogleAccounts()
                }
                googleAccounts = accs
            }
            val targetTab by targetTabState
            val targetChatAddress by targetChatAddressState
            val targetDialNumber by targetDialNumberState
            val targetDialTrigger by targetDialTriggerState
            val isDefaultDialer by isDefaultDialerState

            var pendingSimSelectNumber by remember { mutableStateOf<String?>(null) }
            var pendingSimSelectSims by remember { mutableStateOf<List<com.amitbharat.phonedialer.utils.SimSlotInfo>>(emptyList()) }
            var pendingSimSelectContactName by remember { mutableStateOf<String?>(null) }

            fun initiateCall(number: String, simSlot: Int = -1) {
                if (number.isBlank()) return
                if (simSlot >= 0) {
                    TelecomHelper.makeCall(this@MainActivity, number, simSlot)
                    return
                }
                val decision = com.amitbharat.phonedialer.utils.SimHelper.getSimDecision(this@MainActivity)
                if (decision.shouldAsk && decision.availableSims.size > 1) {
                    pendingSimSelectNumber = number
                    pendingSimSelectSims = decision.availableSims
                    pendingSimSelectContactName = contacts.find { c ->
                        val cleanTarget = number.replace(Regex("[^0-9+]"), "")
                        c.numbers.any { n -> n.replace(Regex("[^0-9+]"), "") == cleanTarget }
                    }?.name
                } else {
                    TelecomHelper.makeCall(
                        this@MainActivity,
                        number,
                        decision.selectedSim?.slotIndex ?: 0,
                        decision.selectedSim?.phoneAccountHandle
                    )
                }
            }

            PhoneDialerTheme(themeMode = themeMode) {
                MainScreen(
                    contacts = contacts,
                    favorites = favorites,
                    callLogs = callLogs,
                    speedDials = speedDials,
                    googleAccounts = googleAccounts,
                    selectedGoogleAccount = selectedGoogleAccount,
                    onSelectGoogleAccount = { acc ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            contactsRepo.setSelectedGoogleAccountAndSync(acc)
                        }
                    },
                    initialTab = targetTab,
                    initialChatAddress = targetChatAddress,
                    prefillDialNumber = targetDialNumber,
                    prefillDialTrigger = targetDialTrigger,
                    isDefaultDialer = isDefaultDialer,
                    onRequestDefaultDialer = {
                        hasCheckedDefaultDialer = false
                        checkDefaultDialerRole()
                    },
                    onCallClick = { number, sim ->
                        initiateCall(number, sim)
                    },
                    onAddContact = { contact, targetAccount ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            if (contact.id > 0L) {
                                contactsRepo.updateContact(contact, targetAccount)
                            } else {
                                contactsRepo.addContact(contact, targetAccount)
                            }
                            val savedLabel = targetAccount?.takeIf { it.isNotBlank() && it != ContactsRepository.ALL_GMAIL_ACCOUNTS }
                                ?: contactsRepo.resolveActiveGoogleAccount()?.takeIf { it != ContactsRepository.ALL_GMAIL_ACCOUNTS }
                                ?: "device"
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                android.widget.Toast.makeText(
                                    this@MainActivity,
                                    "Contact saved to $savedLabel",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onToggleFavorite = { contact ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            contactsRepo.updateContact(contact.copy(isFavorite = !contact.isFavorite))
                        }
                    },
                    onDeleteCallLog = { id ->
                        lifecycleScope.launch { callLogRepo.deleteCallLog(id) }
                    },
                    onSyncDeviceContacts = {
                        lifecycleScope.launch(Dispatchers.IO) {
                            contactsRepo.requestGoogleContactSync()
                            contactsRepo.syncDeviceContacts()
                            callLogRepo.syncDeviceCallLogs()
                            com.amitbharat.phonedialer.repository.SmsRepository.getInstance(this@MainActivity)
                                .loadThreads(contactsRepo.getCachedContacts(), forceRefresh = true)
                        }
                    },
                    onThemeChange = { mode -> themeMode = mode },
                    onLoadMoreCallLogs = {
                        lifecycleScope.launch { callLogRepo.loadMoreCallLogs(80) }
                    }
                )

                if (pendingSimSelectNumber != null) {
                    com.amitbharat.phonedialer.ui.components.SimSelectionDialog(
                        number = pendingSimSelectNumber!!,
                        contactName = pendingSimSelectContactName,
                        sims = pendingSimSelectSims,
                        onSelectSim = { selectedSim, rememberChoice ->
                            val targetNum = pendingSimSelectNumber!!
                            pendingSimSelectNumber = null
                            if (rememberChoice) {
                                prefs.setDefaultSim(selectedSim.slotIndex)
                            }
                            TelecomHelper.makeCall(
                                this@MainActivity,
                                targetNum,
                                selectedSim.slotIndex,
                                selectedSim.phoneAccountHandle
                            )
                        },
                        onDismiss = {
                            pendingSimSelectNumber = null
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val scheme = intent.data?.scheme?.lowercase()
        val tabExtra = intent.getStringExtra(EXTRA_OPEN_TAB)
        val chatAddressExtra = intent.getStringExtra(EXTRA_CHAT_ADDRESS)

        if (action == Intent.ACTION_DIAL ||
            action == Intent.ACTION_CALL_BUTTON ||
            (action == Intent.ACTION_VIEW && scheme == "tel")
        ) {
            targetTabState.value = com.amitbharat.phonedialer.ui.main.MainTab.DIALER
            val rawTel = intent.data?.schemeSpecificPart?.let { android.net.Uri.decode(it) } ?: ""
            if (rawTel.isNotBlank()) {
                targetDialNumberState.value = rawTel
                targetDialTriggerState.intValue++
            }
            return
        }

        if (tabExtra == "MESSAGES" ||
            action == Intent.ACTION_SENDTO ||
            action == Intent.ACTION_SEND ||
            scheme == "sms" || scheme == "smsto" || scheme == "mms" || scheme == "mmsto"
        ) {
            targetTabState.value = com.amitbharat.phonedialer.ui.main.MainTab.MESSAGES
            if (scheme == "sms" || scheme == "smsto" || scheme == "mms" || scheme == "mmsto") {
                val ssp = intent.data?.schemeSpecificPart?.substringBefore("?") ?: ""
                if (ssp.isNotBlank()) {
                    targetChatAddressState.value = ssp
                }
            } else if (!chatAddressExtra.isNullOrBlank()) {
                targetChatAddressState.value = chatAddressExtra
            }
        }
    }

    private val contentObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
            autoSyncAllData()
        }
    }

    private var lastAutoSyncTime = 0L
    private fun autoSyncAllData(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastAutoSyncTime < 30_000)) return // debounce rapid content observer / resume updates
        lastAutoSyncTime = now
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    contactsRepo.syncDeviceContacts()
                }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
                    callLogRepo.syncDeviceCallLogs()
                }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
                    com.amitbharat.phonedialer.repository.SmsRepository.getInstance(this@MainActivity)
                        .loadThreads(contactsRepo.getCachedContacts(), forceRefresh = force)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isDefaultDialerState.value = TelecomHelper.isDefaultDialer(this)
        checkDefaultDialerRole()
        autoSyncAllData()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            contentResolver.unregisterContentObserver(contentObserver)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private var hasCheckedDefaultDialer = false

    private fun checkDefaultDialerRole() {
        if (hasCheckedDefaultDialer) return
        hasCheckedDefaultDialer = true
        if (!TelecomHelper.isDefaultDialer(this)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roleManager = getSystemService(Context.ROLE_SERVICE) as? RoleManager
                roleManager?.createRequestRoleIntent(RoleManager.ROLE_DIALER)?.let {
                    defaultDialerLauncher.launch(it)
                }
            } else {
                val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                    putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
                }
                defaultDialerLauncher.launch(intent)
            }
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            permissions.add(Manifest.permission.READ_CALL_LOG)
            permissions.add(Manifest.permission.WRITE_CALL_LOG)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            lastAutoSyncTime = System.currentTimeMillis() // Initial sync is already handled by Flow collectors & pre-load
            checkDefaultDialerRole()
        }

        try {
            contentResolver.registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI, true, contentObserver)
            contentResolver.registerContentObserver(android.provider.CallLog.Calls.CONTENT_URI, true, contentObserver)
            contentResolver.registerContentObserver(android.provider.Telephony.Sms.CONTENT_URI, true, contentObserver)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
