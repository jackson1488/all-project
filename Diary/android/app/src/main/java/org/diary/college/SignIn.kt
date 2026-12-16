package org.diary.college

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

private val CardShape = RoundedCornerShape(24.dp)
private val FieldShape = RoundedCornerShape(18.dp)

private val SignInRole.label: Int
    get() = when (this) {
        SignInRole.Teacher -> R.string.teacher
        SignInRole.Student -> R.string.student
    }

private val SignInRole.icon: ImageVector
    get() = when (this) {
        SignInRole.Teacher -> Icons.Default.Badge
        SignInRole.Student -> Icons.Default.School
    }

@Composable
fun SignIn(model: DiaryModel, modifier: Modifier = Modifier) {
    val nav = rememberNavController()
    NavHost(
        navController = nav,
        startDestination = "choose-role",
        modifier = modifier.fillMaxSize(),
        enterTransition = {
            slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { it / 7 } + fadeIn(tween(250))
        },
        exitTransition = {
            slideOutHorizontally(tween(250, easing = FastOutSlowInEasing)) { -it / 12 } + fadeOut(tween(190))
        },
        popEnterTransition = {
            slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it / 12 } + fadeIn(tween(220))
        },
        popExitTransition = {
            slideOutHorizontally(tween(270, easing = FastOutSlowInEasing)) { it / 7 } + fadeOut(tween(210))
        }
    ) {
        composable("choose-role") {
            EntryScreen(model) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(stringResource(R.string.sign_in_title), style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.choose_role), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SignInRole.entries.forEach { role ->
                        RoleCard(role) {
                            model.dismissSignInError()
                            nav.navigate(role.value) { launchSingleTop = true }
                        }
                    }
                }
            }
        }
        SignInRole.entries.forEach { role ->
            composable(role.value) {
                EntryScreen(model, back = { nav.popBackStack() }) {
                    Credentials(model, role)
                }
            }
        }
    }
}

@Composable
private fun EntryScreen(model: DiaryModel, back: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val haze = remember { HazeState() }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.fillMaxSize().hazeSource(haze).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(Modifier.widthIn(max = 480.dp).fillMaxWidth()
                    .padding(start = 22.dp, end = 22.dp, bottom = 28.dp, top = 64.dp)) {
                    Spacer(Modifier.height(if (back == null) 48.dp else 22.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Surface(Modifier.size(60.dp), shape = RoundedCornerShape(20.dp),
                            color = colorResource(R.color.launcher_background)) {
                            Image(painterResource(R.drawable.diary_foreground), contentDescription = null,
                                modifier = Modifier.fillMaxSize())
                        }
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(30.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp), content = content)
                }
            }
            Box(Modifier.fillMaxWidth().matteDiaryHeader(haze), contentAlignment = Alignment.TopCenter) {
                Row(
                    Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 22.dp).heightIn(min = 64.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (back == null) Spacer(Modifier.size(48.dp)) else {
                        IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    }
                    LanguageMenu(model)
                }
            }
        }
    }
}

@Composable
private fun LanguageMenu(model: DiaryModel) {
    var expanded by remember { mutableStateOf(false) }
    val active = LocalConfiguration.current.locales[0].language
    val label = diaryLanguages.firstOrNull { it.first == active }?.second ?: "English"
    Box {
        OutlinedButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)) {
            Icon(Icons.Default.Language, contentDescription = stringResource(R.string.language), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            diaryLanguages.forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    expanded = false
                    model.selectLanguage(code)
                })
            }
        }
    }
}

@Composable
private fun RoleCard(role: SignInRole, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val teacher = role == SignInRole.Teacher
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor =
            if (teacher) colors.primaryContainer else colors.secondaryContainer)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = FieldShape, color = colors.surface, modifier = Modifier.size(46.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(role.icon, contentDescription = null, tint = colors.primary)
                }
            }
            Spacer(Modifier.width(14.dp))
            Text(stringResource(role.label), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

@Composable
private fun Credentials(model: DiaryModel, role: SignInRole) {
    var login by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val validLogin = normalizedLogin(login, role) != null
    val canSubmit = validLogin && password.isNotEmpty() && !model.busy
    val submit: () -> Unit = {
        if (canSubmit) {
            focus.clearFocus()
            model.login(login, password, role)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(stringResource(role.label), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.enter_credentials), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    OutlinedCard(
        shape = CardShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            DiaryField(
                value = login, onValueChange = { login = it.take(64); model.dismissSignInError() },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(if (acceptsStudentName(role)) R.string.name_or_username else R.string.username)) },
                leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                keyboardOptions = KeyboardOptions(keyboardType = if (acceptsStudentName(role)) KeyboardType.Text else KeyboardType.Ascii,
                    imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                isError = login.isNotBlank() && !validLogin,
                enabled = !model.busy
            )
            DiaryField(
                value = password, onValueChange = { password = it; model.dismissSignInError() },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.password)) },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { revealed = !revealed }) {
                        Icon(
                            if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            stringResource(if (revealed) R.string.hide_password else R.string.show_password)
                        )
                    }
                },
                visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                enabled = !model.busy
            )
            val error = model.signInError
            AnimatedVisibility(error != null) {
                error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            Button(onClick = submit, enabled = canSubmit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = FieldShape) {
                if (model.busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary)
                } else {
                    Text(stringResource(R.string.sign_in), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
