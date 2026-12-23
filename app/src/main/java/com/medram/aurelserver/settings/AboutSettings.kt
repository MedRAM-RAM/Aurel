package com.medram.aurelserver.settings

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.ScrollView
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.ServiceVersions
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.termux.BuildConfig
import com.termux.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings > About the app: the version, the links, what the app reports about itself, and the licences. */
class AboutSettings(private val kit: SettingsKit) {
    private val act = kit.act

    fun build(): View = LinesPage(act) { Page() }.build()

    @Composable
    private fun Page() {
        Group {
            Inside {
                Text(ltr("Aurel Server"), color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(F.tf("Version {0}", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"), color = Jx.text2, fontSize = 14.sp)
                Text(tr("Your own film and series server, on your phone."), color = Jx.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
        Group("Links") {
            OpenLine("Website", WEBSITE.removePrefix("https://"), R.drawable.ic_open_in_browser) { open(WEBSITE) }
            OpenLine("Source code", "GitHub", R.drawable.ic_puzzle) { open("https://github.com/MedRAM-RAM/Aurel") }
            OpenLine("Support the work", "Ko-fi", R.drawable.ic_kofi) { open("https://ko-fi.com/medram") }
        }
        Group("Versions of the services") {
            val mgr = MediaServiceManager.getInstance(act)
            val versions by produceState<Map<String, String>?>(null) { value = withContext(Dispatchers.IO) { ServiceVersions.read(act) } }
            for (id in SERVICES) {
                val version = versions?.get(id)
                when {
                    version != null -> SpecLine(ServiceLooks.title(id), ServiceLooks.program(id) + " " + version)
                    versions == null -> SpecLine(ServiceLooks.title(id), ServiceLooks.program(id))
                    else -> SpecLine(ServiceLooks.title(id), F.joinDot(ServiceLooks.program(id),
                        I18n.tr(if (mgr.getService(id)?.isInstalled == true) "Off" else "Not installed")), plain = true)
                }
            }
        }
        Group("What the app reports") {
            Inside {
                Text(tr("The app sends figures about itself so its author knows what to repair. They carry a random number, not your name."),
                    color = Jx.text2, fontSize = 14.sp)
                Text(tr("Sent: app and Android version, phone model, memory, storage and screen size, language, look, which services and players are used, and whether Trakt is connected."),
                    color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                Text(tr("Never sent: titles, file names, addresses, accounts, passwords or keys."), color = Jx.text2, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
        Group("Licences") {
            FigureLine("Open source parts", "The app and everything in it is free software.", LICENCES.size.toString()) {
                for ((name, licence) in LICENCES) SpecLine(name, licence)
            }
            OpenLine("Read the notices", icon = R.drawable.ic_info) { showText("Licences", LICENSES) }
            OpenLine("Licence of the typeface", "Readex Pro", R.drawable.ic_info) {
                showText("Licence of the typeface", runCatching { act.assets.open("licenses/readex_pro_ofl.txt").bufferedReader().use { it.readText() } }.getOrDefault(""))
            }
        }
    }

    private fun open(url: String) = try {
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: RuntimeException) {
        kit.toast(I18n.tr("Could not open the browser.") + "\n" + I18n.isolate(url))
    }

    private fun showText(title: String, text: String) {
        val tv = UiKit.body(act, text).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            setTextIsSelectable(true)
        }
        Widgets.dialog(act, title, null, ScrollView(act).apply { addView(tv) }, "CLOSE", 0, null, null, null)
    }

    internal companion object {
        private const val WEBSITE = "https://aurel.medram.win"
        private val SERVICES = listOf("jellyfin", "radarr", "sonarr", "transmission", "prowlarr")

        private val LICENCES = listOf(
            "Aurel Server" to "GPL 3.0", "Jellyfin" to "GPL 2.0", "FFmpeg" to "LGPL 2.1 / GPL 2.0", ".NET" to "MIT",
            "Radarr, Sonarr, Prowlarr" to "GPL 3.0", "Transmission" to "GPL 2.0 / 3.0", "qBittorrent" to "GPL 2.0",
            "libtorrent" to "BSD 3-Clause", "Qt" to "LGPL 3.0", "Python" to "PSF 2.0",
            "FlareSolverr" to "MIT", "Termux" to "Apache 2.0", "Readex Pro" to "OFL 1.1",
        )

        const val LICENSES = "AUREL SERVER OPEN SOURCE LICENSES & NOTICES\n\n" +
            "1. Aurel Server (GPL-3.0)\n" +
            "Copyright (c) 2026 Aurel Server Contributors\n" +
            "Licensed under the GNU General Public License v3.0.\n\n" +
            "2. Jellyfin Server (GPL-2.0)\n" +
            "Copyright (c) Jellyfin Contributors\n" +
            "Licensed under the GNU General Public License v2.0.\n\n" +
            "3. FFmpeg (LGPL-2.1+ / GPL-2.0+)\n" +
            "Copyright (c) FFmpeg Developers\n\n" +
            "4. Microsoft .NET Runtime (MIT)\n" +
            "Copyright (c) .NET Foundation and Contributors\n\n" +
            "5. Transmission Daemon (GPL-2.0 / GPL-3.0)\n" +
            "Copyright (c) Transmission Project\n" +
            "qBittorrent-nox (GPL-2.0-or-later), optional download\n" +
            "Copyright (c) qBittorrent Project\n" +
            "It comes with libtorrent (BSD-3-Clause, Copyright Arvid Norberg), Qt 6 (LGPL-3.0, Copyright The Qt Company Ltd.), " +
            "Python 3.14 (PSF License 2, Copyright 2001 Python Software Foundation; All Rights Reserved) and Mozilla's list of certificate authorities (MPL-2.0)\n\n" +
            "6. Termux Android Environment (Apache-2.0)\n" +
            "Copyright (c) Termux Open Source Project\n\n" +
            "7. Servarr Stack (Radarr, Sonarr, Prowlarr) (GPL-3.0)\n" +
            "Copyright (c) Servarr Development Team\n\n" +
            "8. FlareSolverr Proxy (MIT)\n" +
            "Copyright (c) FlareSolverr Contributors\n" +
            "Licensed under the MIT License.\n\n" +
            "9. Readex Pro, the typeface of the app (SIL Open Font License 1.1)\n" +
            "Copyright 2018 The Readex Pro Project Authors (https://github.com/ThomasJockin/readexpro)\n\n" +
            "10. Legal & Anti-Piracy Policy\n" +
            "Aurel Server is a personal homelab management utility and does not host, index, or distribute copyrighted media. End users are solely responsible for ensuring compliance with all applicable copyright and intellectual property laws.\n\n" +
            "11. AI-Assisted Development Disclosure\n" +
            "Aurel Server is developed and maintained with the assistance of artificial intelligence systems (Google DeepMind Antigravity and Gemini CLI) and empirically verified on physical hardware.\n"
    }
}
