package com.superline.app.composer

import com.superline.app.net.SuperlineHttpError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ComposerIdeasTest {
    private val payload = Json.parseToJsonElement(
        """{"scenes":["Second","First"],"items":[
            {"id":"a","scene":"First","title":"A","text":"First idea","priority":1},
            {"id":"b","scene":"Second","title":"B","text":"Second idea","priority":1},
            {"id":"c","scene":"Second","title":"C","text":"Another idea","priority":2}
        ]}"""
    ).jsonObject

    @Test fun parsesTextAndPreservesServerSceneAndItemOrder() {
        val groups = parseComposerIdeas(payload)
        assertEquals(listOf("Second", "First"), groups.map { it.scene })
        assertEquals(listOf("Second idea", "Another idea"), groups.first().texts)
        assertEquals(listOf("First idea"), groups.last().texts)
    }

    @Test fun loadsOnlyOnDemandAndCachesSuccess() = runTest {
        var calls = 0
        val ideas = ComposerIdeas { calls++; payload }
        assertEquals(0, calls)
        assertEquals(ideas.load(), ideas.load())
        assertEquals(1, calls)
    }

    @Test fun hidesMoreAfter404AndRetriesOtherFailures() = runTest {
        var calls = 0
        val ideas = ComposerIdeas {
            if (++calls == 1) throw SuperlineHttpError(503)
            throw SuperlineHttpError(404)
        }
        assertEquals(IdeasLoad.Failed, ideas.load())
        assertFalse(ideas.unsupported.value)
        assertEquals(IdeasLoad.Unsupported, ideas.load())
        assertTrue(ideas.unsupported.value)
        assertEquals(IdeasLoad.Unsupported, ideas.load())
        assertEquals(2, calls)
    }

    @Test fun fillsOrAppendsWithoutSending() {
        assertEquals("Suggestion", appendComposerFill(" ", "Suggestion"))
        assertEquals("Draft\nSuggestion", appendComposerFill("Draft", "Suggestion"))
    }
}
