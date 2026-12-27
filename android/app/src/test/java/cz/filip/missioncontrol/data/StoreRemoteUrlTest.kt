package cz.filip.missioncontrol.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StoreRemoteUrlTest {
    @Test fun deadHlubocepyMigratesToDomlab() {
        assertEquals("https://events.domlab.cz", Store.migrateRemoteUrl("https://mc.hlubocepy.site"))
        assertEquals("https://events.domlab.cz", Store.migrateRemoteUrl("https://hlubocepy.site"))
        assertEquals("https://events.domlab.cz", Store.migrateRemoteUrl("https://MC.HLUBOCEPY.SITE/api/events"))
    }

    @Test fun customRemotePreserved() {
        assertEquals("https://events.domlab.cz", Store.migrateRemoteUrl("https://events.domlab.cz"))
        assertEquals("https://example.com:8443", Store.migrateRemoteUrl("https://example.com:8443"))
        assertEquals("", Store.migrateRemoteUrl(""))
    }

    @Test fun resolvePrefersStoredThenBuildThenDefault() {
        // Stored dead value migrates even when the public build carries no address.
        assertEquals("https://events.domlab.cz", Store.resolveRemoteUrl("https://mc.hlubocepy.site", ""))
        // Stored custom value wins over the build address.
        assertEquals("https://example.com", Store.resolveRemoteUrl("https://example.com", "https://events.domlab.cz"))
        // No stored value: build address, itself migrated if dead.
        assertEquals("https://events.domlab.cz", Store.resolveRemoteUrl(null, "https://mc.hlubocepy.site"))
        assertEquals("https://example.com", Store.resolveRemoteUrl(null, "https://example.com"))
        // Nothing stored and public build: domlab.cz default.
        assertEquals("https://events.domlab.cz", Store.resolveRemoteUrl(null, ""))
        assertEquals("https://events.domlab.cz", Store.resolveRemoteUrl("  ", ""))
    }
}

class StoreEventBasesTest {
    @Test fun testServerNeverFallsBackToTheTunnel() {
        for (base in listOf("http://10.0.2.2:8780", "http://127.0.0.1:8780", "http://localhost:8780"))
            assertEquals(listOf(base), Store.eventBases(base, Store.DEFAULT_REMOTE_URL))
    }

    @Test fun realBaseKeepsTheTunnel() {
        assertEquals(listOf("http://192.0.2.10:8780", "https://example.com"), Store.eventBases("http://192.0.2.10:8780", "https://example.com"))
        assertEquals(listOf("https://example.com"), Store.eventBases("", "https://example.com"))
        assertEquals(listOf("https://example.com"), Store.eventBases("https://example.com", "https://example.com"))
    }
}
