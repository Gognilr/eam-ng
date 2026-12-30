@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.verify.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.plant.eam.app.feature.verify.data.VerificationDetail
import com.plant.eam.app.feature.verify.data.VerificationForm
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.technicalLabels
import com.plant.eam.app.feature.verify.data.useLabels
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationMobileView.Status
import com.plant.eam.app.generated.model.VerificationProposal
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val VERIFICATION_INPUT_LIMIT = 100

private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX").withZone(ZoneId.systemDefault())

internal fun displayTime(value: String) = format.format(OffsetDateTime.parse(value).toInstant())

private val results =
    mapOf(
        Result.MATCH to "一致",
        Result.MISMATCH to "不一致",
        Result.NOT_FOUND to "现场未找到",
        Result.EXTRA to "现场多出设备",
    )

@Composable
private fun Heading(title: String) {
    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun Fields(values: VerificationProposal) {
    values.name?.let { Text("名称  $it", fontSize = 18.sp) }
    values.modelId?.let { Text("型号标识  $it") }
    values.serialNo?.let { Text("出厂编号  $it", fontSize = 18.sp) }
    values.useStatus?.let { Text("使用状态  " + (useLabels[it] ?: it), fontSize = 18.sp) }
    values.techStatus?.let { Text("技术状况  " + (technicalLabels[it] ?: it), fontSize = 18.sp) }
}

@Composable
private fun Original(form: VerificationForm) {
    val view = form.basis
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (view.equipCode != null) {
            Heading("原实物  ${view.equipCode}")
            view.original?.let { Fields(it) }
            if (view.original?.modelId == null) Text("型号标识未提供")
            if (view.original?.serialNo == null) Text("出厂编号未提供")
            HorizontalDivider()
        }
        if (view.locationCode != null) {
            Heading("位置编码  ${view.locationCode}")
            view.locationName?.let { Text("位置  $it") }
            Text("位号  " + (view.tagNo ?: "未提供"), fontSize = 18.sp)
            view.installedAt?.let { Text("安装时间  " + format.format(it.toInstant())) }
        } else {
            Text("原实物当前未安装", fontSize = 18.sp)
        }
        if (view.equipCode == null) Text("只登记此处多出的设备，不绑定该位置的在装设备。")
        Text("核对依据  " + format.format(view.asOf.toInstant()))
        HorizontalDivider()
    }
}

@Composable
private fun Pick(
    options: Map<String, String>,
    original: String?,
    selected: String?,
    onChoose: (String?) -> Unit,
) {
    val choices = options.keys.filter { it != original }
    choices.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (code in pair) {
                VerificationButton(options.getValue(code), Modifier.weight(1f), main = selected == code) {
                    onChoose(if (selected == code) null else code)
                }
            }
        }
    }
}

