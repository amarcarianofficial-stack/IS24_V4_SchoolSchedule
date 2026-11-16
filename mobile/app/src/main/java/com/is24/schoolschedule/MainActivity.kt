package com.is24.schoolschedule

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RefItem(
    val id: Int,
    val name: String
) {
    fun displayLabel(): String = "$id: $name"
}

data class ScheduleSlot(
    val id: Int,
    val lessonDate: String,
    val lessonNumber: Int,
    val classId: Int,
    val className: String,
    val subject: String,
    val teacherId: Int,
    val teacherName: String,
    val roomId: Int,
    val roomName: String,
    val hasSubstitution: Boolean,
    val replacementTeacherId: Int?,
    val replacementRoomId: Int?,
    val substitutionSummary: String?
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                ScheduleApp()
            }
        }
    }
}

private const val BASE_URL = "http://127.0.0.1:8000"

private suspend fun httpRequest(
    method: String,
    path: String,
    bodyJson: String? = null,
    token: String? = null
): Pair<Int, String> = withContext(Dispatchers.IO) {
    val url = URL("$BASE_URL$path")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 10000
        readTimeout = 10000
        setRequestProperty("Accept", "application/json")
        if (!token.isNullOrBlank()) {
            setRequestProperty("Authorization", "Bearer $token")
        }
        if (bodyJson != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
                writer.write(bodyJson)
                writer.flush()
            }
        }
    }
    try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = if (stream != null) {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        } else {
            ""
        }
        code to text
    } finally {
        conn.disconnect()
    }
}

private fun parseSlots(
    raw: String,
    classesMap: Map<Int, String> = emptyMap(),
    teachersMap: Map<Int, String> = emptyMap(),
    roomsMap: Map<Int, String> = emptyMap()
): List<ScheduleSlot> {
    val trimmed = raw.trim()
    val array = when {
        trimmed.startsWith("[") -> JSONArray(trimmed)
        trimmed.startsWith("{") -> {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("items")
                ?: obj.optJSONArray("schedule")
                ?: obj.optJSONArray("slots")
                ?: JSONArray()
        }
        else -> JSONArray()
    }

    val result = mutableListOf<ScheduleSlot>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val id = item.optInt("id", item.optInt("slot_id", i + 1))
        val lessonDate = item.optString(
            "lesson_date",
            item.optString("date", item.optString("day_of_week", ""))
        )
        val lessonNumber = item.optInt(
            "lesson_number",
            item.optInt("lesson", item.optInt("pair_number", i + 1))
        )

        val classId = item.optInt("class_id", 0)
        val rawClassName = item.optString(
            "class_name",
            item.optString("class", item.optString("group_name", item.optString("group", "")))
        )
        val className = rawClassName.ifBlank {
            classesMap[classId] ?: if (classId > 0) "$classId" else "—"
        }

        val subject = item.optString("subject", item.optString("subject_name", "Предмет"))

        val teacherId = item.optInt("teacher_id", 0)
        val rawTeacherName = item.optString(
            "teacher_name",
            item.optString("teacher", "")
        )
        val teacherName = rawTeacherName.ifBlank {
            teachersMap[teacherId] ?: if (teacherId > 0) "$teacherId" else "—"
        }

        val roomId = item.optInt("room_id", item.optInt("cabinet_id", 0))
        val rawRoomName = item.optString(
            "room_name",
            item.optString("room", item.optString("cabinet", item.optString("classroom", "")))
        )
        val roomName = rawRoomName.ifBlank {
            roomsMap[roomId] ?: if (roomId > 0) "$roomId" else "—"
        }

        val repTeacherId = if (item.has("replacement_teacher_id") && !item.isNull("replacement_teacher_id")) {
            item.optInt("replacement_teacher_id").takeIf { it > 0 }
        } else null

        val repRoomId = if (item.has("replacement_room_id") && !item.isNull("replacement_room_id")) {
            item.optInt("replacement_room_id").takeIf { it > 0 }
        } else null

        val hasSub = item.optBoolean(
            "has_substitution",
            repTeacherId != null || repRoomId != null || (item.has("substitution") && !item.isNull("substitution"))
        )

        val subSummary = when {
            item.has("substitution") && !item.isNull("substitution") -> {
                val subObj = item.optJSONObject("substitution")
                if (subObj != null) {
                    val repT = subObj.optString("replacement_teacher", "")
                    val repR = subObj.optString("replacement_room", "")
                    val reason = subObj.optString("reason", "")
                    listOfNotNull(
                        repT.ifBlank { repTeacherId?.let { teachersMap[it] ?: "$it" } },
                        repR.ifBlank { repRoomId?.let { "каб. ${roomsMap[it] ?: it}" } },
                        reason.ifBlank { null }
                    ).joinToString(" • ").ifBlank { "ДА" }
                } else {
                    item.optString("substitution")
                }
            }
            hasSub -> {
                val parts = mutableListOf<String>()
                repTeacherId?.let { parts.add(teachersMap[it] ?: "$it") }
                repRoomId?.let { parts.add("каб. ${roomsMap[it] ?: it}") }
                if (parts.isEmpty()) "ДА" else parts.joinToString(" • ")
            }
            else -> null
        }

        result.add(
            ScheduleSlot(
                id = id,
                lessonDate = lessonDate,
                lessonNumber = lessonNumber,
                classId = classId,
                className = className,
                subject = subject,
                teacherId = teacherId,
                teacherName = teacherName,
                roomId = roomId,
                roomName = roomName,
                hasSubstitution = hasSub,
                replacementTeacherId = repTeacherId,
                replacementRoomId = repRoomId,
                substitutionSummary = subSummary
            )
        )
    }
    return result
}

