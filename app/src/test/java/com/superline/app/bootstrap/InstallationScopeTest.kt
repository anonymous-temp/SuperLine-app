package com.superline.app.bootstrap

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class InstallationScopeTest {
    @Test fun legacyInstallationKeepsTheSameInstallationAndPatientKeysAfterABaseChange() {
        val oldBase = "https://old.example"
        var seed: String? = null
        val migrated = InstallationScope.load(seed, oldBase, { FAKE_TOKEN }) { seed = it }
        fun legacy(value: String) = MessageDigest.getInstance("SHA-256")
            .digest("$oldBase\n$value".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(legacy(FAKE_TOKEN), migrated.installation)
        assertEquals(legacy("$FAKE_TOKEN\npatient-1"), migrated.patient("patient-1"))
        assertNotEquals(migrated.patient("patient-1"), migrated.patient("patient-2"))

        val reopened = InstallationScope.load(seed, "https://new.example", { FAKE_TOKEN }) { error("Already migrated") }
        assertEquals(migrated.installation, reopened.installation)
        assertEquals(migrated.patient("patient-1"), reopened.patient("patient-1"))
    }

    @Test fun freshInstallationPersistsARandomSeedOnce() {
        var seed: String? = null
        val first = InstallationScope.load(seed, null, { assertNotNull(seed); FAKE_TOKEN }) { seed = it }
        val second = InstallationScope.load(null, null, { FAKE_TOKEN }) {}
        val reopened = InstallationScope.load(seed, null, { FAKE_TOKEN }) { error("Seed already exists") }

        assertNotNull(seed)
        assertNotEquals(first.installation, second.installation)
        assertEquals(first.installation, reopened.installation)
    }
}
