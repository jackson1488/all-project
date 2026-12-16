package org.diary.college

import android.os.Bundle
import androidx.core.view.WindowCompat
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import java.time.Instant

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val model: DiaryModel = viewModel()
            DiaryLanguage(model) {
                DiaryApp(model) { dark ->
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = !dark
                    controller.isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF365241), onPrimary = Color.White,
    primaryContainer = Color(0xFFDFEBE1), onPrimaryContainer = Color(0xFF193529),
    secondary = Color(0xFF72563D), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF1E7D9), onSecondaryContainer = Color(0xFF493320),
    background = Color(0xFFFAF8F3), onBackground = Color(0xFF252620),
    surface = Color(0xFFFFFDF9), onSurface = Color(0xFF252620),
    surfaceContainer = Color(0xFFF1EEE7), surfaceVariant = Color(0xFFEAE6DC),
    onSurfaceVariant = Color(0xFF59594F), outline = Color(0xFF777568),
    outlineVariant = Color(0xFFD7D2C4)
)
private val Dark = darkColorScheme(
    primary = Color(0xFFAFCEB9), onPrimary = Color(0xFF163626),
    primaryContainer = Color(0xFF2D4435), onPrimaryContainer = Color(0xFFDBEADF),
    secondary = Color(0xFFE5C4A2), onSecondary = Color(0xFF412B18),
    secondaryContainer = Color(0xFF40352B), onSecondaryContainer = Color(0xFFF3DFC9),
    background = Color(0xFF1B1C18), onBackground = Color(0xFFF1EDE3),
    surface = Color(0xFF242521), onSurface = Color(0xFFF1EDE3),
    surfaceContainer = Color(0xFF2D2E28), surfaceVariant = Color(0xFF35362E),
    onSurfaceVariant = Color(0xFFCBC6B9), outline = Color(0xFF9A9487),
    outlineVariant = Color(0xFF49473E)
)

private val baseTypography = Typography()
private val bookTypography = baseTypography.copy(
    displayMedium = baseTypography.displayMedium.copy(fontFamily = FontFamily.Serif),
    headlineMedium = baseTypography.headlineMedium.copy(fontFamily = FontFamily.Serif),
    headlineSmall = baseTypography.headlineSmall.copy(fontFamily = FontFamily.Serif),
    titleLarge = baseTypography.titleLarge.copy(fontFamily = FontFamily.Serif)
)
private val bookShapes = Shapes(
    extraSmall = RoundedCornerShape(9.dp),
    small = RoundedCornerShape(13.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private data class Tab(val route: String, val label: Int, val icon: ImageVector)
private val Home = Tab("home", R.string.today, Icons.Default.Home)
private val Schedule = Tab("schedule", R.string.schedule, Icons.Default.CalendarMonth)
private val Journal = Tab("journal", R.string.journal, Icons.Default.MenuBook)
private val Reports = Tab("reports", R.string.reports, Icons.Default.Assessment)
private val Chats = Tab("chats", R.string.messages, Icons.AutoMirrored.Filled.Chat)

@Composable
private fun DiaryApp(model: DiaryModel, onAppearance: (Boolean) -> Unit) {
    val dark = model.theme == "dark" || model.theme == "system" && isSystemInDarkTheme()
    SideEffect { onAppearance(dark) }
    val resources by rememberUpdatedState(LocalContext.current.resources)
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        model.notices.collect { message -> snackbar.showSnackbar(resources.getString(message)) }
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = bookTypography, shapes = bookShapes) {
        if (model.mustChangePassword) {
            Scaffold { padding ->
                Column(
                    Modifier.fillMaxSize().padding(padding).imePadding()
                        .verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    SectionTitle(stringResource(R.string.set_new_password))
                    PasswordFields(model)
                    TextButton(onClick = model::logout, enabled = !model.changingPassword) {
                        Text(stringResource(R.string.sign_out))
                    }
                }
            }
            return@MaterialTheme
        }
        AnimatedContent(
            targetState = if (model.profile == null) null else model.userId,
            transitionSpec = { fadeIn(tween(260, delayMillis = 60)) togetherWith fadeOut(tween(150)) },
            label = "diary-session"
        ) { userId ->
            if (userId == null) {
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    if (model.starting) {
                        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        SignIn(model, Modifier.padding(padding).consumeWindowInsets(padding))
                    }
                }
            } else {
                key(userId) { DiaryShell(model, snackbar) }
            }
        }
    }
}

