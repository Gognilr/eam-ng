@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.plant.eam.app.device.NfcScanButton
import com.plant.eam.app.security.QrPayloadParser

@Composable
fun LoginShell(
    onScanQr: (onPayload: (String) -> Unit) -> Unit = {},
    onQrError: (String) -> Unit = {},
    onCardRead: (String) -> Unit = {},
    onQuickLogin: (credentialType: String, credential: String, pin: String) -> Unit = { _, _, _ -> },
    statusMessage: String? = null,
) {
    var credentialType by remember { mutableStateOf<String?>(null) }
    var credential by remember { mutableStateOf<String?>(null) }
    var pin by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val selectedCredential = credential

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("EAM", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Text(
            "共用终端登录",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(40.dp))
        if (selectedCredential == null) {
            Button(
                onClick = {
                    onScanQr { payload ->
                        try {
                            QrPayloadParser.parseUser(payload)
                            credentialType = "QR"
                            credential = payload
                            pin = ""
                            localError = null
                        } catch (_: IllegalArgumentException) {
                            localError = "个人二维码格式无效"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
            ) {
                Text("扫描个人二维码", fontSize = 18.sp)
            }
            Spacer(Modifier.height(16.dp))
            NfcScanButton(
                onUid = { uid ->
                    credentialType = "CARD"
                    credential = uid
                    pin = ""
                    localError = null
                    onCardRead(uid)
                },
                onUnavailable = { onQrError("当前终端未提供可用的前台 NFC 读取器") },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(if (credentialType == "QR") "二维码已读取" else "IC 卡已读取", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { value -> if (value.all(Char::isDigit)) pin = value },
                label = { Text("输入 PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    androidx.compose.foundation.text
                        .KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    localError = null
                    val submittedPin = pin
                    pin = ""
                    onQuickLogin(requireNotNull(credentialType), selectedCredential, submittedPin)
                },
                enabled = pin.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
            ) {
                Text("登录", fontSize = 18.sp)
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    credentialType = null
                    credential = null
                    pin = ""
                    localError = null
                },
                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
            ) { Text("取消") }
        }
        statusMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
        localError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
fun PersonalLoginShell(
    onLogin: (username: String, password: String) -> Unit,
    onUnlock: () -> Unit = {},
    canUnlock: Boolean = false,
    statusMessage: String? = null,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("个人终端登录", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("账号") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("口令") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                val submittedPassword = password
                password = ""
                onLogin(username, submittedPassword)
            },
            enabled = username.isNotBlank() && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
        ) { Text("登录", fontSize = 18.sp) }
        if (canUnlock) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onUnlock, modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp)) {
                Text("生物识别或设备锁屏解锁", fontSize = 18.sp)
            }
        }
        statusMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
fun RegistrationShell(
    trustConfigurationAvailable: Boolean,
    onScanEnrollmentQr: () -> Unit,
    statusMessage: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("终端注册", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        Text(
            if (trustConfigurationAvailable) "连接厂内 Wi-Fi 后扫描管理员提供的注册二维码" else "部署信任配置缺失，终端注册已停用",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        statusMessage?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onScanEnrollmentQr,
            enabled = trustConfigurationAvailable,
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 56.dp),
        ) {
            Text("扫描注册二维码", fontSize = 18.sp)
        }
    }
}
