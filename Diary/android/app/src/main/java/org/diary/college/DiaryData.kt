package org.diary.college

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyStore
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

fun obj(vararg entries: Pair<String, Any?>) = JSONObject().apply {
    entries.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)
fun JSONObject.text(key: String): String = opt(key)?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
fun JSONObject.id(): String = text("id")

@Entity
data class DiarySnapshot(@PrimaryKey val userId: String, val body: ByteArray, val savedAt: Long)

@Dao
interface DiaryCache {
    @Query("SELECT * FROM DiarySnapshot WHERE userId = :id")
    suspend fun read(id: String): DiarySnapshot?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun store(snapshot: DiarySnapshot)
    @Query("DELETE FROM DiarySnapshot WHERE userId = :id")
    suspend fun clear(id: String)
}

@Database(entities = [DiarySnapshot::class], version = 1, exportSchema = false)
abstract class DiaryDatabase : RoomDatabase() {
    abstract fun cache(): DiaryCache
}

data class Session(val userId: String, val access: String, val refresh: String, val expiresAt: Long) {
    companion object {
        fun from(response: JSONObject): Session = Session(
            response.getJSONObject("user").getString("id"),
            response.getString("access_token"),
            response.getString("refresh_token"),
            Instant.now().epochSecond + response.getLong("expires_in")
        )
    }
}

private class SessionStore(context: Context) {
    private val preferences = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val alias = "diary-session-aes"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun save(session: Session) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = obj("id" to session.userId, "access" to session.access, "refresh" to session.refresh,
            "expires" to session.expiresAt).toString()
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ciphertext = Base64.encodeToString(cipher.doFinal(data.encodeToByteArray()), Base64.NO_WRAP)
        preferences.edit().putString("record", "$iv.$ciphertext").apply()
    }

    fun read(): Session? = runCatching {
        val parts = preferences.getString("record", null)?.split('.') ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.DEFAULT)))
        }
        val data = JSONObject(cipher.doFinal(Base64.decode(parts[1], Base64.DEFAULT)).decodeToString())
        Session(data.text("id"), data.text("access"), data.text("refresh"), data.getLong("expires"))
    }.getOrNull()

    fun clear() = preferences.edit().remove("record").apply()
}

enum class SignInRole(val value: String, val demoLogin: String, val demoPassword: String) {
    Teacher("teacher", "teacher01", "DiaryDemo-demo"),
    Student("student", "aibek.asanov", "aibek.asanov")
}

private val loginFormat = Regex("[a-z0-9][a-z0-9_-]*(?:[.][a-z0-9][a-z0-9_-]*)*")
private val nameSeparators = Regex("[.\\s]+")
private val nameTransliteration = "абвгдеёжзийклмнңоөпрстуүфхцчшщъыьэюя".toList().zip(
    listOf("a", "b", "v", "g", "d", "e", "yo", "zh", "z", "i", "i", "k", "l", "m", "n", "ng",
        "o", "o", "p", "r", "s", "t", "u", "u", "f", "kh", "ts", "ch", "sh", "shch", "", "y", "",
        "e", "yu", "ya")
).toMap()

internal fun acceptsStudentName(role: SignInRole) = BuildConfig.ENABLE_DEMO_ALIAS && role == SignInRole.Student

fun normalizedLogin(input: String, role: SignInRole): String? {
    val lower = input.trim().lowercase(Locale.ROOT)
    val candidate = if (acceptsStudentName(role)) {
        lower.split(nameSeparators).joinToString(".") { word ->
            word.map { letter -> nameTransliteration[letter] ?: letter.toString() }.joinToString("")
        }
    } else lower
    return candidate.takeIf { it.length in 2..64 && loginFormat.matches(it) }
}

data class ChatThread(val id: String, val group: Boolean = false) {
    val table: String get() = if (group) "group_messages" else "messages"
    val column: String get() = if (group) "group_id" else "conversation_id"
    fun documentPath(userId: String, messageId: String): String =
        "${if (group) "group" else "direct"}/$id/$userId/$messageId"
}

private val documentMimeTypes = setOf(
    "application/pdf", "text/plain", "image/jpeg", "image/png",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation"
)
private const val DocumentLimit = 8 * 1024 * 1024
private class InvalidDocument : IOException()

