package org.diary.college

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import java.time.Instant

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { DiaryApp(viewModel()) }
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF174FC5), onPrimary = Color.White,
    primaryContainer = Color(0xFFDEE8FF), onPrimaryContainer = Color(0xFF0D2855),
    background = Color(0xFFF4F6FB), surface = Color(0xFFFAFAFF),
    surfaceContainer = Color(0xFFEBEFF8), secondaryContainer = Color(0xFFDFE9FA),
    onBackground = Color(0xFF172337), onSurface = Color(0xFF172337)
)
private val Dark = darkColorScheme(
    primary = Color(0xFFADC6FF), onPrimary = Color(0xFF102F65),
    primaryContainer = Color(0xFF25477E), onPrimaryContainer = Color(0xFFE3EBFF),
    background = Color(0xFF101827), surface = Color(0xFF172234),
    surfaceContainer = Color(0xFF202E44), secondaryContainer = Color(0xFF2A3D5C)
)

private data class Tab(val route: String, val label: Int, val icon: ImageVector)
private val Home = Tab("home", R.string.today, Icons.Default.Home)
private val Schedule = Tab("schedule", R.string.schedule, Icons.Default.CalendarMonth)
private val Journal = Tab("journal", R.string.journal, Icons.Default.MenuBook)
private val Reports = Tab("reports", R.string.reports, Icons.Default.Assessment)
private val Chats = Tab("chats", R.string.chats, Icons.AutoMirrored.Filled.Chat)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiaryApp(model: DiaryModel) {
    val colors = if (model.theme == "dark" || model.theme == "system" && isSystemInDarkTheme()) Dark else Light
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model, context) {
        model.notices.collect { message -> snackbar.showSnackbar(context.getString(message)) }
    }
    MaterialTheme(colorScheme = colors) {
        if (model.profile == null) {
            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                if (model.starting) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                } else Login(model, Modifier.padding(padding))
            }
            return@MaterialTheme
        }

        key(model.userId) {
            val nav = rememberNavController()
            val entry by nav.currentBackStackEntryAsState()
            val route = entry?.destination?.route ?: "home"
            val tabs = if (model.teacher) listOf(Home, Schedule, Journal, Reports, Chats)
                else listOf(Home, Schedule, Journal, Chats)
            val title = tabs.find { it.route == route }?.label ?: when {
                route == "settings" -> R.string.settings
                route.startsWith("group/") -> R.string.students
                route.startsWith("student/") -> R.string.grade
                route.startsWith("lesson/") -> R.string.journal
                else -> R.string.chats
            }
            Scaffold(
                topBar = {
                    TopAppBar(title = { Text(stringResource(title), fontWeight = FontWeight.SemiBold) },
                        navigationIcon = {
                            if (route != "home") IconButton(onClick = { nav.popBackStack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                        },
                        actions = {
                            IconButton(onClick = model::refresh, enabled = !model.busy) {
                                Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
                            }
                            if (route != "settings") IconButton(onClick = { nav.navigate("settings") }) {
                                Icon(Icons.Default.Settings, stringResource(R.string.settings))
                            }
                        }
                    )
                },
                bottomBar = {
                    if (tabs.any { it.route == route }) NavigationBar {
                        tabs.forEach { tab ->
                            NavigationBarItem(selected = route == tab.route, onClick = {
                                if (route != tab.route) nav.navigate(tab.route) {
                                    popUpTo("home") { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }, icon = { Icon(tab.icon, null) }, label = { Text(stringResource(tab.label)) },
                                alwaysShowLabel = false)
                        }
                    }
                },
                snackbarHost = { SnackbarHost(snackbar) }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!model.online) {
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(stringResource(R.string.offline))
                                if (model.savedAt != 0L) Text(stringResource(R.string.last_sync,
                                    displayTime(Instant.ofEpochMilli(model.savedAt).toString())),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    NavHost(nav, "home", Modifier.weight(1f), enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() }, popEnterTransition = { fadeIn() }, popExitTransition = { fadeOut() }) {
                        composable("home") { Dashboard(model) { nav.navigate("lesson/$it") } }
                        composable("schedule") { ScheduleScreen(model) { nav.navigate("lesson/$it") } }
                        composable("journal") {
                            if (model.teacher) GroupsScreen(model) { nav.navigate("group/$it") }
                            else MarksOverview(model, model.tables["students"]?.firstOrNull()?.id().orEmpty())
                        }
                        composable("group/{id}") { screen ->
                            StudentsScreen(model, screen.arguments?.getString("id").orEmpty()) { nav.navigate("student/$it") }
                        }
                        composable("student/{id}") {
                            MarksOverview(model, it.arguments?.getString("id").orEmpty())
                        }
                        composable("lesson/{id}") {
                            LessonRegister(model, it.arguments?.getString("id").orEmpty())
                        }
                        composable("reports") { ReportsScreen(model) }
                        composable("chats") {
                            ContactsScreen(model) { id, contact -> nav.navigate("chat/$id/$contact") }
                        }
                        composable("chat/{id}/{contact}") {
                            ConversationScreen(model, it.arguments?.getString("id").orEmpty(),
                                it.arguments?.getString("contact").orEmpty())
                        }
                        composable("settings") { SettingsScreen(model) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Login(model: DiaryModel, modifier: Modifier) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.email)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.password)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Button(onClick = { model.login(email, password) }, enabled = !model.busy && email.isNotBlank() && password.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sign_in)) }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SettingsScreen(model: DiaryModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionTitle(stringResource(R.string.theme))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("system" to R.string.system, "light" to R.string.light, "dark" to R.string.dark).forEach { (value, label) ->
                FilterChip(selected = model.theme == value, onClick = { model.setAppearance(value) },
                    label = { Text(stringResource(label)) })
            }
        }
        SectionTitle(stringResource(R.string.language))
        val current = AppCompatDelegate.getApplicationLocales()[0]?.language.orEmpty()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ky" to "Кыргызча", "ru" to "Русский", "en" to "English").forEach { (code, name) ->
                FilterChip(selected = current == code, onClick = {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
                }, label = { Text(name) })
            }
        }
        OutlinedButton(onClick = model::logout) { Text(stringResource(R.string.sign_out)) }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}
