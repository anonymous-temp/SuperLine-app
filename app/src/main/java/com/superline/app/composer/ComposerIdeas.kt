package com.superline.app.composer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.superline.app.net.SuperlineHttpError
import com.superline.app.bootstrap.PatientLoadingDots
import com.superline.core.mcp.wireString
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class IdeaGroup(val scene: String, val texts: List<String>)

internal fun parseComposerIdeas(payload: JsonObject): List<IdeaGroup> {
    val scenes = payload.getValue("scenes").jsonArray.map { it.jsonPrimitive.content }
    val items = payload.getValue("items").jsonArray.map { it.jsonObject }.groupBy(
        keySelector = { requireNotNull(it.wireString("scene")) },
        valueTransform = { requireNotNull(it.wireString("text")) },
    )
    return (scenes + items.keys).distinct().mapNotNull { scene ->
        items[scene]?.let { IdeaGroup(scene, it) }
    }
}

internal sealed interface IdeasLoad {
    data class Loaded(val groups: List<IdeaGroup>) : IdeasLoad
    data object Failed : IdeasLoad
    data object Unsupported : IdeasLoad
}

internal class ComposerIdeas(private val fetch: suspend () -> JsonObject) {
    private val lock = Mutex()
    private val unavailable = MutableStateFlow(false)
    val unsupported = unavailable.asStateFlow()
    private var cached: IdeasLoad.Loaded? = null

    suspend fun load(): IdeasLoad = lock.withLock {
        cached?.let { return@withLock it }
        if (unavailable.value) return@withLock IdeasLoad.Unsupported
        try {
            IdeasLoad.Loaded(parseComposerIdeas(fetch())).also { cached = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SuperlineHttpError) {
            if (e.status != 404) IdeasLoad.Failed
            else IdeasLoad.Unsupported.also { unavailable.value = true }
        } catch (_: Exception) {
            IdeasLoad.Failed
        }
    }
}

internal fun appendComposerFill(draft: String, fill: String) = if (draft.isBlank()) fill else "$draft\n$fill"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposerIdeasSheet(ideas: ComposerIdeas, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var result by remember(ideas) { mutableStateOf<IdeasLoad?>(null) }
    LaunchedEffect(ideas) { result = ideas.load() }
    val colors = MikaTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        shape = MikaShapes.SheetTop,
    ) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            item { Text("试试这样说", Modifier.padding(vertical = 12.dp), style = MikaType.Title, color = colors.ink) }
            when (val loaded = result) {
                null -> item { PatientLoadingDots() }
                IdeasLoad.Failed -> item {
                    Text("暂时打不开，过一会儿再试", Modifier.padding(vertical = 16.dp), style = MikaType.Value, color = colors.ink2)
                }
                IdeasLoad.Unsupported -> Unit
                is IdeasLoad.Loaded -> loaded.groups.forEach { group ->
                    item {
                        Text(group.scene, Modifier.padding(top = 16.dp, bottom = 4.dp), style = MikaType.Title, color = colors.ink2)
                    }
                    items(group.texts) { text ->
                        Text(text, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { onPick(text) }.padding(vertical = 12.dp),
                            style = MikaType.Value, color = colors.ink)
                    }
                }
            }
        }
    }
}