private class NetworkError(val status: Int) : IOException()
private class RoleMismatch : IOException()

private class DiaryApi {
    private val http = OkHttpClient.Builder().callTimeout(18, TimeUnit.SECONDS).build()
    private val socketHttp = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).build()
    private val media = "application/json".toMediaType()

    suspend fun call(
        path: String, method: String = "GET", token: String? = null,
        parameters: Map<String, String> = emptyMap(), body: JSONObject? = null, prefer: String? = null
    ): String = withContext(Dispatchers.IO) {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) {
            throw NetworkError(503)
        }
        val url = (BuildConfig.SUPABASE_URL.trimEnd('/') + path).toHttpUrl().newBuilder()
        parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val request = Request.Builder().url(url.build()).header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
        if (token != null) request.header("Authorization", "Bearer $token")
        if (prefer != null) request.header("Prefer", prefer)
        val requestBody = if (method in setOf("POST", "PATCH", "PUT")) (body ?: obj()).toString().toRequestBody(media) else null
        http.newCall(request.method(method, requestBody).build()).execute().use { response ->
            if (!response.isSuccessful) throw NetworkError(response.code)
            response.body?.string().orEmpty()
        }
    }

    suspend fun uploadDocument(path: String, type: String, bytes: ByteArray, token: String) =
        withContext(Dispatchers.IO) {
            val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/diary-documents/$path"
            val request = Request.Builder().url(endpoint)
                .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
                .header("Authorization", "Bearer $token")
                .post(bytes.toRequestBody(type.toMediaType())).build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val duplicate = response.code == 409 ||
                        (response.code == 400 && response.body?.string().orEmpty().contains("Duplicate", ignoreCase = true))
                    if (!duplicate) throw NetworkError(response.code)
                }
            }
        }

    suspend fun documentUrl(path: String, token: String): String {
        val result = JSONObject(call("/storage/v1/object/sign/diary-documents/$path", "POST", token,
            body = obj("expiresIn" to 60))).text("signedURL")
        if (!result.startsWith("/object/sign/diary-documents/")) throw IOException("Invalid signed document URL")
        return BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1" + result
    }

    fun subscribe(active: Session, thread: ChatThread, onUpdate: () -> Unit): WebSocket {
        val changes = obj("event" to "INSERT", "schema" to "public", "table" to thread.table,
            "filter" to "${thread.column}=eq.${thread.id}")
        return openSocket(active, "realtime:diary:${thread.table}:${thread.id}", changes, onUpdate)
    }

    fun journalChanges(active: Session) = callbackFlow {
        val changes = obj("event" to "UPDATE", "schema" to "public", "table" to "diary_sync")
        val socket = openSocket(active, "realtime:diary:journal", changes, { trySend(Unit) }) { close(it) }
        val heartbeatJob = launch {
            var reference = 2
            while (isActive) {
                delay(20_000)
                if (!socket.send(heartbeat(reference++))) {
                    close(IOException("Realtime connection closed"))
                    break
                }
            }
        }
        awaitClose {
            heartbeatJob.cancel()
            socket.close(1000, null)
        }
    }.conflate()

    private fun openSocket(
        active: Session,
        topic: String,
        changes: JSONObject,
        onUpdate: () -> Unit,
        onClosed: (IOException?) -> Unit = {}
    ): WebSocket {
        val url = (BuildConfig.SUPABASE_URL.trimEnd('/') + "/realtime/v1/websocket").toHttpUrl()
            .newBuilder().addQueryParameter("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .addQueryParameter("vsn", "1.0.0").build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(obj("topic" to topic, "event" to "phx_join", "ref" to "1",
                    "payload" to obj("config" to obj("postgres_changes" to JSONArray().put(changes)),
                        "access_token" to active.access)).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.text("event")) {
                    "postgres_changes" -> onUpdate()
                    "phx_reply" -> if (message.text("ref") == "1" &&
                        message.optJSONObject("payload")?.text("status") != "ok") {
                        onClosed(IOException("Realtime subscription rejected"))
                    }
                    "system" -> {
                        val payload = message.optJSONObject("payload")
                        if (payload?.text("extension") == "postgres_changes" && payload.text("status") == "ok") {
                            onUpdate()
                        }
                    }
                    "phx_error" -> onClosed(IOException("Realtime channel failed"))
                    "phx_close" -> onClosed(null)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onClosed(IOException("Realtime socket failed", t))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onClosed(null)
            }
        }
        return socketHttp.newWebSocket(Request.Builder().url(url).build(), listener)
    }
}

