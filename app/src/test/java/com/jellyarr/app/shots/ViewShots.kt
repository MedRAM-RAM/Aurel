package com.jellyarr.app.shots

import com.jellyarr.app.LibraryTabView
import com.jellyarr.app.ProwlarrTabView
import com.jellyarr.app.RadarrTabView
import com.jellyarr.app.SonarrTabView
import com.jellyarr.app.TransmissionTabView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ViewShots {
    @Test fun sonarr() { val a = Shots.activity(); Shots.view(a, "sonarr_now", SonarrTabView(a).root) }
    @Test fun radarr() { val a = Shots.activity(); Shots.view(a, "radarr_now", RadarrTabView(a).root) }
    @Test fun library() { val a = Shots.activity(); Shots.view(a, "library_now", LibraryTabView(a).root) }
    @Test fun prowlarr() { val a = Shots.activity(); Shots.view(a, "prowlarr_now", ProwlarrTabView(a).root) }
    @Test fun transmission() { val a = Shots.activity(); Shots.view(a, "transmission_now", TransmissionTabView(a).root) }
}
