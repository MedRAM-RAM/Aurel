package com.medram.aurelserver.ui.setup

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.install.DownloadSizes
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.permissions.PhoneMakerScreens
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.settings.ResultLine
import com.medram.aurelserver.settings.StateLine
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxFont
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something the phone lacks, said on the first screen; [button] helps with it. */
internal class PhoneProblem(val title: String, val text: String, val button: String?, val onClick: () -> Unit)

/** Step 1: the five programs, how much they download, and what the phone lacks. */
@Composable
internal fun WhatIsInstalled(problems: List<PhoneProblem>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(tr("These are installed and linked for you"), color = Jx.text2, fontSize = 15.sp)
        Row(Modifier.fillMaxWidth()) {
            for (id in DownloadSizes.SETUP) Column(Modifier.weight(1f).padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(ServiceLooks.iconRes(id)), contentDescription = null, modifier = Modifier.size(48.dp))
                val name = tr(ServiceLooks.title(id))
                BasicText(name, maxLines = if (' ' in name) 2 else 1, modifier = Modifier.padding(top = 8.dp),
                    style = TextStyle(color = Jx.text, fontFamily = JxFont, textAlign = TextAlign.Center, lineHeight = 1.3.em),
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 13.sp, stepSize = 0.5.sp))
            }
        }
        if (problems.isEmpty()) Text(F.tf("About {0}, best on Wi-Fi", ltr(sizeLabel())), color = Jx.muted, fontSize = 13.sp)
        else Group {
            for (p in problems) ResultLine(p.title, p.text, false, p.button, p.onClick)
        }
    }
}

/** "390 MB": what the whole setup downloads; the real sizes replace the usual ones as the servers answer. */
@Composable
private fun sizeLabel(): String {
    var bytes by remember { mutableLongStateOf(DownloadSizes.setupTotal()) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { DownloadSizes.SETUP.forEach { DownloadSizes.fetch(it) } }
        bytes = DownloadSizes.setupTotal()
    }
    return "${(bytes + 5_000_000) / 10_000_000 * 10} MB"
}

/** What is typed in step 2. It outlives the step, so going back and forth loses nothing. */
internal class LoginForm(user: String = "", pass: String = "") {
    var user by mutableStateOf(user)
    var pass by mutableStateOf(pass)
    /** An account that came back with a backup is used instead of a new one. */
    var existing by mutableStateOf(false)
    var userError by mutableStateOf<String?>(null)
    var passError by mutableStateOf<String?>(null)
    var checking by mutableStateOf(false)

    /** Says what is wrong under the field it belongs to. */
    fun isValid(): Boolean {
        userError = UnifiedAccount.validate(user.trim(), "valid-password")
        passError = if (userError == null) UnifiedAccount.validate(user.trim(), pass) else null
        return userError == null && passError == null
    }
}

/** Step 2: one name and one password for everything. */
@Composable
internal fun Login(form: LoginForm, canSignIn: Boolean, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canSignIn) SegmentedTabs(listOf(tr("Create an account"), tr("Sign in")), if (form.existing) 1 else 0,
            { form.existing = it == 1; form.userError = null; form.passError = null })
        Field("Username", form.user, { form.user = it; form.userError = null }, form.userError,
            if (form.existing) null else "English letters and digits, at least 3")
        var hidden by remember { mutableStateOf(form.existing) }   // shown while it is made up: a typo would lock the user out
        Field("Password", form.pass, { form.pass = it; form.passError = null }, form.passError,
            if (form.existing) null else "At least 6 letters or digits", hidden, onDone) {
            RoundIconButton(R.drawable.ic_eye, tr(if (hidden) "Show password" else "Hide password"), { hidden = !hidden },
                tint = if (hidden) Jx.muted else Jx.accent)
        }
    }
}

/** A field for a name or a password: Latin and left to right, on the side the language starts at. */
@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, error: String?, hint: String?, hidden: Boolean = false,
                  onDone: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, isError = error != null,
        label = { Text(tr(label)) },
        supportingText = (error ?: hint)?.let { { Text(tr(it), fontSize = 13.sp) } },
        textStyle = LocalTextStyle.current.copy(fontSize = 17.sp, textDirection = TextDirection.Ltr, textAlign = if (rtl) TextAlign.Right else TextAlign.Left),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
            keyboardType = if (onDone != null) KeyboardType.Password else KeyboardType.Ascii,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Step 3 and Settings > Startup & permissions: what Android has to allow, each with its button until it is allowed. */
@Composable
internal fun PermissionLines(act: Activity, s: AppPermissionManager.PermissionStatus, autostart: Boolean, onBattery: () -> Unit) {
    StateLine("Files", "Movies and series are kept there.", s.storageGranted, "Allowed", "Allow") { AppPermissionManager.requestStorage(act) }
    StateLine("Work in the background", "The server stays on while the screen is off.", s.batteryExempted, "Allowed", "Allow", onBattery)
    StateLine("Notifications", "They show that the server is on.", s.notificationGranted, "Allowed", "Allow") { AppPermissionManager.requestNotification(act) }
    if (autostart) {
        var opened by remember { mutableStateOf(SetupState.autostartConfirmed(act)) }
        StateLine("Start by itself", "Choose Aurel Server in the list that opens.", opened, "Allowed", "Open") {
            SetupState.setAutostartConfirmed(act)
            opened = true
            PhoneMakerScreens.open(act)
        }
    }
}