private fun heartbeat(reference: Int) =
    obj("topic" to "phoenix", "event" to "heartbeat", "payload" to obj(), "ref" to reference.toString()).toString()

class DiaryModel(application: Application) : AndroidViewModel(application) {
    private val api = DiaryApi()
    private val store = SessionStore(application)
    private val cache = Room.databaseBuilder(application, DiaryDatabase::class.java, "diary.db").build().cache()
    private val sessionLock = Mutex()
    private val refreshLock = Mutex()
    private var session = store.read()
    private val preferences = application.getSharedPreferences("diary", Context.MODE_PRIVATE)
    private val selectedLanguage = MutableStateFlow(preferences.getString("language", null))
    val language = selectedLanguage.asStateFlow()
    private var loadJob: Job? = null
    private var signedInGeneration = 0
    val notices = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    var profile by mutableStateOf<JSONObject?>(null)
        private set
    var tables by mutableStateOf(mapOf<String, List<JSONObject>>())
        private set
    var busy by mutableStateOf(false)
        private set
    var pullingToRefresh by mutableStateOf(false)
        private set
    var signInError by mutableStateOf<Int?>(null)
        private set
    var mustChangePassword by mutableStateOf(false)
        private set
    var passwordError by mutableStateOf<Int?>(null)
        private set
    var changingPassword by mutableStateOf(false)
        private set
    var starting by mutableStateOf(session != null)
        private set
    var online by mutableStateOf(true)
        private set
    var savedAt by mutableStateOf(0L)
        private set
    var theme by mutableStateOf(preferences.getString("theme", "system") ?: "system")
        private set
    var contacts by mutableStateOf(listOf<JSONObject>())
        private set
    var messages by mutableStateOf(listOf<JSONObject>())
        private set
    val userId: String get() = session?.userId.orEmpty()
    val teacher: Boolean get() = profile?.text("role") == "teacher"

    init {
        if (session != null) refresh()
    }

    fun setAppearance(value: String) {
        theme = value
        preferences.edit().putString("theme", value).apply()
    }

    fun selectLanguage(code: String) {
        if (diaryLanguages.none { it.first == code } || selectedLanguage.value == code) return
        selectedLanguage.value = code
        preferences.edit().putString("language", code).apply()
    }

    fun dismissSignInError() {
        signInError = null
    }

    fun login(login: String, password: String, role: SignInRole) {
        if (busy) return
        val username = normalizedLogin(login, role) ?: return
        val demoAlias = BuildConfig.ENABLE_DEMO_ALIAS && username in setOf("demo", "teacher", "student")
        if (demoAlias && (password != username || username != "demo" && username != role.value)) {
            signInError = R.string.login_error
            return
        }
        val account = if (demoAlias) role.demoLogin else username
        val accountPassword = when {
            demoAlias -> role.demoPassword
            acceptsStudentName(role) && '.' in username && normalizedLogin(password, role) == username -> username
            else -> password
        }
        signInError = null
        loadJob = viewModelScope.launch {
            busy = true
            try {
                val response = api.call("/auth/v1/token", "POST", parameters = mapOf("grant_type" to "password"),
                    body = obj("email" to "$account@diary.example", "password" to accountPassword))
                session = Session.from(JSONObject(response))
                load(role)
                session?.let(store::save)
            } catch (error: NetworkError) {
                clearSession()
                signInError = when (error.status) {
                    400, 401 -> R.string.login_error
                    403 -> R.string.role_error
                    429 -> R.string.sign_in_rate_limit
                    else -> R.string.error
                }
            } catch (_: RoleMismatch) {
                clearSession()
                signInError = R.string.role_mismatch
            } catch (_: IOException) {
                clearSession()
                signInError = R.string.sign_in_network
            } finally {
                busy = false
            }
        }
    }

    fun dismissPasswordError() {
        passwordError = null
    }