private fun parseRefList(array: JSONArray?): List<RefItem> {
    if (array == null) return emptyList()
    val list = mutableListOf<RefItem>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val id = obj.optInt("id", i + 1)
        val name = obj.optString(
            "name",
            obj.optString(
                "number",
                obj.optString(
                    "room_number",
                    obj.optString(
                        "cabinet_number",
                        obj.optString(
                            "room",
                            obj.optString(
                                "title",
                                obj.optString("full_name", obj.optString("label", "$id"))
                            )
                        )
                    )
                )
            )
        )
        list.add(RefItem(id = id, name = name))
    }
    return list
}

private fun escapeCsv(value: String): String {
    val safe = value.replace("\"", "\"\"")
    return "\"$safe\""
}

private suspend fun exportSubstitutionsCsv(
    context: Context,
    slots: List<ScheduleSlot>
): Result<String> = withContext(Dispatchers.IO) {
    try {
        val subSlots = slots.filter { it.hasSubstitution || !it.substitutionSummary.isNullOrBlank() }
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.appendLine("ID;Дата;Урок;Класс;Предмет;Педагог;Кабинет;Замена")
        for (s in subSlots) {
            val subText = s.substitutionSummary ?: "ДА"
            sb.appendLine(
                listOf(
                    escapeCsv(s.id.toString()),
                    escapeCsv(s.lessonDate),
                    escapeCsv(s.lessonNumber.toString()),
                    escapeCsv(s.className),
                    escapeCsv(s.subject),
                    escapeCsv(s.teacherName),
                    escapeCsv(s.roomName),
                    escapeCsv(subText)
                ).joinToString(";")
            )
        }
        val content = sb.toString().toByteArray(Charsets.UTF_8)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "substitutions_$stamp.csv"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext Result.failure(IllegalStateException("Не удалось создать файл в Downloads"))
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content)
                out.flush()
            } ?: return@withContext Result.failure(IllegalStateException("Не удалось открыть поток записи"))
            Result.success("Сохранено в Downloads/$fileName (${subSlots.size} записей)")
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val file = File(dir, fileName)
            file.writeBytes(content)
            Result.success("Сохранено: ${file.absolutePath} (${subSlots.size} записей)")
        }
    } catch (e: Exception) {
        Result.failure(e)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RefDropdownField(
    label: String,
    items: List<RefItem>,
    selectedId: Int,
    onSelect: (Int) -> Unit
) {
    if (items.isEmpty()) {
        OutlinedTextField(
            value = if (selectedId > 0) selectedId.toString() else "",
            onValueChange = { raw ->
                onSelect(raw.filter { it.isDigit() }.toIntOrNull() ?: 0)
            },
            label = { Text("$label (ID)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        return
    }

    var expanded by remember { mutableStateOf(false) }
    val currentItem = items.firstOrNull { it.id == selectedId } ?: items.first()

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = currentItem.displayLabel(),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor()
                .fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            items.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.displayLabel()) },
                    onClick = {
                        onSelect(option.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleApp() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var username by remember { mutableStateOf("admin") }
    var password by remember { mutableStateOf("") }
    var token by remember { mutableStateOf<String?>(null) }
    var authError by remember { mutableStateOf<String?>(null) }
    var isLoggingIn by remember { mutableStateOf(false) }

    var slots by remember { mutableStateOf<List<ScheduleSlot>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }

    var classesRef by remember { mutableStateOf<List<RefItem>>(emptyList()) }
    var teachersRef by remember { mutableStateOf<List<RefItem>>(emptyList()) }
    var roomsRef by remember { mutableStateOf<List<RefItem>>(emptyList()) }

    var selectedSlot by remember { mutableStateOf<ScheduleSlot?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showSubDialog by remember { mutableStateOf(false) }

    fun loadData() {
        scope.launch {
            isLoading = true
            statusMessage = null
            infoMessage = null
            try {
                val (refCode, refBody) = httpRequest("GET", "/api/references", token = token)
                if (refCode in 200..299 && refBody.trim().startsWith("{")) {
                    val refJson = JSONObject(refBody)
                    classesRef = parseRefList(
                        refJson.optJSONArray("classes") ?: refJson.optJSONArray("groups")
                    )
                    teachersRef = parseRefList(refJson.optJSONArray("teachers"))
                    roomsRef = parseRefList(
                        refJson.optJSONArray("rooms") ?: refJson.optJSONArray("cabinets")
                    )
                }

                val (code, body) = httpRequest("GET", "/api/schedule", token = token)
                if (code in 200..299) {
                    slots = parseSlots(
                        raw = body,
                        classesMap = classesRef.associate { it.id to it.name },
                        teachersMap = teachersRef.associate { it.id to it.name },
                        roomsMap = roomsRef.associate { it.id to it.name }
                    )
                } else {
                    statusMessage = "Ошибка загрузки расписания: HTTP $code"
                }
            } catch (e: Exception) {
                statusMessage = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                isLoading = false
            }
        }
    }

    if (token == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Школа: Расписание и замены",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Логин") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Пароль") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        scope.launch {
                            isLoggingIn = true
                            authError = null
                            try {
                                val payload = JSONObject().apply {
                                    put("username", username)
                                    put("password", password)
                                }.toString()
                                val (code, body) = httpRequest("POST", "/api/auth/login", payload)
                                if (code in 200..299) {
                                    var extractedToken = "session_ok"
                                    if (body.trim().startsWith("{")) {
                                        val obj = JSONObject(body)
                                        extractedToken = obj.optString(
                                            "access_token",
                                            obj.optString("token", "session_ok")
                                        )
                                    }
                                    token = extractedToken
                                    loadData()
                                } else {
                                    authError = "Ошибка входа: HTTP $code"
                                }
                            } catch (e: Exception) {
                                authError = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                isLoggingIn = false
                            }
                        }
                    },
                    enabled = !isLoggingIn,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isLoggingIn) "ВХОД..." else "ВОЙТИ")
                }
                if (authError != null) {
                    Text(
                        text = authError!!,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Расписание и замены") },
                    actions = {
                        IconButton(
                            onClick = {
                                if (selectedSlot != null) {
                                    showSubDialog = true
                                } else {
                                    infoMessage = "Выберите урок в списке, чтобы назначить замену"
                                }
                            }
                        ) {
                            Icon(Icons.Default.SwapHoriz, contentDescription = "Назначить замену")
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    exportSubstitutionsCsv(context, slots)
                                        .onSuccess { msg -> infoMessage = msg }
                                        .onFailure { err -> statusMessage = "CSV ошибка: ${err.message}" }
                                }
                            }
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Скачать CSV-отчёт замен")
                        }
                        IconButton(onClick = { loadData() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Обновить расписание")
                        }
                        IconButton(
                            onClick = {
                                token = null
                                slots = emptyList()
                                selectedSlot = null
                                statusMessage = null
                                infoMessage = null
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Выйти")
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (statusMessage != null) {
                    Text(
                        text = statusMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (infoMessage != null) {
                    Text(
                        text = infoMessage!!,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                if (isLoading && slots.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(slots, key = { it.id }) { slot ->
                            val isSelected = selectedSlot?.id == slot.id
                            Card(
                                border = if (isSelected) {
                                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedSlot = slot }
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Урок ${slot.lessonNumber} • Класс ${slot.className}",
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (slot.lessonDate.isNotBlank()) {
                                            Text(
                                                text = slot.lessonDate,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                    Text(
                                        text = slot.subject,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = "${slot.teacherName} • Каб. ${slot.roomName}",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = if (slot.hasSubstitution || !slot.substitutionSummary.isNullOrBlank()) {
                                            "Замена: ДА -> ${slot.substitutionSummary ?: "назначена"}"
                                        } else {
                                            "Замена: Нет"
                                        },
                                        color = if (slot.hasSubstitution || !slot.substitutionSummary.isNullOrBlank()) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (slot.hasSubstitution) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val currentSlot = selectedSlot
    if (currentSlot != null && !showEditDialog && !showSubDialog) {
        AlertDialog(
            onDismissRequest = { selectedSlot = null },
            title = { Text("Урок ${currentSlot.lessonNumber}: ${currentSlot.subject}") },
            text = {
                Text(
                    "ID #${currentSlot.id} • ${currentSlot.lessonDate} • Класс ${currentSlot.className}\n" +
                            "Педагог: ${currentSlot.teacherName}, Каб. ${currentSlot.roomName}"
                )
            },
            confirmButton = {
                TextButton(onClick = { showEditDialog = true }) {
                    Icon(Icons.Default.Edit, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Редактировать")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showSubDialog = true }) {
                        Icon(Icons.Default.SwapHoriz, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Замена")
                    }
                    TextButton(onClick = { selectedSlot = null }) {
                        Text("Закрыть")
                    }
                }
            }
        )
    }

    if (currentSlot != null && showEditDialog) {
        var subjectInput by remember(currentSlot.id) { mutableStateOf(currentSlot.subject) }
        var lessonDateInput by remember(currentSlot.id) { mutableStateOf(currentSlot.lessonDate) }
        var lessonNumInput by remember(currentSlot.id) { mutableStateOf(currentSlot.lessonNumber.toString()) }
        var classIdSel by remember(currentSlot.id) { mutableIntStateOf(currentSlot.classId) }
        var teacherIdSel by remember(currentSlot.id) { mutableIntStateOf(currentSlot.teacherId) }
        var roomIdSel by remember(currentSlot.id) { mutableIntStateOf(currentSlot.roomId) }

        AlertDialog(
            onDismissRequest = {
                showEditDialog = false
                selectedSlot = null
            },
            title = { Text("Редактировать слот #${currentSlot.id}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    OutlinedTextField(
                        value = subjectInput,
                        onValueChange = { subjectInput = it },
                        label = { Text("Предмет") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lessonDateInput,
                        onValueChange = { lessonDateInput = it },
                        label = { Text("Дата (ГГГГ-ММ-ДД)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lessonNumInput,
                        onValueChange = { lessonNumInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Номер урока") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    RefDropdownField(
                        label = "Класс",
                        items = classesRef,
                        selectedId = classIdSel,
                        onSelect = { classIdSel = it }
                    )
                    RefDropdownField(
                        label = "Педагог",
                        items = teachersRef,
                        selectedId = teacherIdSel,
                        onSelect = { teacherIdSel = it }
                    )
                    RefDropdownField(
                        label = "Кабинет",
                        items = roomsRef,
                        selectedId = roomIdSel,
                        onSelect = { roomIdSel = it }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            val payload = JSONObject().apply {
                                put("class_id", if (classIdSel > 0) classIdSel else currentSlot.classId)
                                put("subject", subjectInput)
                                put("teacher_id", if (teacherIdSel > 0) teacherIdSel else currentSlot.teacherId)
                                put("room_id", if (roomIdSel > 0) roomIdSel else currentSlot.roomId)
                                put("lesson_date", lessonDateInput)
                                put("lesson_number", lessonNumInput.toIntOrNull() ?: currentSlot.lessonNumber)
                                put("has_substitution", currentSlot.hasSubstitution)
                                if (currentSlot.replacementTeacherId != null) {
                                    put("replacement_teacher_id", currentSlot.replacementTeacherId)
                                }
                                if (currentSlot.replacementRoomId != null) {
                                    put("replacement_room_id", currentSlot.replacementRoomId)
                                }
                            }.toString()
                            val (code, _) = httpRequest(
                                "PUT",
                                "/api/schedule/${currentSlot.id}",
                                payload,
                                token = token
                            )
                            if (code in 200..299) {
                                loadData()
                            } else {
                                statusMessage = "Ошибка сохранения слота: HTTP $code"
                            }
                        } catch (e: Exception) {
                            statusMessage = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
                        } finally {
                            showEditDialog = false
                            selectedSlot = null
                        }
                    }
                }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showEditDialog = false
                    selectedSlot = null
                }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (currentSlot != null && showSubDialog) {
        val defaultAbsentId = if (currentSlot.teacherId > 0) {
            currentSlot.teacherId
        } else {
            teachersRef.firstOrNull()?.id ?: 0
        }
        val defaultRepTeacherId = teachersRef.firstOrNull { it.id != defaultAbsentId }?.id
            ?: teachersRef.firstOrNull()?.id
            ?: 0
        val defaultRepRoomId = if (currentSlot.roomId > 0) {
            currentSlot.roomId
        } else {
            roomsRef.firstOrNull()?.id ?: 0
        }

        var absentTeacherIdSel by remember(currentSlot.id) { mutableIntStateOf(defaultAbsentId) }
        var replacementTeacherIdSel by remember(currentSlot.id) { mutableIntStateOf(defaultRepTeacherId) }
        var replacementRoomIdSel by remember(currentSlot.id) { mutableIntStateOf(defaultRepRoomId) }
        var reasonInput by remember(currentSlot.id) { mutableStateOf("Отсутствие педагога") }

        AlertDialog(
            onDismissRequest = {
                showSubDialog = false
                selectedSlot = null
            },
            title = { Text("Замена для слота #${currentSlot.id}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    RefDropdownField(
                        label = "Отсутствующий педагог",
                        items = teachersRef,
                        selectedId = absentTeacherIdSel,
                        onSelect = { absentTeacherIdSel = it }
                    )
                    RefDropdownField(
                        label = "Заменяющий педагог",
                        items = teachersRef,
                        selectedId = replacementTeacherIdSel,
                        onSelect = { replacementTeacherIdSel = it }
                    )
                    RefDropdownField(
                        label = "Кабинет",
                        items = roomsRef,
                        selectedId = replacementRoomIdSel,
                        onSelect = { replacementRoomIdSel = it }
                    )
                    OutlinedTextField(
                        value = reasonInput,
                        onValueChange = { reasonInput = it },
                        label = { Text("Причина") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            val payload = JSONObject().apply {
                                put("slot_id", currentSlot.id)
                                put("absent_teacher_id", absentTeacherIdSel)
                                put("replacement_teacher_id", replacementTeacherIdSel)
                                put("replacement_room_id", replacementRoomIdSel)
                                put("reason", reasonInput.ifBlank { "Отсутствие педагога" })
                            }.toString()
                            val (code, _) = httpRequest(
                                "POST",
                                "/api/substitutions",
                                payload,
                                token = token
                            )
                            if (code in 200..299) {
                                loadData()
                            } else {
                                statusMessage = "Ошибка назначения замены: HTTP $code"
                            }
                        } catch (e: Exception) {
                            statusMessage = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
                        } finally {
                            showSubDialog = false
                            selectedSlot = null
                        }
                    }
                }) {
                    Text("Сохранить замену")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showSubDialog = false
                    selectedSlot = null
                }) {
                    Text("Отмена")
                }
            }
        )
    }
}