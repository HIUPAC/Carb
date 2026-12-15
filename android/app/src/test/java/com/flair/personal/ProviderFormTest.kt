package com.flair.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderFormTest {
    private val saved = ProviderForm(id = "profile-a", baseUrl = "https://example.org/v1", hasKey = true)

    @Test fun requiresHttpsAndValidPorts() {
        for (value in listOf("http://example.org", "https://example.org:0", "https://example.org:65536",
                "https://example.org:", "https://user@example.org/v1", "https://example.org?q=test",
                "https://example.org/#key", "https:///v1", "https://example.org/a b", "")) {
            assertFalse(value, validServiceUrl(value))
        }
        assertTrue(validServiceUrl("https://example.org:8443/v1/"))
        assertTrue(validServiceUrl("https://[::1]:9443/v1"))
    }

    @Test fun profileAndDestinationArePartOfTheSecretContext() {
        for (changed in listOf(saved.copy(baseUrl = "https://example.org/v2"),
                saved.copy(baseUrl = "https://api.example.org/v1"),
                saved.copy(protocol = ModelProtocol.ANTHROPIC))) {
            assertFalse(saved.sameEndpoint(changed.baseUrl, changed.protocol.name))
            assertNotEquals(saved.secretContext(), changed.secretContext())
        }
        assertNotEquals(saved.secretContext(), saved.copy(id = "profile-b").secretContext())
    }

    @Test fun cosmeticChangesDoNotRequireReenteringTheKey() {
        val renamed = saved.copy(name = "New name", model = "another-model", baseUrl = saved.baseUrl + "/")
        assertTrue(saved.sameEndpoint(renamed.baseUrl, renamed.protocol.name))
        assertEquals(saved.secretContext(), renamed.secretContext())
    }
}
