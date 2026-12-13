package com.medram.aurelserver.ui.shell

/** A button the current screen puts at the top of the app, next to the bell (refresh, settings...). */
class HeaderAction(val icon: Int, val label: String, val onClick: Runnable, val caption: String? = null)
