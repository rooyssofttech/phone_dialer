package com.amitbharat.phonedialer.repository

import android.content.ContentResolver
import android.content.Context
import android.provider.CallLog
import android.provider.ContactsContract
import com.amitbharat.phonedialer.database.AppDatabase
import com.amitbharat.phonedialer.database.entity.CallLogEntity
import com.amitbharat.phonedialer.database.entity.SpeedDialEntity
import com.amitbharat.phonedialer.model.CallLogItem
import com.amitbharat.phonedialer.model.CallType
import com.amitbharat.phonedialer.model.SpeedDialItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

class CallLogRepository(private val context: Context) {

    private val db = AppDatabase.getInstance(context)
    private val callLogDao = db.callLogDao()
    private val speedDialDao = db.speedDialDao()

    companion object {
        @Volatile
        private var cachedCallLogs: List<CallLogItem>? = null
        @Volatile
        private var lastLogFetchTime: Long = 0L
        @Volatile
        private var cachedRecordingsMap: Map<String, String>? = null
        @Volatile
        private var lastRecordingsScanTime: Long = 0L
        @Volatile
        var currentDaysLimit: Int = 15
        @Volatile
        var hasMoreCallLogs: Boolean = true
            set(value) {
                field = value
                _hasMoreCallLogsFlow.value = value
            }
        @Volatile
        private var loadedRawOffset: Int = 0
        @Volatile
        private var isLoadingMore: Boolean = false
            set(value) {
                field = value
                _isLoadingMoreFlow.value = value
            }
        @Volatile
        private var isSyncingLogs: Boolean = false

        private val _hasMoreCallLogsFlow = kotlinx.coroutines.flow.MutableStateFlow(true)
        val hasMoreCallLogsFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _hasMoreCallLogsFlow
        private val _isLoadingMoreFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        val isLoadingMoreFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isLoadingMoreFlow

        private const val INITIAL_PAGE_SIZE = 40
        private const val PAGE_BATCH_SIZE = 60

        private val _callLogsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<CallLogItem>>(emptyList())

        fun getCachedCallLogs(): List<CallLogItem> = cachedCallLogs ?: emptyList()

        fun updateCachedCallLogs(logs: List<CallLogItem>) {
            cachedCallLogs = logs
            lastLogFetchTime = System.currentTimeMillis()
            _callLogsFlow.value = logs
        }
    }

    fun getCachedCallLogs(): List<CallLogItem> = cachedCallLogs ?: emptyList()

