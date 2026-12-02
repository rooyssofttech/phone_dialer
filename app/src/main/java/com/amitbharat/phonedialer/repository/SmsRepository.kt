package com.amitbharat.phonedialer.repository

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.ui.messages.MessageThread
import com.amitbharat.phonedialer.ui.messages.SmsMessageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class SmsRepository(private val context: Context) {

    companion object {
        @Volatile
        private var instance: SmsRepository? = null

        fun getInstance(context: Context): SmsRepository {
            return instance ?: synchronized(this) {
                instance ?: SmsRepository(context.applicationContext).also { instance = it }
            }
        }
    }

    private val _threads = MutableStateFlow<List<MessageThread>>(emptyList())
    val threads: StateFlow<List<MessageThread>> = _threads.asStateFlow()

    @Volatile
    private var isLoaded = false
    @Volatile
    private var isSyncingThreads = false

    private val phoneLookupCache = ConcurrentHashMap<String, String>()

    fun getCachedThreads(): List<MessageThread> = _threads.value

    private fun extractDigits(raw: String): String {
        val len = raw.length
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            val c = raw[i]
            if (c in '0'..'9') sb.append(c)
        }
        return sb.toString()
    }

    fun normalizeNumber(raw: String): String {
        val digits = extractDigits(raw)
        return if (digits.length >= 7) digits.takeLast(10) else digits
    }

    fun getThreadKey(raw: String): String {
        val norm = normalizeNumber(raw)
        return if (norm.isNotBlank()) norm else raw.trim().uppercase()
    }

    fun resolveContactName(address: String, contacts: List<Contact>, precomputedMap: Map<String, String>? = null): String? {
        val norm = normalizeNumber(address)
        if (norm.isNotBlank()) {
            if (precomputedMap != null) {
                precomputedMap[norm]?.let { return it }
            } else if (contacts.isNotEmpty()) {
                val match = contacts.find { c ->
                    c.numbers.any { num -> normalizeNumber(num) == norm }
                }
                if (match != null && match.name.isNotBlank()) return match.name
            }
        }

        // Check in-memory cache before hitting content resolver
        phoneLookupCache[address]?.let { return it.ifBlank { null } }

        // Non-phone sender IDs (alphanumeric like VM-HDFCBK) won't be in PhoneLookup
        val digitsOnly = extractDigits(address)
        if (digitsOnly.length < 7) {
            phoneLookupCache[address] = ""
            return null
        }

        // Direct PhoneLookup query to Android Contacts Provider
        try {
            val uri = android.net.Uri.withAppendedPath(
                android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(address)
            )
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) {
                            phoneLookupCache[address] = name
                            return name
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // Ignored
        }
        phoneLookupCache[address] = ""
        return null
    }

    // In-memory cache for instantly showing recently sent messages across screens
    private val recentSentMessages = ConcurrentHashMap<String, MutableList<SmsMessageItem>>()

    fun addSentMessage(item: SmsMessageItem) {
        val norm = normalizeNumber(item.address)
        val key = if (norm.isNotBlank()) norm else item.address.trim()
        val list = recentSentMessages.getOrPut(key) { mutableListOf() }
        synchronized(list) {
            list.add(item)
        }
    }

    fun getRecentSentMessages(address: String): List<SmsMessageItem> {
        val norm = normalizeNumber(address)
        val key = if (norm.isNotBlank()) norm else address.trim()
        val list = recentSentMessages[key] ?: return emptyList()
        return synchronized(list) { list.toList() }
    }

    suspend fun loadThreads(contacts: List<Contact>, forceRefresh: Boolean = false) = withContext(Dispatchers.IO) {
        val contactLookupMap = HashMap<String, String>()
        for (c in contacts) {
            if (c.name.isNotBlank()) {
                for (num in c.numbers) {
                    val norm = normalizeNumber(num)
                    if (norm.isNotBlank() && !contactLookupMap.containsKey(norm)) {
                        contactLookupMap[norm] = c.name
                    }
                }
            }
        }

        if (!forceRefresh && isLoaded && _threads.value.isNotEmpty()) {
            if (contactLookupMap.isNotEmpty()) {
                val updated = _threads.value.map { th ->
                    if (th.contactName.isNullOrBlank()) {
                        val resolved = contactLookupMap[th.normalizedNumber]
                        if (resolved != null) th.copy(contactName = resolved) else th
                    } else th
                }
                _threads.value = updated
            }
            return@withContext
        }

        if (isSyncingThreads && !forceRefresh) {
            return@withContext
        }
        isSyncingThreads = true

        fun parseCursor(cursor: Cursor?, targetMap: LinkedHashMap<String, MutableList<SmsMessageItem>>) {
            cursor?.use {
                val idIdx = it.getColumnIndex("_id")
                val addrIdx = it.getColumnIndex("address")
                val bodyIdx = it.getColumnIndex("body")
                val dateIdx = it.getColumnIndex("date")
                val typeIdx = it.getColumnIndex("type")
                val readIdx = it.getColumnIndex("read")
                val statusIdx = it.getColumnIndex("status")

                while (it.moveToNext()) {
                    val addr = if (addrIdx >= 0) it.getString(addrIdx) ?: "" else ""
                    val key = getThreadKey(addr)
                    if (key.isNotBlank()) {
                        val id = if (idIdx >= 0) it.getLong(idIdx) else 0L
                        val body = if (bodyIdx >= 0) it.getString(bodyIdx) ?: "" else ""
                        val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                        val type = if (typeIdx >= 0) it.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                        val read = if (readIdx >= 0) it.getInt(readIdx) == 1 else true
                        val status = if (statusIdx >= 0) it.getInt(statusIdx) else -1

                        val isOut = type == Telephony.Sms.MESSAGE_TYPE_SENT || type == Telephony.Sms.MESSAGE_TYPE_OUTBOX
                        val isDelivered = status == 0

                        targetMap.getOrPut(key) { mutableListOf() }.add(
                            SmsMessageItem(
                                id = id,
                                address = addr,
                                body = body,
                                timestamp = date,
                                isOutgoing = isOut,
                                isRead = read,
                                status = status,
                                isDelivered = isDelivered
                            )
                        )
                    }
                }
            }
        }

        fun buildThreadList(map: LinkedHashMap<String, MutableList<SmsMessageItem>>): List<MessageThread> {
            return map.map { (key, items) ->
                val latest = items.first()
                val resolvedName = contactLookupMap[key] ?: resolveContactName(latest.address, contacts, contactLookupMap)
                val unreadCount = items.count { !it.isRead && !it.isOutgoing }

                MessageThread(
                    normalizedNumber = key,
                    displayAddress = latest.address,
                    contactName = resolvedName,
                    latestBody = latest.body,
                    latestTimestamp = latest.timestamp,
                    unreadCount = unreadCount,
                    threadIds = emptyList(),
                    isOutgoing = latest.isOutgoing,
                    isDelivered = latest.isDelivered
                )
            }.sortedByDescending { it.latestTimestamp }
        }

        try {
            // Stage 1: Fast lazy load messages from past 3 days first
            val threeDaysAgo = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000L
            val fastMap = LinkedHashMap<String, MutableList<SmsMessageItem>>()
            val fastCursor: Cursor? = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "type", "read", "status"),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(threeDaysAgo.toString()),
                "date DESC"
            )
            parseCursor(fastCursor, fastMap)
            val fastList = buildThreadList(fastMap)
            if (fastList.isNotEmpty()) {
                _threads.value = fastList
            }

            // Stage 2: Load full threads in background
            val fullMap = LinkedHashMap<String, MutableList<SmsMessageItem>>()
            val fullCursor: Cursor? = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "type", "read", "status"),
                null,
                null,
                "date DESC"
            )
            parseCursor(fullCursor, fullMap)
            _threads.value = buildThreadList(fullMap)
            isLoaded = true
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            isSyncingThreads = false
        }
    }

    suspend fun markThreadAsRead(displayAddress: String) = withContext(Dispatchers.IO) {
        val norm = normalizeNumber(displayAddress)
        try {
            val values = ContentValues().apply {
                put("read", 1)
                put("seen", 1)
            }
            context.contentResolver.update(
                Telephony.Sms.CONTENT_URI,
                values,
                "read = 0 AND (address = ? OR address LIKE ?)",
                arrayOf(displayAddress, "%$norm")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
        _threads.value = _threads.value.map { th ->
            if (th.normalizedNumber == norm || th.displayAddress == displayAddress) {
                th.copy(unreadCount = 0)
            } else th
        }
    }

    fun updateThreadOptimistic(address: String, body: String, contactName: String?) {
        val norm = normalizeNumber(address)
        val current = _threads.value.toMutableList()
        val existingIndex = current.indexOfFirst { it.normalizedNumber == norm }
        val updatedThread = MessageThread(
            normalizedNumber = norm,
            displayAddress = address,
            contactName = contactName,
            latestBody = body,
            latestTimestamp = System.currentTimeMillis(),
            unreadCount = 0,
            threadIds = emptyList(),
            isOutgoing = true,
            isDelivered = false
        )
        if (existingIndex >= 0) {
            current.removeAt(existingIndex)
        }
        current.add(0, updatedThread)
        _threads.value = current
    }

    fun notifyNewIncomingMessage(sender: String, body: String, timestamp: Long) {
        val norm = normalizeNumber(sender)
        val contactName = resolveContactName(sender, emptyList())
        val current = _threads.value.toMutableList()
        val existingIndex = current.indexOfFirst { it.normalizedNumber == norm || it.displayAddress == sender }
        val unread = if (existingIndex >= 0) current[existingIndex].unreadCount + 1 else 1
        val threadIds = if (existingIndex >= 0) current[existingIndex].threadIds else emptyList()
        val updatedThread = MessageThread(
            normalizedNumber = norm,
            displayAddress = sender,
            contactName = contactName ?: if (existingIndex >= 0) current[existingIndex].contactName else null,
            latestBody = body,
            latestTimestamp = timestamp,
            unreadCount = unread,
            threadIds = threadIds,
            isOutgoing = false,
            isDelivered = true
        )
        if (existingIndex >= 0) {
            current.removeAt(existingIndex)
        }
        current.add(0, updatedThread)
        _threads.value = current
    }

    suspend fun deleteThread(displayAddress: String) = withContext(Dispatchers.IO) {
        val norm = normalizeNumber(displayAddress)
        try {
            context.contentResolver.delete(
                Telephony.Sms.CONTENT_URI,
                "address = ? OR address LIKE ?",
                arrayOf(displayAddress, "%$norm")
            )
            _threads.value = _threads.value.filter { it.displayAddress != displayAddress && it.normalizedNumber != norm }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun deleteMessage(messageId: Long) = withContext(Dispatchers.IO) {
        try {
            val uri = android.net.Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, messageId.toString())
            context.contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
