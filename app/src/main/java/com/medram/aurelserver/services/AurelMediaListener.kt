package com.medram.aurelserver.services

import android.service.notification.NotificationListenerService

/**
 * Empty on purpose: Android only lets an app read other players' media sessions when it holds notification access,
 * and that access is given to a [NotificationListenerService]. [ExternalPlayback] does the reading.
 */
class AurelMediaListener : NotificationListenerService()
