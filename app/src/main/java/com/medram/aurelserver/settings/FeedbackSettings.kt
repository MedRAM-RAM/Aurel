package com.medram.aurelserver.settings

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.services.UserFeedback
import com.medram.aurelserver.ui.ThemedAlert
import com.termux.BuildConfig
import org.json.JSONObject
import java.util.UUID

object FeedbackSettings {
    /** [problem] starts a problem report with this text, after whatever the draft already holds. The user edits and sends it. */
    fun show(act: Activity, problem: String? = null) {
        val kit = SettingsKit(act)
        val prefs = act.getSharedPreferences("user_feedback_draft", Context.MODE_PRIVATE)
        if (problem != null) {
            val draft = prefs.getString("body", "").orEmpty()
            val body = if (problem in draft) draft else listOf(draft, problem).filter { it.isNotBlank() }.joinToString("\n\n")
            prefs.edit().putString("type", "bug").putString("body", body).apply()
        }
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(kit.dp(24), kit.dp(8), kit.dp(24), kit.dp(16))
            layoutDirection = act.window.decorView.layoutDirection
        }
        fun text(value: String) = TextView(act).apply {
            text = I18n.tr(value)
            textSize = 14f
            setTextColor(AppTheme.textSecondary())
            setPadding(0, kit.dp(8), 0, kit.dp(8))
        }
        val group = RadioGroup(act)
        val suggestion = RadioButton(act).apply { id = View.generateViewId(); text = I18n.tr("Suggestion") }
        val bug = RadioButton(act).apply { id = View.generateViewId(); text = I18n.tr("Report a problem") }
        listOf(suggestion, bug).forEach { button ->
            button.setTextColor(AppTheme.text())
            button.buttonTintList = ColorStateList.valueOf(AppTheme.accent())
            button.minHeight = kit.dp(48)
            group.addView(button)
        }
        group.check(if (prefs.getString("type", "suggestion") == "bug") bug.id else suggestion.id)
        content.addView(group)
        val label = text("Details")
        val input = EditText(act).apply {
            id = View.generateViewId()
            hint = I18n.tr("Describe your suggestion or the steps to reproduce the problem")
            setHintTextColor(AppTheme.textMuted())
            setTextColor(AppTheme.text())
            textSize = 16f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(UserFeedback.MAX_LENGTH))
            minLines = 4
            maxLines = 8
            setText(prefs.getString("body", ""))
        }
        label.labelFor = input.id
        content.addView(label)
        content.addView(input, LinearLayout.LayoutParams(-1, -2))
        val count = text("")
        content.addView(count)
        fun saveDraft() {
            prefs.edit().putString("body", input.text.toString())
                .putString("type", if (group.checkedRadioButtonId == bug.id) "bug" else "suggestion").apply()
            count.text = "${input.text.length} / ${UserFeedback.MAX_LENGTH}"
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { saveDraft() }
            override fun afterTextChanged(s: Editable?) {}
        })
        group.setOnCheckedChangeListener { _, _ -> saveDraft() }
        saveDraft()
        val device = JSONObject().put("brand", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("name", Build.MANUFACTURER + " " + Build.MODEL).put("android", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT.toString()).put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            .put("language", (if (Build.VERSION.SDK_INT >= 24) act.resources.configuration.locales[0] else @Suppress("DEPRECATION") act.resources.configuration.locale).toLanguageTag())
        content.addView(text("Your report includes the device manufacturer and model, Android version, app version, language and CPU architecture. Do not include passwords or API keys."))
        content.addView(TextView(act).apply {
            text = "${Build.MANUFACTURER} ${Build.MODEL}\nAndroid ${Build.VERSION.RELEASE} · SDK ${Build.VERSION.SDK_INT}\nAurel ${BuildConfig.VERSION_NAME} · ${device.getString("abi")} · ${device.getString("language")}"
            textDirection = View.TEXT_DIRECTION_LTR
            textSize = 12f
            setTextColor(AppTheme.textSecondary())
        })
        val status = text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        content.addView(status)
        val scroll = ScrollView(act).apply { addView(content) }
        val dialog = ThemedAlert(act).setTitle(I18n.tr("Share feedback"))
            .setView(scroll).setPositiveButton(I18n.tr("Send"), null)
            .setNegativeButton(I18n.tr("Cancel"), null).create()
        dialog.setOnShowListener {
            ThemedAlert.paint(dialog)
            val send = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            send.setOnClickListener {
                val body = input.text.toString().trim()
                if (!UserFeedback.validBody(body)) {
                    input.error = I18n.tr("Write between 10 and 4000 characters.")
                    input.requestFocus()
                    return@setOnClickListener
                }
                val type = if (group.checkedRadioButtonId == bug.id) "bug" else "suggestion"
                val fingerprint = "$type\n$body"
                val id = if (prefs.getString("pending_body", "") == fingerprint)
                    prefs.getString("pending_id", null) ?: UUID.randomUUID().toString()
                    else UUID.randomUUID().toString()
                prefs.edit().putString("pending_body", fingerprint).putString("pending_id", id).apply()
                val payload = JSONObject().put("id", id).put("type", type).put("body", body)
                    .put("version", BuildConfig.VERSION_NAME).put("version_code", BuildConfig.VERSION_CODE).put("device", device)
                send.isEnabled = false
                input.isEnabled = false
                suggestion.isEnabled = false
                bug.isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                dialog.setCancelable(false)
                status.text = I18n.tr("Sending…")
                kit.runBg {
                    val result = UserFeedback.submit(payload)
                    if (result == UserFeedback.Result.SENT) prefs.edit().clear().apply()
                    kit.ui {
                        if (!kit.isUiAlive || !dialog.isShowing) return@ui
                        if (result == UserFeedback.Result.SENT) {
                            dialog.dismiss()
                            kit.toast(I18n.tr("Your feedback was sent. Thank you!"))
                        } else {
                            send.isEnabled = true
                            input.isEnabled = true
                            suggestion.isEnabled = true
                            bug.isEnabled = true
                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                            dialog.setCancelable(true)
                            status.text = I18n.tr(if (result == UserFeedback.Result.RATE_LIMITED)
                                "Too many reports today. Your draft is saved; try again tomorrow."
                                else "Could not send. Your draft is saved. Check your connection and try again.")
                        }
                    }
                }
            }
        }
        kit.safeShow(dialog)
    }
}
