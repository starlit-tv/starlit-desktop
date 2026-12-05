package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.click
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.home.HomeCatalogSettingsItem
import org.junit.Rule
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HomescreenCatalogRowSpaceKeyTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun spaceInFocusedDisplayNameDoesNotCollapseTheRow() {
        var expanded by mutableStateOf(true)
        var item by mutableStateOf(HomeCatalogSettingsItem("catalog", "Popular", "Test"))
        val expansionChanges = mutableListOf<Boolean>()
        compose.setContent {
            NuvioTheme {
                val lazyListState = rememberLazyListState()
                val reorderableState = rememberReorderableLazyListState(lazyListState) { _, _ -> }
                LazyColumn(modifier = Modifier.fillMaxWidth(), state = lazyListState) {
                    items(listOf(item), key = { it.key }) { current ->
                        ReorderableItem(reorderableState, key = current.key) {
                            HomescreenCatalogRow(
                                item = current,
                                isTablet = false,
                                expanded = expanded,
                                onExpandedChange = { expansionChanges += it; expanded = it },
                                onTitleChange = { item = item.copy(customTitle = it) },
                                onEnabledChange = {},
                                dragHandleScope = this@ReorderableItem,
                            )
                        }
                    }
                }
            }
        }
        val field = compose.onNode(hasSetTextAction(), useUnmergedTree = true)
        field.performMouseInput { click() }
        field.assertIsFocused()
        field.performKeyInput { pressKey(Key.Spacebar) }
        field.performTextInput("New name")
        compose.runOnIdle {
            assertTrue(expanded)
            assertTrue(expansionChanges.isEmpty())
            assertEquals("New name", item.customTitle.trim())
        }
    }
}
