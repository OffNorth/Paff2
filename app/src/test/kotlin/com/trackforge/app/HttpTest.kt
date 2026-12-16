package com.trackforge.app

import com.trackforge.app.data.Http
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class HttpTest {
    @Test fun detectsLocalHosts() {
        for (u in listOf("http://192.168.1.42:8080/api/interpreter", "http://10.0.0.5/x", "http://172.16.3.1/x", "http://172.31.9.9/x", "http://nas.local:8080/x", "http://localhost:8080/x"))
            assertTrue(u, Http.isLocalHost(u))
        for (u in listOf("https://overpass-api.de/api/interpreter", "http://172.32.0.1/x", "http://172.15.0.1/x", "https://example.com", "pas une url"))
            assertFalse(u, Http.isLocalHost(u))
    }
}
