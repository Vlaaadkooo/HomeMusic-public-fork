package com.eddyizm.tempus.service

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaNotification

@UnstableApi
class MediaService : BaseMediaService() {
    override fun createMediaNotificationProvider(): MediaNotification.Provider =
        HomeMusicNotificationProvider(this)
}
