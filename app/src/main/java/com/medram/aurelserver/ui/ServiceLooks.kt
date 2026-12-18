package com.medram.aurelserver.ui

import com.medram.aurelserver.ThemedGradient
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.model.ServiceState.*
import com.termux.R
import java.util.Locale

/** How a service looks: its logo, brand colour and the colour of its state. */
object ServiceLooks {
    @JvmStatic
    fun iconRes(serviceId: String?): Int = when (serviceId?.lowercase(Locale.ROOT)) {
        "radarr" -> R.drawable.logo_radarr
        "sonarr" -> R.drawable.logo_sonarr
        "prowlarr" -> R.drawable.logo_prowlarr
        "transmission" -> if (com.medram.aurelserver.services.QBit.activeSlot()) R.drawable.logo_qbittorrent else R.drawable.logo_transmission
        "qbittorrent" -> R.drawable.logo_qbittorrent
        "transmission-daemon" -> R.drawable.logo_transmission
        else -> R.drawable.logo_jellyfin
    }

    /** True for the full-colour original service logos; they are never tinted. */
    @JvmStatic
    fun isColorLogo(res: Int): Boolean = res == R.drawable.logo_jellyfin || res == R.drawable.logo_radarr ||
        res == R.drawable.logo_sonarr || res == R.drawable.logo_prowlarr || res == R.drawable.logo_transmission ||
        res == R.drawable.logo_qbittorrent

    /** Colour logo: full colour when active, desaturated and faded when off. */
    @JvmStatic
    fun applyColorLogoState(iv: ImageView, active: Boolean) {
        if (active) {
            iv.clearColorFilter()
            iv.alpha = 1f
        } else {
            iv.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
            iv.alpha = 0.4f
        }
    }

    @JvmStatic
    fun brandColor(serviceId: String?): Int = DashboardPresenter.getServiceBrandColor(serviceId)

    /** 0 = off, 1 = starting, 2 = running OK, 3 = failed. */
    @JvmStatic
    fun category(state: ServiceState?): Int = when (state) {
        RUNNING, API_READY -> 2
        STARTING, PROCESS_READY, SOCKET_READY, RECOVERING, INSTALLING, UPDATING -> 1
        FAILED, ERROR, CRASH_LOOP_PROTECTION, UNHEALTHY -> 3
        else -> 0
    }

    /** Text colour for a state: success, warning or danger, plain text when off. */
    @JvmStatic
    fun stateTint(state: ServiceState?): Int = when (category(state)) {
        2 -> AppTheme.success()
        1 -> AppTheme.warning()
        3 -> AppTheme.danger()
        else -> AppTheme.text()
    }

    /** Like [stateTint], but the brand colour while running. */
    @JvmStatic
    fun brandTint(serviceId: String?, state: ServiceState?): Int =
        if (category(state) == 2) brandColor(serviceId) else stateTint(state)

    /** Home logo state: faded grey when off; brand-coloured logo inside a yellow / green / red ring otherwise. */
    @JvmStatic
    fun applyTileState(icon: ImageView, category: Int, brand: Int) {
        val ring = when (category) {
            1 -> AppTheme.warning()
            2 -> AppTheme.success()
            3 -> AppTheme.danger()
            else -> 0
        }
        when {
            "logo" == icon.tag -> applyColorLogoState(icon, category != 0)
            category == 0 -> {
                com.medram.aurelserver.Retheme.tint(icon) { AppTheme.textMuted() }
                icon.alpha = 0.45f
            }
            else -> {
                icon.setColorFilter(brand)
                icon.alpha = 1f
            }
        }
        val tile = icon.parent as? View ?: return
        if (category == 0) {
            tile.background = null
        } else {
            val dp = { v: Int -> UiKit.dp(icon.context, v.toFloat()) }
            tile.background = ThemedGradient().apply {
                shape = GradientDrawable.OVAL
                setColor((ring and 0x00FFFFFF) or 0x26000000)
                setStroke(dp(2), ring)
            }
            tile.elevation = (if (category == 1) dp(2) else dp(3)).toFloat()
        }
    }
}