@Composable
private fun Differences(
    editor: VerificationPage.Editor,
    model: VerificationViewModel,
) {
    val original = editor.form.basis.original
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("现场建议")
        Text("只填有差异的内容。状态建议仅供复核。")
        if (editor.result == Result.MISMATCH && model.online && model.modelAccess) {
            OutlinedTextField(
                value = editor.query,
                onValueChange = {
                    editor.query = it.take(100)
                    editor.choices = emptyList()
                    editor.hint = ""
                },
                label = { Text("原制造商、同子类型号") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            VerificationButton("查找型号", Modifier.fillMaxWidth(), enabled = !editor.searching) {
                model.searchModels(editor)
            }
            if (editor.hint.isNotBlank()) Text(editor.hint)
            editor.choice?.let { picked ->
                VerificationButton("已选 ${picked.modelNo} · 取消选择", Modifier.fillMaxWidth(), main = true) {
                    editor.choice = null
                }
            }
            for (item in editor.choices) {
                if (item.id == original?.modelId) {
                    Text("原型号  ${item.manufacturer}  ${item.modelNo}")
                } else {
                    VerificationButton("${item.manufacturer}  ${item.modelNo}", Modifier.fillMaxWidth()) {
                        editor.choice = item
                        editor.choices = emptyList()
                    }
                }
            }
        } else if (editor.result == Result.MISMATCH) {
            Text("型号差异需联网并具备分类查看权限后选择。")
        }
        OutlinedTextField(
            value = editor.name,
            onValueChange = { if (it.length <= VERIFICATION_INPUT_LIMIT && '\u0000' !in it) editor.name = it },
            label = { Text("现场设备名称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = editor.serial,
            onValueChange = { if (it.length <= VERIFICATION_INPUT_LIMIT && '\u0000' !in it) editor.serial = it },
            label = { Text("现场出厂编号") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("使用状态 · 再点取消", fontSize = 18.sp)
        Pick(useLabels, original?.useStatus, editor.use) { editor.use = it }
        Text("技术状况 · 再点取消", fontSize = 18.sp)
        Pick(technicalLabels, original?.techStatus, editor.technical) { editor.technical = it }
    }
}

@Composable
private fun PlatePreview(
    jpeg: ByteArray,
    capturedAt: String,
) {
    val image =
        remember(jpeg) {
            val options = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.asImageBitmap()
        }
    if (image != null) {
        Image(image, "铭牌照片", Modifier.fillMaxWidth().heightIn(max = 360.dp))
        Text("拍摄时间  " + displayTime(capturedAt))
    } else {
        Text("照片无法显示，请核对原件")
    }
}

@Composable
internal fun VerificationEditor(
    editor: VerificationPage.Editor,
    model: VerificationViewModel,
) {
    val location = editor.form.basis.target.equipmentId == null
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Original(editor.form) }
        if (!location && model.online && model.modelAccess && editor.form.basis.original
                ?.modelId != null
        ) {
            item {
                val source = editor.originalModel
                if (source != null) Text("原制造商和型号  ${source.manufacturer}  ${source.modelNo}", fontSize = 18.sp)
                VerificationButton("核对原型号", Modifier.fillMaxWidth(), enabled = !editor.searching) {
                    editor.query = ""
                    model.searchModels(editor)
                }
                if (editor.result != Result.MISMATCH && editor.hint.isNotBlank()) Text(editor.hint)
            }
        }
        item { Heading("核对结果") }
        for ((result, label) in results) {
            if (location == (result == Result.EXTRA)) {
                item {
                    VerificationButton(label, Modifier.fillMaxWidth(), main = editor.result == result) { editor.result = result }
                }
            }
        }
        if (editor.result == Result.MISMATCH || editor.result == Result.EXTRA) {
            item { Differences(editor, model) }
        }
        item {
            Heading("铭牌照片  ${editor.shots.size} 张")
            editor.warning?.let { Text(it) }
            if (model.person.isBlank()) {
                Text("未取得核对人信息，暂不能拍照")
            } else {
                VerificationButton("拍摄铭牌", Modifier.fillMaxWidth()) { model.capture(editor) }
            }
        }
        items(editor.shots, key = { it.meta.fileId }) { shot ->
            Column {
                PlatePreview(shot.bytes, shot.meta.capturedAt)
                VerificationButton("移除此照片", Modifier.fillMaxWidth()) { editor.shots -= shot }
            }
        }
        item {
            Text("存本机不会上传。提交后由其他有权人员复核，不在现场改档。")
            Text("本机单号  " + editor.form.entityId)
        }
    }
}

@Composable
internal fun VerificationReadback(detail: VerificationDetail) {
    val record = detail.record
    val view = detail.remote
    val label =
        when (record.attempt?.step) {
            null -> {
                "仅存本机，尚未上传"
            }

            VerificationStep.PARTS, VerificationStep.COMPLETE -> {
                "照片尚未确认完成"
            }

            VerificationStep.RETRY -> {
                "服务器要求原号重试"
            }

            VerificationStep.PUSH, VerificationStep.REVIEW -> {
                "原回执待核实，请勿重新建单"
            }

            VerificationStep.REJECTED -> {
                "服务器拒绝原操作，不可重新提交"
            }

            VerificationStep.APPLIED -> {
                when (view?.status) {
                    Status.DRAFT -> "服务器草稿，尚未提交核对"
                    Status.PENDING -> "已提交，待专业复核"
                    Status.CONFIRMED -> "复核已确认"
                    Status.REFERRED -> "已转重要变更申请"
                    Status.APPLIED -> "变更已办理"
                    Status.REJECTED -> "复核已驳回"
                    null -> "服务器状态待核实"
                }
            }
        }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Heading(label)
            if (record.attempt == null) Text("请本人联网后从现场核对的本机记录确认上传。上传后仍需另行提交。")
            Text("填写时间  " + displayTime(record.filledAt))
            if (record.attempt?.step == VerificationStep.APPLIED && view != null) {
                Text("来源接收  " + format.format(view.receivedAt.toInstant()))
                view.submittedAt?.let { Text("正式接收  " + format.format(it.toInstant())) }
            }
            Heading("核对结果  " + results.getValue(record.result))
            record.proposal?.let {
                Heading("现场建议")
                Fields(it)
            }
        }
        item { Original(record.form) }
        item { Heading("铭牌照片  ${record.photos.size} 张") }
        items(record.photos.size) { index ->
            Column { PlatePreview(detail.photos[index], record.photos[index].capturedAt) }
        }
        item { Text("本机单号  " + record.form.entityId) }
    }
}
