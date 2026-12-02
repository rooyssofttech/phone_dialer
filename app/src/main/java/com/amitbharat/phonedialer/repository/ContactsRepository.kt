package com.amitbharat.phonedialer.repository

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Bundle
import android.provider.ContactsContract
import com.amitbharat.phonedialer.database.AppDatabase
import com.amitbharat.phonedialer.database.entity.ContactEntity
import com.amitbharat.phonedialer.model.Contact
import com.amitbharat.phonedialer.utils.PreferencesManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class ContactsRepository(private val context: Context) {

    private val db = AppDatabase.getInstance(context)
    private val contactDao = db.contactDao()
    private val gson = Gson()
    private val type = object : TypeToken<List<String>>() {}.type

    companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        const val ALL_GMAIL_ACCOUNTS = "ALL_GMAIL"

        @Volatile
        private var cachedContacts: List<Contact>? = null
        @Volatile
        private var lastFetchTime: Long = 0L

        private val _contactsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<Contact>>(emptyList())
        private val _selectedAccountFlow = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        val selectedAccountFlow: kotlinx.coroutines.flow.StateFlow<String?> = _selectedAccountFlow

        fun getCachedContacts(): List<Contact> = cachedContacts ?: emptyList()

        fun updateCachedContacts(contacts: List<Contact>) {
            cachedContacts = contacts
            lastFetchTime = System.currentTimeMillis()
            _contactsFlow.value = contacts
        }

        private fun encodeNumbers(numbers: List<String>): String = numbers.joinToString(";")

        private fun extractDigitsAndPlus(raw: String): String {
            val len = raw.length
            val sb = StringBuilder(len)
            for (i in 0 until len) {
                val c = raw[i]
                if (c in '0'..'9' || c == '+') sb.append(c)
            }
            return sb.toString()
        }
    }

    private fun decodeNumbers(str: String): List<String> {
        if (str.isBlank()) return emptyList()
        if (str.startsWith("[")) {
            return try {
                gson.fromJson<List<String>>(str, type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        }
        return str.split(";").filter { it.isNotBlank() }
    }

    fun getCachedContacts(): List<Contact> = cachedContacts ?: emptyList()

    private fun deduplicateContacts(contacts: List<Contact>): List<Contact> {
        val seenIds = HashSet<Long>(contacts.size)
        val result = ArrayList<Contact>(contacts.size)
        for (i in contacts.indices) {
            val c = contacts[i]
            val validNumbers = c.numbers.filter { num ->
                var digitCount = 0
                for (j in 0 until num.length) {
                    if (num[j] in '0'..'9') digitCount++
                }
                digitCount >= 3
            }.distinct()
            if (validNumbers.isEmpty()) continue
            if (c.id > 0) {
                if (seenIds.add(c.id)) {
                    result.add(c.copy(numbers = validNumbers))
                }
            } else {
                result.add(c.copy(numbers = validNumbers))
            }
        }
        result.sortBy { it.name.lowercase() }
        return result
    }

    fun getAllContacts(forceRefresh: Boolean = false): Flow<List<Contact>> = flow {
        val now = System.currentTimeMillis()
        val cached = cachedContacts
        if (!cached.isNullOrEmpty()) {
            emit(cached)
            if (!forceRefresh && (now - lastFetchTime < 60_000)) {
                _contactsFlow.collect { updatedList ->
                    if (updatedList.isNotEmpty()) emit(updatedList)
                }
                return@flow
            }
        } else {
            // Instant load from Room database for 0ms initial UI display
            try {
                val roomList = contactDao.getAllContactsDirect()
                if (roomList.isNotEmpty()) {
                    val roomContacts = deduplicateContacts(roomList.map { it.toModel() })
                    updateCachedContacts(roomContacts)
                    emit(roomContacts)
                }
            } catch (ignored: Exception) {}
        }

        // Asynchronously fetch fresh device contacts from content provider
        val deviceContacts = deduplicateContacts(fetchDeviceContactsDirectly(onlyStarred = false))
        updateCachedContacts(deviceContacts)
        emit(deviceContacts)

        // Save fresh contacts to Room in background for next instant 0ms launch
        try {
            val entities = deviceContacts.map { c ->
                ContactEntity(
                    id = if (c.id > 0) c.id else 0,
                    name = c.name,
                    numbersJson = encodeNumbers(c.numbers),
                    photoUri = c.photoUri,
                    isFavorite = c.isFavorite
                )
            }
            contactDao.deleteAllContacts()
            contactDao.insertContacts(entities)
        } catch (ignored: Exception) {}

        // Asynchronously refresh WhatsApp contacts map in background without blocking
        try {
            com.amitbharat.phonedialer.utils.WhatsAppHelper.refreshWhatsAppContacts(context)
        } catch (e: Exception) {}

        _contactsFlow.collect { updatedList ->
            if (updatedList.isNotEmpty()) emit(updatedList)
        }
    }.flowOn(Dispatchers.IO)

    fun getFavoriteContacts(): Flow<List<Contact>> = flow {
        val favorites = deduplicateContacts(fetchDeviceContactsDirectly(onlyStarred = true))
        emit(favorites)

        contactDao.getFavoriteContacts().map { list ->
            if (list.isNotEmpty()) deduplicateContacts(list.map { it.toModel() }) else favorites
        }.collect {
            emit(deduplicateContacts(it))
        }
    }.flowOn(Dispatchers.IO)

    fun getGoogleAccounts(): List<String> {
        val accounts = LinkedHashSet<String>()
        try {
            val am = AccountManager.get(context)
            am.getAccountsByType(GOOGLE_ACCOUNT_TYPE).forEach { acc ->
                if (acc.name.isNotBlank()) accounts.add(acc.name.trim())
            }
        } catch (_: Exception) {}

        // Also discover Google accounts from RawContacts in case AccountManager permission is restricted
        try {
            context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts.ACCOUNT_NAME),
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(GOOGLE_ACCOUNT_TYPE),
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)
                while (cursor.moveToNext()) {
                    val name = if (idx >= 0) cursor.getString(idx) else null
                    if (!name.isNullOrBlank()) accounts.add(name.trim())
                }
            }
        } catch (_: Exception) {}

        return accounts.toList()
    }

    fun resolveActiveGoogleAccount(): String? {
        val prefs = PreferencesManager.getInstance(context)
        val accounts = getGoogleAccounts()
        val saved = prefs.getSelectedGoogleAccount()
        if (saved == ALL_GMAIL_ACCOUNTS) {
            _selectedAccountFlow.value = ALL_GMAIL_ACCOUNTS
            return ALL_GMAIL_ACCOUNTS
        }
        if (!saved.isNullOrBlank() && accounts.contains(saved)) {
            _selectedAccountFlow.value = saved
            return saved
        }
        if (accounts.isEmpty()) {
            _selectedAccountFlow.value = null
            return null
        }

        // Pick the Gmail account that holds the most contacts by default
        var bestAccount = accounts.first()
        var bestCount = -1
        try {
            val counts = HashMap<String, Int>()
            context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts.ACCOUNT_NAME),
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(GOOGLE_ACCOUNT_TYPE),
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)
                while (cursor.moveToNext()) {
                    val accName = if (idx >= 0) cursor.getString(idx) else null
                    if (!accName.isNullOrBlank()) {
                        counts[accName] = (counts[accName] ?: 0) + 1
                    }
                }
            }
            for (acc in accounts) {
                val c = counts[acc] ?: 0
                if (c > bestCount) {
                    bestCount = c
                    bestAccount = acc
                }
            }
        } catch (_: Exception) {}

        prefs.setSelectedGoogleAccount(bestAccount)
        _selectedAccountFlow.value = bestAccount
        return bestAccount
    }

    fun requestGoogleContactSync(accountEmail: String? = resolveActiveGoogleAccount()) {
        try {
            val accountsToSync = if (accountEmail.isNullOrBlank() || accountEmail == ALL_GMAIL_ACCOUNTS) {
                getGoogleAccounts()
            } else {
                listOf(accountEmail)
            }
            val extras = Bundle().apply {
                putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
            }
            for (email in accountsToSync) {
                val account = Account(email, GOOGLE_ACCOUNT_TYPE)
                ContentResolver.setSyncAutomatically(account, ContactsContract.AUTHORITY, true)
                ContentResolver.requestSync(account, ContactsContract.AUTHORITY, extras)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun setSelectedGoogleAccountAndSync(accountOrAll: String) = withContext(Dispatchers.IO) {
        PreferencesManager.getInstance(context).setSelectedGoogleAccount(accountOrAll)
        _selectedAccountFlow.value = accountOrAll
        requestGoogleContactSync(accountOrAll)
        syncDeviceContacts()
    }

    suspend fun enrichContactDetails(contact: Contact): Contact = withContext(Dispatchers.IO) {
        if (contact.id <= 0) return@withContext contact
        var email = contact.email
        var company = contact.company
        var notes = contact.notes
        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA4
                ),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contact.id.toString()),
                null
            )?.use { cursor ->
                val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                val d1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                while (cursor.moveToNext()) {
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else continue
                    val d1 = if (d1Idx >= 0) cursor.getString(d1Idx) else null
                    when (mime) {
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (email.isNullOrBlank() && !d1.isNullOrBlank()) email = d1
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (company.isNullOrBlank() && !d1.isNullOrBlank()) company = d1
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (notes.isNullOrBlank() && !d1.isNullOrBlank()) notes = d1
                    }
                }
            }
        } catch (_: Exception) {}
        contact.copy(email = email, company = company, notes = notes)
    }

    private fun findRawContactId(contactId: Long, preferredAccount: String?): Long? {
        if (contactId <= 0) return null
        var fallbackRawId: Long? = null
        try {
            context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.RawContacts._ID,
                    ContactsContract.RawContacts.ACCOUNT_TYPE,
                    ContactsContract.RawContacts.ACCOUNT_NAME
                ),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId.toString()),
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.RawContacts._ID)
                val typeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                val nameIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)
                while (cursor.moveToNext()) {
                    val rawId = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val type = if (typeIdx >= 0) cursor.getString(typeIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    if (type == GOOGLE_ACCOUNT_TYPE && (preferredAccount == null || name == preferredAccount)) {
                        return rawId
                    }
                    if (fallbackRawId == null) fallbackRawId = rawId
                }
            }
        } catch (_: Exception) {}
        return fallbackRawId
    }

    suspend fun addContact(contact: Contact, targetGoogleAccount: String? = null): Long = withContext(Dispatchers.IO) {
        val accountEmail = targetGoogleAccount?.takeIf { it.isNotBlank() && it != ALL_GMAIL_ACCOUNTS }
            ?: resolveActiveGoogleAccount()?.takeIf { it != ALL_GMAIL_ACCOUNTS }
            ?: getGoogleAccounts().firstOrNull()

        var newContactId = 0L
        try {
            val ops = ArrayList<ContentProviderOperation>()
            val rawOp = ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            if (!accountEmail.isNullOrBlank()) {
                rawOp.withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, GOOGLE_ACCOUNT_TYPE)
                rawOp.withValue(ContactsContract.RawContacts.ACCOUNT_NAME, accountEmail)
            } else {
                rawOp.withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?)
                rawOp.withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null as String?)
            }
            rawOp.withValue(ContactsContract.RawContacts.STARRED, if (contact.isFavorite) 1 else 0)
            ops.add(rawOp.build())

            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.name)
                    .build()
            )

            contact.numbers.forEachIndexed { idx, num ->
                if (num.isNotBlank()) {
                    ops.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, num.trim())
                            .withValue(
                                ContactsContract.CommonDataKinds.Phone.TYPE,
                                if (idx == 0) ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE else ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                            )
                            .build()
                    )
                }
            }

            if (!contact.email.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, contact.email.trim())
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                        .build()
                )
            }

            if (!contact.company.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, contact.company.trim())
                        .withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK)
                        .build()
                )
            }

            if (!contact.notes.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Note.NOTE, contact.notes.trim())
                        .build()
                )
            }

            val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            val rawUri = results.firstOrNull()?.uri
            if (rawUri != null) {
                val rawId = ContentUris.parseId(rawUri)
                context.contentResolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(ContactsContract.RawContacts.CONTACT_ID),
                    "${ContactsContract.RawContacts._ID} = ?",
                    arrayOf(rawId.toString()),
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        newContactId = c.getLong(0)
                    }
                }
            }
            if (!accountEmail.isNullOrBlank()) {
                requestGoogleContactSync(accountEmail)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val savedId = if (newContactId > 0) newContactId else 0L
        val entity = ContactEntity(
            id = savedId,
            name = contact.name,
            numbersJson = encodeNumbers(contact.numbers),
            photoUri = contact.photoUri,
            email = contact.email,
            isFavorite = contact.isFavorite,
            notes = contact.notes,
            company = contact.company
        )
        val rowId = contactDao.insertContact(entity)
        syncDeviceContacts()
        if (savedId > 0) savedId else rowId
    }

    suspend fun updateContact(contact: Contact, targetGoogleAccount: String? = null) = withContext(Dispatchers.IO) {
        val accountEmail = targetGoogleAccount?.takeIf { it.isNotBlank() && it != ALL_GMAIL_ACCOUNTS }
            ?: resolveActiveGoogleAccount()?.takeIf { it != ALL_GMAIL_ACCOUNTS }
            ?: getGoogleAccounts().firstOrNull()

        val rawContactId = findRawContactId(contact.id, accountEmail)
        if (rawContactId == null) {
            addContact(contact, accountEmail)
            return@withContext
        }

        try {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newUpdate(ContactsContract.RawContacts.CONTENT_URI)
                    .withSelection("${ContactsContract.RawContacts._ID} = ?", arrayOf(rawContactId.toString()))
                    .withValue(ContactsContract.RawContacts.STARRED, if (contact.isFavorite) 1 else 0)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newUpdate(ContactsContract.Contacts.CONTENT_URI)
                    .withSelection("${ContactsContract.Contacts._ID} = ?", arrayOf(contact.id.toString()))
                    .withValue(ContactsContract.Contacts.STARRED, if (contact.isFavorite) 1 else 0)
                    .build()
            )

            // Replace StructuredName, Phone, Email, Organization, Note on this raw contact
            val dataTypesToReplace = listOf(
                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
            )
            for (mime in dataTypesToReplace) {
                ops.add(
                    ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                        .withSelection(
                            "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                            arrayOf(rawContactId.toString(), mime)
                        )
                        .build()
                )
            }

            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.name)
                    .build()
            )

            contact.numbers.forEachIndexed { idx, num ->
                if (num.isNotBlank()) {
                    ops.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, num.trim())
                            .withValue(
                                ContactsContract.CommonDataKinds.Phone.TYPE,
                                if (idx == 0) ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE else ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                            )
                            .build()
                    )
                }
            }

            if (!contact.email.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, contact.email.trim())
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                        .build()
                )
            }

            if (!contact.company.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, contact.company.trim())
                        .withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK)
                        .build()
                )
            }

            if (!contact.notes.isNullOrBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Note.NOTE, contact.notes.trim())
                        .build()
                )
            }

            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            if (!accountEmail.isNullOrBlank()) {
                requestGoogleContactSync(accountEmail)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val entity = ContactEntity(
            id = contact.id,
            name = contact.name,
            numbersJson = encodeNumbers(contact.numbers),
            photoUri = contact.photoUri,
            email = contact.email,
            isFavorite = contact.isFavorite,
            notes = contact.notes,
            company = contact.company
        )
        contactDao.insertContact(entity)
        syncDeviceContacts()
    }

    suspend fun deleteContact(contact: Contact) {
        val entity = ContactEntity(
            id = contact.id,
            name = contact.name,
            numbersJson = encodeNumbers(contact.numbers),
            photoUri = contact.photoUri,
            email = contact.email,
            isFavorite = contact.isFavorite
        )
        contactDao.deleteContact(entity)
    }

    fun fetchDeviceContactsDirectly(onlyStarred: Boolean = false): List<Contact> {
        val result = mutableListOf<Contact>()
        try {
            val resolver = context.contentResolver
            val activeGoogleAccount = resolveActiveGoogleAccount()
            val googleAccounts = getGoogleAccounts()

            // Filter contacts to the selected Gmail account (or all Gmail accounts when ALL_GMAIL_ACCOUNTS is active)
            val allowedGoogleContactIds: HashSet<Long>? = if (googleAccounts.isNotEmpty()) {
                val ids = HashSet<Long>()
                val rawSel = if (!activeGoogleAccount.isNullOrBlank() && activeGoogleAccount != ALL_GMAIL_ACCOUNTS) {
                    "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.DELETED} = 0"
                } else {
                    "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.DELETED} = 0"
                }
                val rawArgs = if (!activeGoogleAccount.isNullOrBlank() && activeGoogleAccount != ALL_GMAIL_ACCOUNTS) {
                    arrayOf(GOOGLE_ACCOUNT_TYPE, activeGoogleAccount)
                } else {
                    arrayOf(GOOGLE_ACCOUNT_TYPE)
                }
                resolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(ContactsContract.RawContacts.CONTACT_ID),
                    rawSel,
                    rawArgs,
                    null
                )?.use { rc ->
                    val cidIdx = rc.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
                    while (rc.moveToNext()) {
                        val cid = if (cidIdx >= 0) rc.getLong(cidIdx) else 0L
                        if (cid > 0) ids.add(cid)
                    }
                }
                ids
            } else {
                null
            }

            val selection = if (onlyStarred) "${ContactsContract.CommonDataKinds.Phone.STARRED} = 1" else null
            val cursor = resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                ),
                selection,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )

            cursor?.use {
                val contactMap = LinkedHashMap<Long, MutableList<String>>()
                val photoMap = HashMap<Long, String?>()
                val starMap = HashMap<Long, Boolean>()
                val displayNameMap = HashMap<Long, String>()

                val idIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
                val starIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)

                while (it.moveToNext()) {
                    val contactId = if (idIdx >= 0) it.getLong(idIdx) else 0L
                    if (contactId <= 0) continue
                    if (allowedGoogleContactIds != null && !allowedGoogleContactIds.contains(contactId)) continue

                    val rawName = if (nameIdx >= 0) it.getString(nameIdx) else null
                    val name = if (!rawName.isNullOrBlank()) rawName.trim() else "Unknown"
                    val number = if (numIdx >= 0) it.getString(numIdx)?.trim() ?: "" else ""
                    val photo = if (photoIdx >= 0) it.getString(photoIdx) else null
                    val isStarred = if (starIdx >= 0) it.getInt(starIdx) == 1 else false

                    var digitCount = 0
                    for (k in 0 until number.length) {
                        if (number[k] in '0'..'9') digitCount++
                    }
                    if (number.isNotBlank() && digitCount >= 3) {
                        contactMap.getOrPut(contactId) { mutableListOf() }.add(number)
                        displayNameMap[contactId] = name
                        if (photo != null && photoMap[contactId] == null) photoMap[contactId] = photo
                        if (isStarred) starMap[contactId] = true
                    }
                }

                contactMap.forEach { (cid, numbers) ->
                    val displayName = displayNameMap[cid] ?: "Unknown"
                    result.add(
                        Contact(
                            id = cid,
                            name = displayName,
                            numbers = numbers.distinct(),
                            photoUri = photoMap[cid],
                            isFavorite = starMap[cid] ?: false
                        )
                    )
                }
                result.sortBy { it.name.lowercase() }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return result
    }

    suspend fun syncDeviceContacts() = withContext(Dispatchers.IO) {
        val contacts = deduplicateContacts(fetchDeviceContactsDirectly())
        updateCachedContacts(contacts)
        val entities = contacts.map { c ->
            ContactEntity(
                id = if (c.id > 0) c.id else 0,
                name = c.name,
                numbersJson = encodeNumbers(c.numbers),
                photoUri = c.photoUri,
                isFavorite = c.isFavorite
            )
        }
        contactDao.deleteAllContacts()
        contactDao.insertContacts(entities)
    }

    private fun ContactEntity.toModel(): Contact {
        val numbers: List<String> = decodeNumbers(numbersJson)
        return Contact(
            id = id,
            name = name,
            numbers = numbers,
            photoUri = photoUri,
            email = email,
            isFavorite = isFavorite,
            notes = notes,
            company = company
        )
    }
}