    fun changePassword(previous: String, next: String, done: () -> Unit = {}) {
        if (busy || changingPassword || previous == next || next.length !in 12..64 ||
            next.encodeToByteArray().size > 72) return
        passwordError = null
        loadJob = viewModelScope.launch {
            changingPassword = true
            try {
                val active = currentSession()
                val user = JSONObject(api.call("/auth/v1/user", token = active.access))
                val email = user.getString("email")
                val demo = SignInRole.entries.find { "${it.demoLogin}@diary.example" == email }
                val currentPassword = when {
                    BuildConfig.ENABLE_DEMO_ALIAS && !mustChangePassword && demo != null &&
                        previous in setOf("demo", demo.value) -> demo.demoPassword
                    BuildConfig.ENABLE_DEMO_ALIAS && demo == SignInRole.Student && !mustChangePassword &&
                        normalizedLogin(previous, SignInRole.Student) == demo.demoLogin -> demo.demoPassword
                    else -> previous
                }
                if (currentPassword == next) {
                    passwordError = R.string.password_different
                    return@launch
                }
                val params = mapOf("grant_type" to "password")
                val verified = Session.from(JSONObject(api.call("/auth/v1/token", "POST",
                    parameters = params, body = obj("email" to email, "password" to currentPassword))))
                if (session?.userId != verified.userId) throw NetworkError(401)
                api.call("/auth/v1/user", "PUT", verified.access, body = obj("password" to next))
                val nextSession = try {
                    Session.from(JSONObject(api.call("/auth/v1/token", "POST",
                        parameters = params, body = obj("email" to email, "password" to next))))
                } catch (_: IOException) {
                    clearSession()
                    notices.tryEmit(R.string.password_changed)
                    return@launch
                }
                session = nextSession
                store.save(nextSession)
                load()
                notices.tryEmit(R.string.password_changed)
                done()
            } catch (error: NetworkError) {
                passwordError = if (error.status in listOf(400, 401, 422)) R.string.password_change_rejected
                    else R.string.error
            } catch (_: IOException) {
                passwordError = R.string.sign_in_network
            } finally {
                changingPassword = false
            }
        }
    }

    fun logout() {
        val old = session
        signedInGeneration++
        loadJob?.cancel()
        viewModelScope.launch {
            clearSession()
            if (old != null) runCatching { api.call("/auth/v1/logout", "POST", old.access) }
        }
    }

    private suspend fun clearSession() {
        val id = session?.userId
        session = null
        store.clear()
        profile = null
        mustChangePassword = false
        passwordError = null
        savedAt = 0
        online = true
        tables = emptyMap()
        contacts = emptyList()
        messages = emptyList()
        if (id != null) cache.clear(id)
    }

    private suspend fun currentSession(): Session = sessionLock.withLock {
        val active = session ?: throw NetworkError(401)
        if (active.expiresAt > Instant.now().epochSecond + 30) return active
        val response = api.call("/auth/v1/token", "POST", parameters = mapOf("grant_type" to "refresh_token"),
            body = obj("refresh_token" to active.refresh))
        Session.from(JSONObject(response)).also {
            if (session?.userId != active.userId) throw NetworkError(401)
            session = it
            store.save(it)
        }
    }

    private suspend fun getRows(table: String, params: Map<String, String>): List<JSONObject> =
        JSONArray(api.call("/rest/v1/$table", token = currentSession().access, parameters = params)).objects()

    private suspend fun allRows(table: String, select: String, order: String = "id"): JSONArray {
        val records = JSONArray()
        var offset = 0
        while (true) {
            val batch = getRows(table, mapOf("select" to select, "order" to order, "limit" to "500", "offset" to offset.toString()))
            batch.forEach { records.put(it) }
            if (batch.size < 500) return records
            offset += batch.size
        }
    }

