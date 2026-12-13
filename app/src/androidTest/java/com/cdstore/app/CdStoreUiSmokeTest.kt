// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.ui.components.ConditionBadge
import com.cdstore.app.ui.components.DuplicateWarningCard
import com.cdstore.app.ui.components.StarRatingBar
import com.cdstore.app.ui.theme.CdStoreTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CdStoreUiSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun starRatingBar_exposesAccessibilitySemantics_andUpdatesRating() {
        var selected = 2
        composeRule.setContent {
            CdStoreTheme {
                StarRatingBar(
                    rating = selected,
                    onRatingChanged = { selected = it }
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Set rating to 4 out of 5 stars")
            .assertIsDisplayed()
            .performClick()

        assertEquals(4, selected)
    }

    @Test
    fun conditionBadge_rendersShortLabel() {
        composeRule.setContent {
            CdStoreTheme {
                ConditionBadge(condition = CdCondition.NEAR_MINT)
            }
        }

        composeRule.onNodeWithText("NM").assertIsDisplayed()
    }

    @Test
    fun duplicateWarningCard_displaysMatchingCopy_andInvokesCallback() {
        var openedId = -1L
        composeRule.setContent {
            CdStoreTheme {
                DuplicateWarningCard(
                    duplicates = listOf(
                        CdEntity(
                            id = 77L,
                            title = "Kind of Blue",
                            artist = "Miles Davis",
                            location = "Shelf A"
                        )
                    ),
                    onOpenExisting = { openedId = it }
                )
            }
        }

        composeRule.onNodeWithText("You already own this CD").assertIsDisplayed()
        composeRule.onNodeWithText("Kind of Blue").assertIsDisplayed()
        composeRule.onNodeWithText("View").performClick()

        assertEquals(77L, openedId)
    }
}
