package com.plant.eam.app.feature.specialty

import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.generated.model.ComplianceTask
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal fun scannedEquipment(raw: String): String? = (assetRoute(raw) as? QrRoute.Equipment)?.code

@Composable
internal fun complianceRecords(
    store: ProfessionalStore,
    online: Boolean,
) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<UUID>>(emptyList()) }
    var receipts by remember { mutableStateOf<List<String>>(emptyList()) }
    var tasks by remember { mutableStateOf<List<ComplianceTask>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ComplianceTask?>(null) }
    var scan by remember { mutableStateOf(false) }

    fun run(operation: suspend () -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            message = ""
            try {
                withContext(Dispatchers.IO) { operation() }
                tasks = withContext(Dispatchers.IO) { store.compliance().tasks.orEmpty() }
                selected = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                tasks = emptyList()
                selected = null
                message = "请核对合规任务范围、网络和原单版本。"
            } finally {
                busy = false
                try {
                    pending = withContext(Dispatchers.IO) { store.openCompliance() }
                    receipts = withContext(Dispatchers.IO) { store.complianceReceipts() }
                } catch (e: IllegalStateException) {
                    tasks = emptyList()
                    receipts = emptyList()
                    pending = emptyList()
                    expanded = false
                }
            }
        }
    }
    TextButton(enabled = !busy, onClick = {
        expanded = !expanded
        if (expanded) run()
    }) { Text(if (expanded) "收起合规任务" else "查看本人的合规任务") }
    if (!expanded) return
    Text("现场记录由专业人员另行复核，不能代替检验证书。")
    if (message.isNotEmpty()) Text(message)
    if (busy) LinearProgressIndicator()
    for (id in pending) {
        Text("待传任务 $id")
        if (online) Button(enabled = !busy, onClick = { run { store.sendCompliance(id) } }) { Text("原号续传") }
    }
    receipts.forEach { Text(it) }
    for (v in tasks) {
        Text(v.name + " · " + v.definition?.basis + " · 到期 " + v.due)
        Button(enabled = !busy && v.id !in pending, onClick = {
            selected = v
            scan = false
        }) { Text("核对设备并记录") }
    }
    val row = selected ?: return
    key(row.id, row.version) {
        var code by remember { mutableStateOf("") }
        var result by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        Text(row.name + " · " + row.definition?.subType)
        if (scan) {
            CameraPermissionGate {
                CameraQrScanner(
                    onPayload = {
                        code = scannedEquipment(it).orEmpty()
                        message = if (code.isEmpty()) "请扫描有效设备码" else ""
                        scan = false
                    },
                    onError = {
                        scan = false
                        message = "未读到设备编码"
                    },
                )
            }
            TextButton(onClick = { scan = false }) { Text("取消扫码") }
        }
        Button(enabled = !busy, onClick = { scan = true }) { Text("扫描设备码") }
        OutlinedTextField(code, { code = it.trim() }, label = { Text("实物编码") })
        if (code.isNotBlank() && code != row.code) Text("与任务实物不符，请重新核对。")
        FilterChip(result == "PASS", { result = "PASS" }, { Text("符合") })
        FilterChip(result == "FAIL", { result = "FAIL" }, { Text("不符合") })
        OutlinedTextField(note, { note = it }, label = { Text("实测值、单位及发现") })
        Button(enabled = !busy && row.id !in pending && result.isNotBlank() && code == row.code && note.isNotBlank(), onClick = {
            run {
                store.saveCompliance(row, code, result, note)
                if (online) store.sendCompliance(requireNotNull(row.id))
            }
        }) { Text(if (online) "提交并回读" else "保存待传") }
    }
}
