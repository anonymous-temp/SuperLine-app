package com.superline.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a phone task takes from the managed installation. */
class ManagedTaskScopeTest {
    @Test fun aPhoneTaskTheChatDelegatedGetsNoServerToolsSkillsOrPersonaAndABudget() {
        val delegated = ManagedTaskScope(medical = true, delegated = true)
        assertFalse(delegated.serverTools)
        assertFalse(delegated.medicalSkills)
        assertFalse(delegated.persona)
        assertEquals(ManagedTaskScope.DELEGATED_STEP_BUDGET, delegated.stepBudget(userLimit = null))
        assertEquals(60, ManagedTaskScope.DELEGATED_STEP_BUDGET)
    }

    @Test fun aLimitTheUserSetStillWins() {
        assertEquals(200, ManagedTaskScope(medical = true, delegated = true).stepBudget(userLimit = 200))
        assertEquals(20, ManagedTaskScope(medical = false, delegated = true).stepBudget(userLimit = 20))
    }

    @Test fun theBudgetDoesNotDependOnTheMedicalLayer() {
        assertEquals(ManagedTaskScope.DELEGATED_STEP_BUDGET, ManagedTaskScope(medical = false, delegated = true).stepBudget(null))
    }

    @Test fun otherManagedTasksKeepWhatTheyHadAndStayUnlimited() {
        val other = ManagedTaskScope(medical = true, delegated = false)
        assertTrue(other.serverTools)
        assertTrue(other.medicalSkills)
        assertTrue(other.persona)
        assertNull(other.stepBudget(userLimit = null))
        val off = ManagedTaskScope(medical = false, delegated = false)
        assertFalse(off.serverTools || off.medicalSkills || off.persona)
        assertNull(off.stepBudget(userLimit = null))
    }
}
