package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class JellyfinSubtitlesPluginTest {
    @Test
    public void versionsCompareNumerically() {
        assertEquals(0, JellyfinSubtitlesPlugin.compare("1.0.0.0", "1.0.0.0"));
        assertEquals(0, JellyfinSubtitlesPlugin.compare("1.0", "1.0.0.0"));
        assertTrue(JellyfinSubtitlesPlugin.compare("1.10.0.0", "1.9.0.0") > 0);
        assertTrue(JellyfinSubtitlesPlugin.compare("1.0.0.0", "1.0.0.1") < 0);
    }
}