    private suspend fun load(expectedRole: SignInRole? = null) = refreshLock.withLock {
        val active = currentSession()
        val p = getRows("profiles", mapOf("id" to "eq.${active.userId}", "select" to "id,name,role,active,must_change_password")).firstOrNull()
        if (p?.optBoolean("active") != true || p.text("role") !in listOf("teacher", "student")) throw NetworkError(403)
        if (expectedRole != null && p.text("role") != expectedRole.value) throw RoleMismatch()
        if (p.optBoolean("must_change_password")) {
            mustChangePassword = true
            profile = null
            tables = emptyMap()
            cache.clear(active.userId)
            return@withLock
        }
        val body = obj("profile" to p)
        coroutineScope {
            val data = listOf(
                Triple("groups", "*", "code,id"),
                Triple("students", "*", "name,id"),
                Triple("subjects", "*", "code,id"),
                Triple("assignments", "*,profiles(name)", "id"),
                Triple("lessons", "*", "starts_at,id"),
                Triple("marks", "*", "lesson_id,student_id")
            ).associate { (table, select, order) ->
                table to async { allRows(table, select, order) }
            }
            data.forEach { (table, request) -> body.put(table, request.await()) }
        }
        if (session?.userId != active.userId) return@withLock
        val compressed = ByteArrayOutputStream().also { bytes ->
            GZIPOutputStream(bytes).use { it.write(body.toString().encodeToByteArray()) }
        }.toByteArray()
        val snapshot = DiarySnapshot(active.userId, compressed, System.currentTimeMillis())
        cache.store(snapshot)
        applySnapshot(snapshot)
        mustChangePassword = false
        online = true
    }

    private fun applySnapshot(snapshot: DiarySnapshot) {
        val body = GZIPInputStream(ByteArrayInputStream(snapshot.body)).bufferedReader().use { JSONObject(it.readText()) }
        profile = body.getJSONObject("profile")
        tables = listOf("groups", "students", "subjects", "assignments", "lessons", "marks").associateWith {
            body.getJSONArray(it).objects()
        }
        savedAt = snapshot.savedAt
    }

    fun watchJournal() = viewModelScope.launch {
        while (isActive && profile != null) {
            try {
                val active = currentSession()
                val lifetime = (active.expiresAt - Instant.now().epochSecond - 25).coerceIn(5, 1200)
                withTimeoutOrNull(lifetime * 1000) {
                    api.journalChanges(active).collect {
                        delay(450)
                        while (busy && session?.userId == active.userId) delay(125)
                        if (session?.userId == active.userId) refresh()
                    }
                }
            } catch (_: IOException) {
                if (!online && !busy) refresh()
            }
            delay(3500)
        }
    }

    fun refresh(showIndicator: Boolean = false) {
        if (busy || changingPassword) return
        val active = session ?: return
        loadJob = viewModelScope.launch {
            busy = true
            pullingToRefresh = showIndicator
            try {
                if (profile == null) cache.read(active.userId)?.let(::applySnapshot)
                load()
            } catch (error: IOException) {
                if (error is NetworkError && error.status in listOf(400, 401, 403)) clearSession()
                else online = false
                if (profile == null) notices.tryEmit(R.string.error)
            } finally {
                busy = false
                starting = false
                pullingToRefresh = false
            }
        }
    }

    fun modify(table: String, method: String, data: JSONObject? = null, id: String? = null, done: () -> Unit = {}) {
        if (busy || !online) return
        val generation = signedInGeneration
        loadJob = viewModelScope.launch {
            busy = true
            try {
                val params = when {
                    table == "marks" -> mapOf("on_conflict" to "lesson_id,student_id")
                    id != null -> mapOf("id" to "eq.$id")
                    else -> emptyMap()
                }
                api.call("/rest/v1/$table", method, currentSession().access, params, data,
                    if (table == "marks") "resolution=merge-duplicates" else null)
                try {
                    load()
                } catch (_: IOException) {
                    online = false
                }
                if (generation == signedInGeneration) done()
            } catch (_: IOException) {
                notices.tryEmit(R.string.error)
            } finally {
                busy = false
            }
        }
    }

    fun loadContacts() = viewModelScope.launch {
        try {
            val records = mutableListOf<JSONObject>()
            val pageSize = 500
            do {
                val page = JSONArray(api.call("/rest/v1/rpc/chat_contacts", "POST", currentSession().access,
                    parameters = mapOf("order" to "name,id", "limit" to pageSize.toString(),
                        "offset" to records.size.toString()))).objects()
                records.addAll(page)
            } while (page.size == pageSize)
            contacts = records
        } catch (_: IOException) {
            notices.tryEmit(R.string.error)
        }
    }

    fun openChat(contact: String, done: (String) -> Unit) = viewModelScope.launch {
        try {
            val result = api.call("/rest/v1/rpc/open_chat", "POST", currentSession().access, body = obj("contact_id" to contact))
            done(UUID.fromString(result.trim('"')).toString())
        } catch (_: IOException) {
            notices.tryEmit(R.string.error)
        }
    }

