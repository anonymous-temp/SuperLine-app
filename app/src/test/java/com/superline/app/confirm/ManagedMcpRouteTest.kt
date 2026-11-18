package com.superline.app.confirm

import org.junit.Assert.*
import org.junit.Test

class ManagedMcpRouteTest {
    @Test fun matchingIsIndependentOfSettingsIdAndCanonicalizesPath() {
        val managed = "http://example.test:8791/mcp"
        assertTrue(isManagedMcpRoute("http://EXAMPLE.test:8791/%6Dcp/?foo=bar", managed))
        assertTrue(isManagedMcpRoute("http://example.test.:8791/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test:8792/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test.other:8791/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test:8791/mcp-other", managed))
    }
}