    private fun extractDigits(raw: String): String {
        val len = raw.length
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            val c = raw[i]
            if (c in '0'..'9') sb.append(c)
        }
        return sb.toString()
    }

    private fun extractCleanNumber(raw: String): String {
        val len = raw.length
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            val c = raw[i]
            if (c in '0'..'9' || c == '+') sb.append(c)
        }
        return sb.toString()
    }

    private fun deduplicateLogs(logs: List<CallLogItem>): List<CallLogItem> {
        val seen = HashSet<String>(logs.size)
        val result = ArrayList<CallLogItem>(logs.size)
        for (i in logs.indices) {
            val item = logs[i]
            val digits = extractDigits(item.number)
            if (digits.length < 3) continue
            val cleanNum = extractCleanNumber(item.number)
            val key = "${cleanNum}_${item.timestamp}_${item.callType.name}_${item.duration}"
            if (seen.add(key)) {
                result.add(item)
            }
        }
        result.sortByDescending { it.timestamp }
        return result
    }

    fun getAllCallLogs(forceRefresh: Boolean = false): Flow<List<CallLogItem>> = flow {
        val now = System.currentTimeMillis()
        val cached = cachedCallLogs
        if (!cached.isNullOrEmpty()) {
            emit(cached)
            if (!forceRefresh && (now - lastLogFetchTime < 30_000)) {
                _callLogsFlow.collect { updatedList ->
                    if (updatedList.isNotEmpty()) emit(updatedList)
                }
                return@flow
            }
        } else {
            // Stage 1: Ultra-fast fetch of top 40 call logs (0ms perceived startup!)
            try {
                val (fastLogs, hasMore, rawConsumed) = fetchDeviceCallLogsPaged(limit = INITIAL_PAGE_SIZE, offset = 0, skipRecordings = true)
                val deduped = deduplicateLogs(fastLogs)
                loadedRawOffset = rawConsumed
                hasMoreCallLogs = hasMore
                if (deduped.isNotEmpty()) {
                    updateCachedCallLogs(deduped)
                    emit(deduped)
                }
            } catch (ignored: Exception) {}
        }

        // Stage 2: Refresh top page with recordings and merge with any already-loaded older logs
        val currentCached = cachedCallLogs
        if (currentCached.isNullOrEmpty() || (now - lastLogFetchTime >= 30_000)) {
            val (recentRaw, hasMore, rawConsumed) = fetchDeviceCallLogsPaged(limit = INITIAL_PAGE_SIZE, offset = 0, skipRecordings = false)
            val existing = cachedCallLogs ?: emptyList()
            val mergedLogs = if (existing.size > INITIAL_PAGE_SIZE) {
                deduplicateLogs(recentRaw + existing)
            } else {
                loadedRawOffset = rawConsumed
                hasMoreCallLogs = hasMore
                deduplicateLogs(recentRaw)
            }
            if (mergedLogs.isNotEmpty()) {
                updateCachedCallLogs(mergedLogs)
                emit(mergedLogs)
            }
        }

        _callLogsFlow.collect { updatedList ->
            if (updatedList.isNotEmpty()) {
                emit(updatedList)
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun loadMoreCallLogs(batchCount: Int = PAGE_BATCH_SIZE): List<CallLogItem> = withContext(Dispatchers.IO) {
        if (!hasMoreCallLogs || isLoadingMore) {
            return@withContext cachedCallLogs ?: emptyList()
        }
        isLoadingMore = true
        try {
            val existing = cachedCallLogs ?: emptyList()
            var offset = if (loadedRawOffset > 0) loadedRawOffset else existing.size
            var accum = existing
            var more = true
            var attempts = 0

            // Loop up to 3 pages if a page has duplicates so scrolling/clicking always yields visible older entries
            while (more && attempts < 3) {
                attempts++
                val (nextRaw, hasMore, rawConsumed) = fetchDeviceCallLogsPaged(limit = batchCount, offset = offset, skipRecordings = false)
                offset += rawConsumed
                loadedRawOffset = offset
                more = hasMore && rawConsumed > 0
                hasMoreCallLogs = more

                if (nextRaw.isNotEmpty()) {
                    val combined = deduplicateLogs(accum + nextRaw)
                    val grew = combined.size > accum.size
                    accum = combined
                    if (grew) break
                } else if (!more) {
                    break
                }
            }

            if (accum.size > existing.size) {
                updateCachedCallLogs(accum)
            }
            accum
        } finally {
            isLoadingMore = false
        }
    }

    suspend fun addCallLog(item: CallLogItem): Long = withContext(Dispatchers.IO) {
        val entity = CallLogEntity(
            number = item.number,
            name = item.name,
            callType = item.callType.name,
            timestamp = item.timestamp,
            duration = item.duration,
            simSlot = item.simSlot,
            recordingPath = item.recordingPath,
            notes = item.notes
        )
        callLogDao.insertCallLog(entity)
    }

    suspend fun deleteCallLog(id: Long) = withContext(Dispatchers.IO) {
        callLogDao.deleteCallLog(id)
    }

    suspend fun clearCallLogs() = withContext(Dispatchers.IO) {
        callLogDao.clearCallLogs()
    }

    private data class PagedLogsResult(
        val items: List<CallLogItem>,
        val hasMore: Boolean,
        val rawRowsConsumed: Int
    )

    private fun queryCallLogCursor(
        uri: android.net.Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        limit: Int?,
        offset: Int = 0
    ): Pair<android.database.Cursor?, Boolean> {
        val resolver = context.contentResolver
        val sortOrder = "${CallLog.Calls.DATE} DESC"
        if (limit != null) {
            try {
                // CallLogProvider natively supports ?limit=X&offset=Y URI query parameters
                val pagedUri = uri.buildUpon()
                    .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, (limit + 1).toString())
                    .appendQueryParameter(CallLog.Calls.OFFSET_PARAM_KEY, offset.toString())
                    .build()
                val c = resolver.query(pagedUri, projection, selection, selectionArgs, sortOrder)
                return Pair(c, true)
            } catch (_: Exception) {
                // Fall back to standard query + cursor offset skip if provider rejects limit/offset params
            }
        }
        val c = resolver.query(uri, projection, selection, selectionArgs, sortOrder)
        return Pair(c, false)
    }

    private fun fetchDeviceCallLogsPaged(
        limit: Int,
        offset: Int = 0,
        skipRecordings: Boolean = false
    ): PagedLogsResult {
        val result = mutableListOf<CallLogItem>()
        var hasMore = false
        var rawRowsRead = 0
        try {
            val savedIndex = getSavedContactIndex()
            val recordingsMap = if (skipRecordings) emptyMap() else getRecordingsMap()

            val extendedProjection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION,
                "cnap_name",
                "asserted_display_name"
            )
            val standardProjection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )

            val (cursor, usedSqlPaging) = try {
                queryCallLogCursor(CallLog.Calls.CONTENT_URI, extendedProjection, null, null, limit, offset)
            } catch (_: Exception) {
                queryCallLogCursor(CallLog.Calls.CONTENT_URI, standardProjection, null, null, limit, offset)
            }

            cursor?.use {
                if (!usedSqlPaging && offset > 0) {
                    if (!it.moveToPosition(offset - 1)) {
                        return PagedLogsResult(emptyList(), false, 0)
                    }
                }

                val idIdx = it.getColumnIndex(CallLog.Calls._ID)
                val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = it.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = it.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = it.getColumnIndex(CallLog.Calls.DURATION)
                val cnapIdx = it.getColumnIndex("cnap_name")
                val assertedIdx = it.getColumnIndex("asserted_display_name")

                class TempCallRecord(
                    val id: Long,
                    val number: String,
                    val cleanNum: String,
                    val last10: String,
                    val rawName: String?,
                    val cnapName: String?,
                    val assertedName: String?,
                    val callType: CallType,
                    val date: Long,
                    val duration: Long
                )

                val tempRecords = ArrayList<TempCallRecord>(limit)
                val discoveredGovtNames = HashMap<String, String>()

                while (it.moveToNext()) {
                    if (rawRowsRead >= limit) {
                        hasMore = true
                        break
                    }
                    rawRowsRead++
                    val number = if (numIdx >= 0) it.getString(numIdx) ?: "" else ""
                    if (number.isBlank()) continue
                    val digitsOnly = extractDigits(number)
                    if (digitsOnly.length < 3) continue
                    val cleanNum = extractCleanNumber(number)
                    val last10 = if (digitsOnly.length >= 10) digitsOnly.takeLast(10) else digitsOnly

                    val id = if (idIdx >= 0) it.getLong(idIdx) else 0L
                    val rawName = if (nameIdx >= 0) it.getString(nameIdx) else null
                    val cnapName = if (cnapIdx >= 0) it.getString(cnapIdx) else null
                    val assertedName = if (assertedIdx >= 0) it.getString(assertedIdx) else null
                    val rawType = if (typeIdx >= 0) it.getInt(typeIdx) else CallLog.Calls.OUTGOING_TYPE
                    val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                    val duration = if (durIdx >= 0) it.getLong(durIdx) else 0L

                    val callType = when (rawType) {
                        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                        CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                        CallLog.Calls.MISSED_TYPE -> CallType.MISSED
                        CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
                        CallLog.Calls.BLOCKED_TYPE -> CallType.BLOCKED
                        else -> null
                    } ?: continue

                    val candGovtName = listOfNotNull(cnapName, assertedName, rawName).firstOrNull { cand ->
                        val trimmed = cand.trim()
                        trimmed.isNotBlank() &&
                            trimmed != number &&
                            trimmed != cleanNum &&
                            !trimmed.equals("Unknown", ignoreCase = true) &&
                            !trimmed.equals("Private Number", ignoreCase = true) &&
                            !trimmed.equals("Private", ignoreCase = true)
                    }?.trim()

                    if (!candGovtName.isNullOrBlank()) {
                        if (cleanNum.isNotBlank()) discoveredGovtNames[cleanNum] = candGovtName
                        if (last10.isNotBlank()) discoveredGovtNames[last10] = candGovtName
                        CallerIdResolver.cacheCallerId(context, cleanNum, candGovtName)
                        if (last10.isNotBlank()) CallerIdResolver.cacheCallerId(context, last10, candGovtName)
                    }

                    tempRecords.add(
                        TempCallRecord(id, number, cleanNum, last10, rawName, cnapName, assertedName, callType, date, duration)
                    )
                }

                for (record in tempRecords) {
                    val cleanNum = record.cleanNum
                    val last10 = record.last10
                    val number = record.number
                    val savedName = savedIndex.nameMap[cleanNum] ?: if (last10.isNotBlank()) savedIndex.nameMap[last10] else null
                    val isSaved = savedName != null || savedIndex.exactSet.contains(cleanNum) ||
                        (last10.isNotBlank() && savedIndex.last10Set.contains(last10))

                    val resolvedName = if (isSaved) {
                        savedName ?: record.rawName
                    } else {
                        val govtName = discoveredGovtNames[cleanNum]
                            ?: (if (last10.isNotBlank()) discoveredGovtNames[last10] else null)
                            ?: listOfNotNull(record.cnapName, record.assertedName, record.rawName).firstOrNull { cand ->
                                val trimmed = cand.trim()
                                trimmed.isNotBlank() &&
                                    trimmed != number &&
                                    trimmed != cleanNum &&
                                    !trimmed.equals("Unknown", ignoreCase = true) &&
                                    !trimmed.equals("Private Number", ignoreCase = true) &&
                                    !trimmed.equals("Private", ignoreCase = true)
                            }?.trim()
                        govtName ?: CallerIdResolver.lookupTruecaller(context, cleanNum, last10)
                    }

                    val recordingPath = recordingsMap[cleanNum]
                    result.add(
                        CallLogItem(
                            id = record.id,
                            number = number,
                            name = if (!resolvedName.isNullOrBlank()) resolvedName else null,
                            callType = record.callType,
                            timestamp = record.date,
                            duration = record.duration,
                            simSlot = 0,
                            recordingPath = recordingPath,
                            isSavedContact = isSaved
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return PagedLogsResult(result, hasMore, rawRowsRead)
    }

    data class NumberCallLogsPage(
        val items: List<CallLogItem>,
        val hasMore: Boolean,
        val rawRowsConsumed: Int
    )

    suspend fun fetchCallLogsForNumber(
        number: String,
        limit: Int = 15,
        offset: Int = 0
    ): NumberCallLogsPage = withContext(Dispatchers.IO) {
        val result = mutableListOf<CallLogItem>()
        var hasMore = false
        var rawRead = 0
        try {
            val digits = extractDigits(number)
            val last10 = if (digits.length >= 10) digits.takeLast(10) else digits
            if (digits.isBlank()) return@withContext NumberCallLogsPage(emptyList(), false, 0)

            val savedIndex = getSavedContactIndex()
            val projection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )

            val filterUri = android.net.Uri.withAppendedPath(
                CallLog.Calls.CONTENT_FILTER_URI,
                android.net.Uri.encode(if (last10.length >= 7) last10 else number)
            )

            val (cursor, usedSqlPaging) = try {
                queryCallLogCursor(filterUri, projection, null, null, limit, offset)
            } catch (_: Exception) {
                queryCallLogCursor(
                    CallLog.Calls.CONTENT_URI,
                    projection,
                    "${CallLog.Calls.NUMBER} LIKE ?",
                    arrayOf("%$last10"),
                    limit,
                    offset
                )
            }

            cursor?.use {
                if (!usedSqlPaging && offset > 0) {
                    if (!it.moveToPosition(offset - 1)) {
                        return@withContext NumberCallLogsPage(emptyList(), false, 0)
                    }
                }
                val idIdx = it.getColumnIndex(CallLog.Calls._ID)
                val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = it.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = it.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = it.getColumnIndex(CallLog.Calls.DURATION)

                while (it.moveToNext()) {
                    if (rawRead >= limit) {
                        hasMore = true
                        break
                    }
                    rawRead++
                    val rowNum = if (numIdx >= 0) it.getString(numIdx) ?: "" else ""
                    val cleanNum = extractCleanNumber(rowNum)
                    val rowDigits = extractDigits(rowNum)
                    val rowL10 = if (rowDigits.length >= 10) rowDigits.takeLast(10) else rowDigits
                    val id = if (idIdx >= 0) it.getLong(idIdx) else 0L
                    val rawName = if (nameIdx >= 0) it.getString(nameIdx) else null
                    val rawType = if (typeIdx >= 0) it.getInt(typeIdx) else CallLog.Calls.OUTGOING_TYPE
                    val date = if (dateIdx >= 0) it.getLong(dateIdx) else 0L
                    val duration = if (durIdx >= 0) it.getLong(durIdx) else 0L
                    val callType = when (rawType) {
                        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                        CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                        CallLog.Calls.MISSED_TYPE -> CallType.MISSED
                        CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
                        CallLog.Calls.BLOCKED_TYPE -> CallType.BLOCKED
                        else -> null
                    } ?: continue

                    val savedName = savedIndex.nameMap[cleanNum] ?: savedIndex.nameMap[rowL10]
                    val isSaved = savedName != null || savedIndex.exactSet.contains(cleanNum) || savedIndex.last10Set.contains(rowL10)
                    result.add(
                        CallLogItem(
                            id = id,
                            number = rowNum,
                            name = savedName ?: rawName,
                            callType = callType,
                            timestamp = date,
                            duration = duration,
                            isSavedContact = isSaved
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        NumberCallLogsPage(result, hasMore, rawRead)
    }

    fun fetchDeviceCallLogsDirectly(
        daysLimit: Int? = null,
        maxCount: Int? = null,
        skipRecordings: Boolean = false
    ): List<CallLogItem> {
        val result = mutableListOf<CallLogItem>()
        try {
            // Build saved contact number indices and name map for O(1) instant lookup
            val savedIndex = getSavedContactIndex()

            // Skip file scanning during fast initial load
            val recordingsMap = if (skipRecordings || (maxCount != null && maxCount <= 50)) emptyMap() else getRecordingsMap()

            val resolver: ContentResolver = context.contentResolver
            val (selection, selectionArgs) = if (daysLimit != null) {
                val minDate = System.currentTimeMillis() - (daysLimit.toLong() * 24L * 60L * 60L * 1000L)
                Pair("${CallLog.Calls.DATE} >= ?", arrayOf(minDate.toString()))
            } else {
                Pair(null, null)
            }

            // Always use safe sort order without LIMIT keyword (LIMIT in sortOrder causes crashes on Android 10+)
            val sortOrder = "${CallLog.Calls.DATE} DESC"

            val extendedProjection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION,
                "cnap_name",
                "asserted_display_name"
            )

            val standardProjection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )

            val cursor = try {
                resolver.query(
                    CallLog.Calls.CONTENT_URI,
                    extendedProjection,
                    selection,
                    selectionArgs,
                    sortOrder
                )
            } catch (e: Exception) {
                resolver.query(
                    CallLog.Calls.CONTENT_URI,
                    standardProjection,
                    selection,
                    selectionArgs,
                    sortOrder
                )
            }

            cursor?.use {
                val idIdx = it.getColumnIndex(CallLog.Calls._ID)
                val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = it.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = it.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = it.getColumnIndex(CallLog.Calls.DURATION)
                val cnapIdx = it.getColumnIndex("cnap_name")
                val assertedIdx = it.getColumnIndex("asserted_display_name")

                class TempCallRecord(
                    val id: Long,
                    val number: String,
                    val cleanNum: String,
                    val last10: String,
                    val rawName: String?,
                    val cnapName: String?,
                    val assertedName: String?,
                    val callType: CallType,
                    val date: Long,
                    val duration: Long
                )

                val tempRecords = ArrayList<TempCallRecord>()
                val discoveredGovtNames = HashMap<String, String>()

                var reachedLimit = false
                while (it.moveToNext()) {
                    if (maxCount != null && tempRecords.size >= maxCount) {
                        reachedLimit = true
                        break
                    }
                    val number = if (numIdx >= 0) it.getString(numIdx) ?: "" else ""
                    if (number.isBlank()) continue

                    val digitsOnly = extractDigits(number)
                    if (digitsOnly.length < 3) continue

                    val cleanNum = extractCleanNumber(number)
                    val last10 = if (digitsOnly.length >= 10) digitsOnly.takeLast(10) else digitsOnly

                    val id = if (idIdx >= 0) it.getLong(idIdx) else 0L
                    val rawName = if (nameIdx >= 0) it.getString(nameIdx) else null
                    val cnapName = if (cnapIdx >= 0) it.getString(cnapIdx) else null
                    val assertedName = if (assertedIdx >= 0) it.getString(assertedIdx) else null
                    val rawType = if (typeIdx >= 0) it.getInt(typeIdx) else CallLog.Calls.OUTGOING_TYPE
                    val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                    val duration = if (durIdx >= 0) it.getLong(durIdx) else 0L

                    val callType = when (rawType) {
                        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                        CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                        CallLog.Calls.MISSED_TYPE -> CallType.MISSED
                        CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
                        CallLog.Calls.BLOCKED_TYPE -> CallType.BLOCKED
                        else -> null
                    }
                    if (callType == null) continue

                    // Check if CNAP or asserted name has a valid government / carrier name
                    val candGovtName = listOfNotNull(cnapName, assertedName, rawName).firstOrNull { cand ->
                        val trimmed = cand.trim()
                        trimmed.isNotBlank() &&
                        trimmed != number &&
                        trimmed != cleanNum &&
                        !trimmed.equals("Unknown", ignoreCase = true) &&
                        !trimmed.equals("Private Number", ignoreCase = true) &&
                        !trimmed.equals("Private", ignoreCase = true)
                    }?.trim()

                    if (!candGovtName.isNullOrBlank()) {
                        if (cleanNum.isNotBlank()) discoveredGovtNames[cleanNum] = candGovtName
                        if (last10.isNotBlank()) discoveredGovtNames[last10] = candGovtName
                        CallerIdResolver.cacheCallerId(context, cleanNum, candGovtName)
                        if (last10.isNotBlank()) CallerIdResolver.cacheCallerId(context, last10, candGovtName)
                    }

                    tempRecords.add(
                        TempCallRecord(
                            id = id,
                            number = number,
                            cleanNum = cleanNum,
                            last10 = last10,
                            rawName = rawName,
                            cnapName = cnapName,
                            assertedName = assertedName,
                            callType = callType,
                            date = date,
                            duration = duration
                        )
                    )
                }
                if (maxCount == null || maxCount >= 200) {
                    hasMoreCallLogs = reachedLimit
                }

                for (record in tempRecords) {
                    val cleanNum = record.cleanNum
                    val last10 = record.last10
                    val number = record.number

                    val savedName = savedIndex.nameMap[cleanNum] ?: if (last10.isNotBlank()) savedIndex.nameMap[last10] else null
                    val isSaved = savedName != null || savedIndex.exactSet.contains(cleanNum) || 
                                  (last10.isNotBlank() && savedIndex.last10Set.contains(last10))

                    // Priority Hierarchy:
                    // 1. Saved Contact: If saved in phonebook, ALWAYS use the saved name!
                    // 2. Unsaved:
                    //    a. Govt CNAP name (from row, discovered across other calls of same number, or cached)
                    //    b. Truecaller / Persistent caller ID
                    val resolvedName = if (isSaved) {
                        savedName ?: record.rawName
                    } else {
                        val govtName = discoveredGovtNames[cleanNum]
                            ?: (if (last10.isNotBlank()) discoveredGovtNames[last10] else null)
                            ?: listOfNotNull(record.cnapName, record.assertedName, record.rawName).firstOrNull { cand ->
                                val trimmed = cand.trim()
                                trimmed.isNotBlank() &&
                                trimmed != number &&
                                trimmed != cleanNum &&
                                !trimmed.equals("Unknown", ignoreCase = true) &&
                                !trimmed.equals("Private Number", ignoreCase = true) &&
                                !trimmed.equals("Private", ignoreCase = true)
                            }?.trim()

                        govtName ?: CallerIdResolver.lookupTruecaller(context, cleanNum, last10)
                    }

                    val recordingPath = recordingsMap[cleanNum]

                    result.add(
                        CallLogItem(
                            id = record.id,
                            number = number,
                            name = if (!resolvedName.isNullOrBlank()) resolvedName else null,
                            callType = record.callType,
                            timestamp = record.date,
                            duration = record.duration,
                            simSlot = 0,
                            recordingPath = recordingPath,
                            isSavedContact = isSaved
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return result
    }

    private data class SavedContactIndex(
        val exactSet: Set<String>,
        val last10Set: Set<String>,
        val nameMap: Map<String, String>
    )

    private fun getSavedContactIndex(): SavedContactIndex {
        val exactSet = HashSet<String>()
        val last10Set = HashSet<String>()
        val nameMap = HashMap<String, String>()

        // First check if cached contacts are already in memory to avoid querying ContactsProvider
        val cached = ContactsRepository.getCachedContacts()
        if (cached.isNotEmpty()) {
            for (contact in cached) {
                val cName = contact.name.trim()
                for (num in contact.numbers) {
                    val clean = extractCleanNumber(num)
                    val digits = extractDigits(num)
                    if (clean.isNotBlank()) {
                        exactSet.add(clean)
                        nameMap[clean] = cName
                    }
                    if (digits.length >= 10) {
                        val l10 = digits.takeLast(10)
                        last10Set.add(l10)
                        nameMap[l10] = cName
                    } else if (digits.isNotBlank()) {
                        last10Set.add(digits)
                        nameMap[digits] = cName
                    }
                }
            }
            return SavedContactIndex(exactSet, last10Set, nameMap)
        }

        try {
            val resolver = context.contentResolver
            val cursor = resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                ),
                null,
                null,
                null
            )
            cursor?.use {
                val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                while (it.moveToNext()) {
                    val raw = if (numIdx >= 0) it.getString(numIdx) ?: "" else ""
                    val cName = if (nameIdx >= 0) it.getString(nameIdx)?.trim() ?: "" else ""
                    val clean = extractCleanNumber(raw)
                    val digits = extractDigits(raw)
                    if (clean.isNotBlank()) {
                        exactSet.add(clean)
                        if (cName.isNotBlank()) nameMap[clean] = cName
                    }
                    if (digits.length >= 10) {
                        val l10 = digits.takeLast(10)
                        last10Set.add(l10)
                        if (cName.isNotBlank()) nameMap[l10] = cName
                    } else if (digits.isNotBlank()) {
                        last10Set.add(digits)
                        if (cName.isNotBlank()) nameMap[digits] = cName
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return SavedContactIndex(exactSet, last10Set, nameMap)
    }

    private fun getRecordingsMap(): Map<String, String> {
        val now = System.currentTimeMillis()
        val cached = cachedRecordingsMap
        if (cached != null && (now - lastRecordingsScanTime < 60_000)) {
            return cached
        }
        val map = HashMap<String, String>()
        try {
            val candidateDirs = listOf(
                File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_RECORDINGS), "CallRecordings"),
                File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC), "CallRecordings"),
                File(context.getExternalFilesDir(null), "CallRecordings"),
                File(context.getExternalFilesDir(null), "Recordings")
            )

            candidateDirs.forEach { dir ->
                if (dir.exists() && dir.isDirectory) {
                    dir.listFiles()?.forEach { file ->
                        val name = file.name
                        if ((name.startsWith("Call_") || name.startsWith("REC_")) &&
                            (name.endsWith(".m4a") || name.endsWith(".aac") || name.endsWith(".mp3") || name.endsWith(".mp4"))
                        ) {
                            val parts = name.split("_")
                            for (part in parts) {
                                val clean = part.replace(Regex("[^0-9+]"), "")
                                if (clean.length >= 6) {
                                    map[clean] = file.absolutePath
                                    if (clean.length >= 10) {
                                        map[clean.takeLast(10)] = file.absolutePath
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        cachedRecordingsMap = map
        lastRecordingsScanTime = now
        return map
    }

    suspend fun syncDeviceCallLogs() = withContext(Dispatchers.IO) {
        if (isSyncingLogs) return@withContext
        isSyncingLogs = true
        try {
            val (freshRaw, hasMore, rawConsumed) = fetchDeviceCallLogsPaged(limit = INITIAL_PAGE_SIZE, offset = 0, skipRecordings = false)
            val existing = cachedCallLogs ?: emptyList()
            val merged = if (existing.size > INITIAL_PAGE_SIZE) {
                deduplicateLogs(freshRaw + existing)
            } else {
                loadedRawOffset = rawConsumed
                hasMoreCallLogs = hasMore
                deduplicateLogs(freshRaw)
            }
            if (merged.isNotEmpty()) {
                updateCachedCallLogs(merged)
            }
            callLogDao.clearUnrecordedCallLogs()
        } finally {
            isSyncingLogs = false
        }
    }

    // Speed Dial
    fun getSpeedDials(): Flow<List<SpeedDialItem>> {
        return speedDialDao.getSpeedDials().map { list ->
            list.map { SpeedDialItem(digit = it.digit, name = it.name, number = it.number, photoUri = it.photoUri) }
        }
    }

    suspend fun setSpeedDial(item: SpeedDialItem) = withContext(Dispatchers.IO) {
        speedDialDao.setSpeedDial(
            SpeedDialEntity(digit = item.digit, name = item.name, number = item.number, photoUri = item.photoUri)
        )
    }

    suspend fun deleteSpeedDial(digit: Int) = withContext(Dispatchers.IO) {
        speedDialDao.deleteSpeedDial(digit)
    }

    private fun CallLogEntity.toModel(): CallLogItem {
        val type = try {
            CallType.valueOf(callType)
        } catch (e: Exception) {
            CallType.OUTGOING
        }
        return CallLogItem(
            id = id,
            number = number,
            name = name,
            callType = type,
            timestamp = timestamp,
            duration = duration,
            simSlot = simSlot,
            recordingPath = recordingPath,
            notes = notes
        )
    }
}
