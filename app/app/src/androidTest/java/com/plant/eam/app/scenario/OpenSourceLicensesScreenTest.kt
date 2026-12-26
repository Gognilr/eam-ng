package com.plant.eam.app.scenario

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.plant.eam.app.OpenSourceLicensesScreen
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.DisplayName
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@DisplayName("06 第 14 节 App 开源许可页完整展示发布运行依赖许可和归属")
class OpenSourceLicensesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun licensePageShowsRuntimeInventoryAndRequiredNotices() {
        composeRule.setContent { OpenSourceLicensesScreen(onBack = {}) }

        composeRule.onNodeWithText("开源许可").assertIsDisplayed()
        composeRule.onNodeWithText("androidx.activity:activity-compose:1.13.0", substring = true).assertExists()
        composeRule.onNodeWithText("net.zetetic:sqlcipher-android:4.19.0", substring = true).assertExists()
        composeRule.onNodeWithText("Copyright (c) 2008-2026, ZETETIC, LLC", substring = true).assertExists()
        composeRule.onNodeWithText("THIS SOFTWARE IS PROVIDED BY ZETETIC LLC", substring = true).assertExists()
        composeRule.onNodeWithText("Copyright 2011 The LibYuv Project Authors", substring = true).assertExists()
        composeRule.onNodeWithText("Jakarta Dependency Injection is a trademark of the Eclipse Foundation", substring = true).assertExists()
    }
}