    private val chatVersion = AtomicInteger()
    private val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val messageLock = Mutex()

    private suspend fun fetchMessages(thread: ChatThread, version: Int) = messageLock.withLock {
        if (version != chatVersion.get()) return@withLock
        try {
            val result = getRows(thread.table, mapOf(thread.column to "eq.${thread.id}",
                "select" to "*,profiles(name)", "order" to "sent_at.desc,id.desc", "limit" to "100"))
            if (version != chatVersion.get()) return@withLock
            messages = result.asReversed()
            if (result.any { it.text("sender_id") != userId && it.isNull("read_at") }) {
                api.call("/rest/v1/rpc/mark_chat_read", "POST", currentSession().access,
                    body = obj("target_id" to thread.id, "group_chat" to thread.group))
                val updated = getRows(thread.table, mapOf(thread.column to "eq.${thread.id}",
                    "select" to "*,profiles(name)", "order" to "sent_at.desc,id.desc", "limit" to "100"))
                if (version == chatVersion.get()) messages = updated.asReversed()
            }
        } catch (_: IOException) {
            // The next polling interval also recovers messages missed while offline.
        }
    }

    fun refreshChat(thread: ChatThread) {
        viewModelScope.launch { fetchMessages(thread, chatVersion.get()) }
    }

    fun watchChat(thread: ChatThread): List<Job> {
        val version = chatVersion.incrementAndGet()
        messages = emptyList()
        val polling = viewModelScope.launch {
            var ws: WebSocket? = null
            var cycles = 0
            try {
                while (true) {
                    if (ws == null || cycles % 5 == 0) {
                        ws?.close(1000, null)
                        val active = try { currentSession() } catch (_: IOException) { null }
                        ws = active?.let { api.subscribe(it, thread) { updates.tryEmit(Unit) } }
                    }
                    fetchMessages(thread, version)
                    ws?.send(heartbeat(cycles + 2))
                    cycles++
                    delay(10_000)
                }
            } finally {
                ws?.close(1000, null)
            }
        }
        val realtime = viewModelScope.launch { updates.collect { fetchMessages(thread, version) } }
        return listOf(polling, realtime)
    }

    fun documentName(uri: Uri): String = getApplication<Application>().contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.take(180) else null
        }.orEmpty()

    fun openDocument(path: String, done: (String) -> Unit) = viewModelScope.launch {
        try {
            done(api.documentUrl(path, currentSession().access))
        } catch (_: IOException) {
            notices.tryEmit(R.string.error)
        }
    }

    fun sendMessage(thread: ChatThread, id: String, body: String, document: Uri?, done: () -> Unit) = viewModelScope.launch {
        try {
            val active = currentSession()
            val filePath = if (document == null) null else thread.documentPath(active.userId, id)
            val fileName = if (document == null || filePath == null) null else withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val type = resolver.getType(document)?.takeIf { it in documentMimeTypes } ?: throw InvalidDocument()
                val name = documentName(document).takeIf { it.isNotBlank() } ?: throw InvalidDocument()
                val bytes = resolver.openInputStream(document)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var count = input.read(buffer)
                    while (count >= 0) {
                        if (output.size() + count > DocumentLimit) throw InvalidDocument()
                        output.write(buffer, 0, count)
                        count = input.read(buffer)
                    }
                    output.toByteArray()
                } ?: throw InvalidDocument()
                api.uploadDocument(filePath, type, bytes, active.access)
                name
            }
            api.call("/rest/v1/${thread.table}", "POST", active.access,
                parameters = mapOf("on_conflict" to "id"), prefer = "resolution=ignore-duplicates",
                body = obj("id" to id, thread.column to thread.id, "sender_id" to active.userId, "body" to body.trim(),
                    "file_path" to filePath, "file_name" to fileName))
            done()
            fetchMessages(thread, chatVersion.get())
        } catch (_: InvalidDocument) {
            notices.tryEmit(R.string.invalid_document)
        } catch (_: IOException) {
            notices.tryEmit(R.string.error)
        } catch (_: SecurityException) {
            notices.tryEmit(R.string.invalid_document)
        }
    }
}