internal val LocalDiaryTopInset = compositionLocalOf { 0.dp }

@Composable
internal fun Modifier.matteDiaryHeader(haze: HazeState): Modifier {
    val surface = MaterialTheme.colorScheme.background
    return hazeEffect(haze, style = HazeDefaults.style(backgroundColor = surface, blurRadius = 24.dp)) {
        progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f,
            preferPerformance = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiaryShell(model: DiaryModel, snackbar: SnackbarHostState) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "home"
    val tabs = if (model.teacher) listOf(Home, Schedule, Journal, Reports, Chats)
        else listOf(Home, Schedule, Journal.copy(label = R.string.grades), Chats)
    val showTabs = tabs.any { it.route == route }
    val title = tabs.find { it.route == route }?.label ?: when {
        route == "settings" -> R.string.settings
        route.startsWith("group/") -> R.string.journal
        route.startsWith("student/") -> R.string.grade
        route.startsWith("lesson/") -> R.string.journal
        else -> R.string.messages
    }
    val conversationTitle = when {
        route.startsWith("chat/") -> entry?.arguments?.getString("contact")?.let { contactId ->
            model.contacts.firstOrNull { it.id() == contactId }?.text("name")
        }?.takeIf { it.isNotBlank() }
        route.startsWith("groupchat/") -> entry?.arguments?.getString("id")?.let(model::group)
            ?.takeIf { it.isNotBlank() }
        else -> null
    }
    val haze = remember { HazeState() }
    val pullState = rememberPullToRefreshState()
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
    var offlineHeight by remember { mutableIntStateOf(0) }
    val contentTop = top + if (model.online) 0.dp else with(density) { offlineHeight.toDp() }

    LifecycleStartEffect(model) {
        val job = model.watchJournal()
        onStopOrDispose { job.cancel() }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showTabs) NavigationBar {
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
        val bottomInsets = if (showTabs) Modifier else Modifier.navigationBarsPadding()
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).then(bottomInsets)) {
            CompositionLocalProvider(LocalDiaryTopInset provides contentTop) {
                PullToRefreshBox(
                    isRefreshing = model.pullingToRefresh,
                    onRefresh = {
                        model.refresh(showIndicator = true)
                        if (route == "chats") model.loadContacts()
                        if (route.startsWith("chat/") || route.startsWith("groupchat/")) {
                            entry?.arguments?.getString("id")?.let {
                                model.refreshChat(ChatThread(it, group = route.startsWith("groupchat/")))
                            }
                        }
                    },
                    state = pullState,
                    modifier = Modifier.fillMaxSize().hazeSource(haze),
                    indicator = {
                        PullToRefreshDefaults.Indicator(
                            state = pullState,
                            isRefreshing = model.pullingToRefresh,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = contentTop)
                        )
                    }
                ) {
                    NavHost(nav, "home", Modifier.fillMaxSize().edgeSwipeBack(route != "home") { nav.popBackStack() }, enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() }, popEnterTransition = { fadeIn() }, popExitTransition = { fadeOut() }) {
                        composable("home") { Dashboard(model) { nav.navigate("lesson/$it") } }
                        composable("schedule") { ScheduleScreen(model) { nav.navigate("lesson/$it") } }
                        composable("journal") {
                            if (model.teacher) GroupsScreen(model) { nav.navigate("group/$it") }
                            else MarksOverview(model, model.tables["students"]?.firstOrNull()?.id().orEmpty())
                        }
                        composable("group/{id}") { screen ->
                            TeachingJournal(model, screen.arguments?.getString("id").orEmpty()) { nav.navigate("student/$it") }
                        }
                        composable("student/{id}") {
                            MarksOverview(model, it.arguments?.getString("id").orEmpty())
                        }
                        composable("lesson/{id}") {
                            val id = it.arguments?.getString("id").orEmpty()
                            if (model.teacher) LessonRegister(model, id)
                            else Feed { item { model.row("lessons", id)?.let { lesson -> ScheduleLesson(model, lesson) } } }
                        }
                        composable("reports") { ReportsScreen(model) }
                        composable("chats") {
                            ContactsScreen(model, { id, contact -> nav.navigate("chat/$id/$contact") }, { nav.navigate("groupchat/$it") })
                        }
                        composable("chat/{id}/{contact}") {
                            ConversationScreen(model, ChatThread(it.arguments?.getString("id").orEmpty()))
                        }
                        composable("groupchat/{id}") {
                            ConversationScreen(model, ChatThread(it.arguments?.getString("id").orEmpty(), group = true))
                        }
                        composable("settings") { SettingsScreen(model) }
                    }
                }
            }
            Column(Modifier.align(Alignment.TopCenter)) {
                CenterAlignedTopAppBar(
                    title = { Text(conversationTitle ?: stringResource(title), fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.matteDiaryHeader(haze),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    navigationIcon = {
                        if (!showTabs) IconButton(onClick = { nav.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                    actions = {
                        if (route == "home") IconButton(onClick = { nav.navigate("settings") }) {
                            Icon(Icons.Default.Settings, stringResource(R.string.settings))
                        }
                    }
                )
                if (!model.online) {
                    Surface(
                        Modifier.onSizeChanged { offlineHeight = it.height },
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(stringResource(R.string.offline))
                            if (model.savedAt != 0L) Text(stringResource(R.string.last_sync,
                                displayTime(Instant.ofEpochMilli(model.savedAt).toString())),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.edgeSwipeBack(enabled: Boolean, onBack: () -> Unit): Modifier = pointerInput(enabled, onBack) {
    if (!enabled) return@pointerInput
    val edgeWidth = 32.dp.toPx()
    val swipeDistance = 88.dp.toPx()
    var startedAtEdge = false
    var distance = 0f
    detectHorizontalDragGestures(
        onDragStart = { point ->
            startedAtEdge = point.x <= edgeWidth
            distance = 0f
        },
        onHorizontalDrag = { change, dragAmount ->
            if (startedAtEdge && dragAmount > 0) {
                distance += dragAmount
                if (distance >= swipeDistance) {
                    startedAtEdge = false
                    change.consume()
                    onBack()
                }
            }
        },
        onDragEnd = { startedAtEdge = false },
        onDragCancel = { startedAtEdge = false }
    )
}

@Composable
private fun SettingsScreen(model: DiaryModel) {
    var passwordOpen by remember { mutableStateOf(false) }
    if (passwordOpen) {
        AlertDialog(
            onDismissRequest = { if (!model.changingPassword) passwordOpen = false },
            title = { Text(stringResource(R.string.change_password)) },
            text = { PasswordFields(model) { passwordOpen = false } },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { passwordOpen = false }, enabled = !model.changingPassword) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 20.dp, end = 20.dp, bottom = 20.dp, top = LocalDiaryTopInset.current + 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionTitle(stringResource(R.string.theme))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("system" to R.string.system, "light" to R.string.light, "dark" to R.string.dark).forEach { (value, label) ->
                FilterChip(selected = model.theme == value, onClick = { model.setAppearance(value) },
                    label = { Text(stringResource(label)) })
            }
        }
        SectionTitle(stringResource(R.string.language))
        val current = LocalConfiguration.current.locales[0].language
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            diaryLanguages.forEach { (code, name) ->
                FilterChip(selected = current == code, onClick = {
                    model.selectLanguage(code)
                }, label = { Text(name) })
            }
        }
        OutlinedButton(onClick = {
            model.dismissPasswordError()
            passwordOpen = true
        }, enabled = model.online && !model.busy) { Text(stringResource(R.string.change_password)) }
        OutlinedButton(onClick = model::logout) { Text(stringResource(R.string.sign_out)) }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}
