@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.plant.eam.app.login.LoginShell
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.DisplayName
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@DisplayName("AC-IAM-002 共用终端登录壳只显示二维码与 IC 卡入口")
class AC_IAM_002_LoginShellTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `登录页呈现扫码和刷卡入口`() {
        composeRule.setContent { LoginShell() }

        composeRule.onNodeWithText("扫描个人二维码").assertIsDisplayed()
        composeRule.onNodeWithText("刷 IC 卡").assertIsDisplayed()
    }
}
