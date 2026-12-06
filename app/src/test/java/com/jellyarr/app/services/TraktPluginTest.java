package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class TraktPluginTest {
    private static String manifest() {
        return "[{\"guid\":\"other\",\"versions\":[{\"version\":\"99.0.0.0\",\"targetAbi\":\"10.11.0.0\",\"sourceUrl\":\"x\"}]},"
                + "{\"guid\":\"" + TraktPlugin.GUID + "\",\"versions\":["
                + "{\"version\":\"33.0.0.0\",\"targetAbi\":\"12.1.0.0\",\"sourceUrl\":\"u33\",\"checksum\":\"c33\"},"
                + "{\"version\":\"30.0.0.0\",\"targetAbi\":\"10.11.9.0\",\"sourceUrl\":\"u30\",\"checksum\":\"c30\"},"
                + "{\"version\":\"29.0.0.0\",\"targetAbi\":\"10.11.8.0\",\"sourceUrl\":\"u29\",\"checksum\":\"c29\"}]}]";
    }

    @Test
    public void picksTheNewestBuildForThisJellyfin() throws Exception {
        TraktPlugin.Build b = TraktPlugin.pick(manifest(), "10.11.11.0");
        assertEquals("30.0.0.0", b.version);
        assertEquals("u30", b.url);
        assertEquals("c30", b.md5);
    }

    @Test
    public void nothingWhenEveryBuildIsForANewerJellyfin() throws Exception {
        assertNull(TraktPlugin.pick(manifest(), "10.10.0.0"));
    }

    @Test
    public void md5IsLowerCaseHex() throws Exception {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", TraktPlugin.md5("abc".getBytes()));
    }
}
