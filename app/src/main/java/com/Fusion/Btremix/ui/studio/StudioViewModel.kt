package com.Fusion.Btremix.ui.studio

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.initialState
import com.Fusion.Btremix.definition.fixture.FixtureCaseResult
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.loader.AndroidAssetBuiltInDefinitionSource
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageStore
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.PackageException
import com.Fusion.Btremix.definition.packages.PackageInstallResult
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.definition.simulator.SimulatorNotifyTarget
import com.Fusion.Btremix.definition.validator.DefinitionValidationFinding
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Studio workspace tabs. */
enum class StudioTab(val label: String) {
    INFO("基础"),
    PROTOCOL("协议"),
    LOGIC("状态动作"),
    UI("界面"),
    PREVIEW("预览模拟"),
    CODE("源码"),
}

/** One saved draft on disk. */
data class DraftSummary(val name: String, val definitionId: String?, val version: String?)

/** One installed/built-in package that can be cloned into Studio. */
data class InstalledPackageSummary(
    val packageId: String,
    val definitionId: String,
    val displayName: String,
    val version: String,
    val isBuiltIn: Boolean,
)

data class SimulatorUiState(
    val definition: LoadedDeviceDefinition,
    val writes: List<String> = emptyList(),
    val actionError: String? = null,
    val notifyTargets: List<SimulatorNotifyTarget> = emptyList(),
    val selectedTarget: Int = 0,
    val notificationHex: String = "",
    val message: String? = null,
)

data class FixtureReplayUiState(
    val fileName: String,
    val suiteName: String,
    val passedCount: Int,
    val totalCount: Int,
    val cases: List<FixtureCaseResult> = emptyList(),
    val error: String? = null,
)

data class StudioUiState(
    val editor: String = DEFAULT_STUDIO_TEMPLATE,
    val errors: List<String> = emptyList(),
    val findings: List<DefinitionValidationFinding> = emptyList(),
    val preview: StudioPreview? = null,
    val message: String? = null,
    val drafts: List<DraftSummary> = emptyList(),
    val simulator: SimulatorUiState? = null,
    val fixtureReplay: FixtureReplayUiState? = null,
    val busy: Boolean = false,
    // v2 visual workbench fields
    val activeTab: StudioTab = StudioTab.INFO,
    val parsedRoot: JsonValue.Object? = StudioDocumentPatcher.parseRootObject(DEFAULT_STUDIO_TEMPLATE).getOrNull(),
    val jsonParseError: String? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val installedPackages: List<InstalledPackageSummary> = emptyList(),
    val pendingInstallConflict: String? = null,
    val showAllPreviewStates: Boolean = false,
) {
    val definitionId get() = preview?.definition?.id
    val version get() = preview?.definition?.manifest?.version
    val schemaVersion get() = preview?.definition?.manifest?.schemaVersion
    val errorCount get() = errors.size + findings.count { it.severity == ValidationSeverity.ERROR }
    val warningCount get() = findings.count { it.severity == ValidationSeverity.WARNING }
}

/**
 * Developer studio v2: visual + lossless JSON-AST bidirectional workbench with instant validation,
 * live preview, in-memory device simulator, templates, drafts, `.dcpkg` export, and direct local install.
 */
class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val draftsDirectory = File(application.filesDir, DRAFTS_DIRECTORY)
    private val mutableState = MutableStateFlow(StudioUiState())
    val state: StateFlow<StudioUiState> = mutableState.asStateFlow()

    private val registry = app.protocolExtensions
    private var simulator: DeviceSimulator? = null
    private var simulationJob: Job? = null
    private var autoValidateJob: Job? = null
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()

    init {
        refreshDrafts()
        validate(showSuccessMessage = false)
        viewModelScope.launch {
            app.packageRepository.packages.collect { list ->
                val summaries = list.flatMap { pkg ->
                    pkg.devicePackage.devices.map { device ->
                        InstalledPackageSummary(
                            packageId = pkg.packageId,
                            definitionId = device.definitionId,
                            displayName = if (pkg.devicePackage.isMultiDevice) {
                                pkg.devicePackage.displayName + " / " + device.displayName
                            } else device.displayName,
                            version = device.version,
                            isBuiltIn = pkg.isBuiltIn,
                        )
                    }
                }
                mutableState.update { it.copy(installedPackages = summaries) }
            }
        }
    }

    fun selectTab(tab: StudioTab) {
        mutableState.update { it.copy(activeTab = tab) }
    }

    fun jumpToFinding(path: String) {
        val target = when {
            path == "$" -> StudioTab.CODE
            path.startsWith("manifest") -> StudioTab.INFO
            path.startsWith("protocol") || path.startsWith("enums") -> StudioTab.PROTOCOL
            path.startsWith("states") || path.startsWith("actions") || path.startsWith("triggers") -> StudioTab.LOGIC
            path.startsWith("ui") || path.startsWith("melody") -> StudioTab.UI
            else -> StudioTab.CODE
        }
        mutableState.update { it.copy(activeTab = target) }
    }

    fun updateEditor(text: String) {
        updateEditorInternal(text, recordHistory = true, debounceValidate = true)
    }

    private fun updateEditorInternal(
        text: String,
        recordHistory: Boolean,
        debounceValidate: Boolean,
    ) {
        if (simulationJob != null) stopSimulation()
        val prevText = mutableState.value.editor
        if (recordHistory && prevText != text) {
            pushUndo(prevText)
            redoStack.clear()
        }
        val parseResult = StudioDocumentPatcher.parseRootObject(text)
        mutableState.update { current ->
            current.copy(
                editor = text,
                errors = emptyList(),
                findings = emptyList(),
                preview = null,
                message = null,
                parsedRoot = parseResult.getOrNull(),
                jsonParseError = parseResult.exceptionOrNull()?.message,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
        autoValidateJob?.cancel()
        if (debounceValidate) {
            autoValidateJob = viewModelScope.launch {
                delay(AUTO_VALIDATE_DEBOUNCE_MS)
                validate(showSuccessMessage = false)
            }
        }
    }

    fun applyVisualPatch(transform: (JsonValue.Object) -> JsonValue.Object) {
        val currentText = mutableState.value.editor
        val root = StudioDocumentPatcher.parseRootObject(currentText).getOrElse {
            mutableState.update { it.copy(message = "当前 JSON 存在语法错误，请先在源码页修复") }
            return
        }
        val nextRoot = transform(root)
        val pretty = StudioDocumentPatcher.writeRoot(nextRoot)
        updateEditorInternal(pretty, recordHistory = true, debounceValidate = false)
        validate(showSuccessMessage = false)
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val currentText = mutableState.value.editor
        val previous = undoStack.removeLast()
        redoStack.addLast(currentText)
        updateEditorInternal(previous, recordHistory = false, debounceValidate = false)
        validate(showSuccessMessage = false)
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val currentText = mutableState.value.editor
        val next = redoStack.removeLast()
        pushUndo(currentText)
        updateEditorInternal(next, recordHistory = false, debounceValidate = false)
        validate(showSuccessMessage = false)
    }

    fun formatJson() {
        val parsed = runCatching { JsonParser.parse(mutableState.value.editor) }.getOrElse { err ->
            mutableState.update { it.copy(message = "格式化失败：${err.message}") }
            return
        }
        val pretty = JsonWriter.writePretty(parsed)
        updateEditorInternal(pretty, recordHistory = true, debounceValidate = false)
        validate(showSuccessMessage = false)
        mutableState.update { it.copy(message = "JSON 已格式化") }
    }

    fun validate(showSuccessMessage: Boolean = true): Boolean {
        autoValidateJob?.cancel()
        val text = state.value.editor
        val parseResult = StudioDocumentPatcher.parseRootObject(text)
        val result = validateStudioDocument(text, registry)
        val definition = result.definition
        mutableState.update { current ->
            val previousOverrides = current.preview?.overrides.orEmpty()
            val nextPreview = definition?.let { def ->
                val base = if (current.preview?.definition?.id == def.id) {
                    current.preview.base
                } else {
                    def.initialState()
                }
                StudioPreview(def, base, previousOverrides.filterKeys { it in def.states })
            }
            current.copy(
                errors = emptyList(),
                findings = result.findings,
                preview = nextPreview,
                parsedRoot = parseResult.getOrNull(),
                jsonParseError = parseResult.exceptionOrNull()?.message,
                message = when {
                    definition == null -> null
                    showSuccessMessage -> "校验通过：${definition.id} v${definition.manifest.version}"
                    else -> current.message
                },
            )
        }
        return definition != null
    }

    fun togglePreviewScope() {
        mutableState.update { it.copy(showAllPreviewStates = !it.showAllPreviewStates) }
    }

    fun changeGate(key: String, value: String) {
        mutableState.update { current ->
            val next = if (current.showAllPreviewStates || current.preview?.keys?.isEmpty() == true) {
                current.preview?.withStateOverride(key, value)
            } else {
                current.preview?.withOverride(key, value)
            }
            if (next == null) current.copy(message = "无效的状态值：$key")
            else current.copy(preview = next, message = null)
        }
    }

    fun resetGates() {
        mutableState.update { it.copy(preview = it.preview?.copy(overrides = emptyMap()), message = null) }
    }

    fun loadTemplate(templateId: String) {
        val template = StudioTemplates.all.firstOrNull { it.id == templateId } ?: return
        loadSeedJson(template.json, message = "已套用模板「${template.title}」")
    }

    fun loadSeedJson(json: String, message: String = "已从 BLE Explorer 导入定义骨架") {
        updateEditorInternal(json, recordHistory = true, debounceValidate = false)
        validate(showSuccessMessage = false)
        mutableState.update { it.copy(activeTab = StudioTab.INFO, message = message) }
    }

    fun loadFromInstalledPackage(definitionId: String) {
        val packageId = app.packages.registry.findDevice(definitionId)?.packageId ?: return
        viewModelScope.launch {
            val rawJson = withContext(Dispatchers.IO) {
                val store = DevicePackageStore(File(app.filesDir, DevicePackageStore.DIRECTORY_NAME))
                val file = store.packageFile(packageId)
                if (file.isFile) {
                    runCatching { DevicePackageReader().read(file).entries.single { it.definitionId == definitionId }.definitionJson }.getOrNull()
                } else {
                    val builtIns = AndroidAssetBuiltInDefinitionSource(app.assets)
                    builtIns.list().firstNotNullOfOrNull { name ->
                        val text = runCatching { builtIns.read(name) }.getOrNull() ?: return@firstNotNullOfOrNull null
                        val def = runCatching { DefinitionJsonCodec.decode(text, validate = false) }.getOrNull()
                        if (def?.id == definitionId) text else null
                    }
                }
            }
            if (rawJson != null) {
                loadSeedJson(rawJson, message = "已载入配置「$definitionId」的副本")
            } else {
                mutableState.update { it.copy(message = "未能读取配置「$definitionId」的原始 JSON") }
            }
        }
    }

    fun importJson(uri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text != null) {
                loadSeedJson(text, message = "已导入外部 JSON 文件")
            } else {
                mutableState.update { it.copy(message = "无法读取选中的文件") }
            }
        }
    }

    fun saveDraft(name: String) {
        val trimmed = name.trim().ifBlank { return }
        if (!validate(showSuccessMessage = false)) return
        val text = state.value.editor
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                draftsDirectory.mkdirs()
                File(draftsDirectory, "${sanitize(trimmed)}.json").writeText(text)
            }
            refreshDrafts()
            mutableState.update { it.copy(message = "已保存草稿「$trimmed」") }
        }
    }

    fun loadDraft(name: String) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { File(draftsDirectory, "$name.json").readText() }.getOrNull()
            }
            if (text != null) {
                updateEditorInternal(text, recordHistory = true, debounceValidate = false)
                validate(showSuccessMessage = false)
                mutableState.update { it.copy(message = "已载入草稿「$name」") }
            }
        }
    }

    fun deleteDraft(name: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { File(draftsDirectory, "$name.json").delete() } }
            refreshDrafts()
        }
    }

    fun refreshDrafts() {
        viewModelScope.launch {
            val drafts = withContext(Dispatchers.IO) {
                draftsDirectory.listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".json") }
                    .sortedBy { it.name }
                    .map { file ->
                        val definition = runCatching { DefinitionJsonCodec.decode(file.readText(), extensionRegistry = registry) }.getOrNull()
                        DraftSummary(
                            name = file.name.removeSuffix(".json"),
                            definitionId = definition?.id,
                            version = definition?.manifest?.version,
                        )
                    }
            }
            mutableState.update { it.copy(drafts = drafts) }
        }
    }

    fun startSimulation() {
        if (!validate(showSuccessMessage = false) || simulationJob?.isActive == true) return
        val definition = state.value.preview?.definition ?: return
        simulationJob = viewModelScope.launch {
            mutableState.update { it.copy(busy = true, message = null) }
            var active: DeviceSimulator? = null
            try {
                active = DeviceSimulator(definition, extensionRegistry = registry)
                val session = active.start()
                simulator = active
                mutableState.update {
                    it.copy(
                        busy = false,
                        simulator = SimulatorUiState(definition, notifyTargets = active.notifyTargets),
                        message = "正在模拟 ${definition.id}",
                    )
                }
                session.state.entries.collect { entries ->
                    mutableState.update { it.copy(preview = it.preview?.copy(base = entries)) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                simulator = null
                mutableState.update {
                    it.copy(busy = false, simulator = null, errors = listOf(error.message ?: "模拟启动失败"))
                }
            } finally {
                withContext(NonCancellable) { active?.stop() }
            }
        }
    }

    fun stopSimulation() {
        simulationJob?.cancel()
        simulationJob = null
        simulator = null
        mutableState.update {
            it.copy(
                busy = false,
                simulator = null,
                preview = it.preview?.let { preview -> StudioPreview(preview.definition, preview.definition.initialState()) },
            )
        }
    }

    fun runSimulatorAction(action: DeviceAction) {
        val active = simulator ?: return
        val session = active.session ?: return
        viewModelScope.launch {
            val result = session.execute(action)
            if (simulator !== active) return@launch
            val error = (result as? ActionResult.Failure)?.error?.let { "${it.code}: ${it.message}" }
            mutableState.update { current ->
                current.copy(
                    simulator = current.simulator?.copy(
                        actionError = error,
                        writes = active.writes.map { "${it.characteristicUuid} ${it.data.toHex()}" },
                    ),
                )
            }
        }
    }

    fun selectNotifyTarget(index: Int) {
        mutableState.update { current ->
            current.copy(simulator = current.simulator?.copy(selectedTarget = index))
        }
    }

    fun setNotificationHex(text: String) {
        mutableState.update { current ->
            current.copy(simulator = current.simulator?.copy(notificationHex = text))
        }
    }

    fun injectNotification() {
        val active = simulator ?: return
        val ui = mutableState.value.simulator ?: return
        val target = ui.notifyTargets.getOrNull(ui.selectedTarget) ?: return
        val bytes = parseHex(ui.notificationHex)
        if (bytes == null) {
            mutableState.update { it.copy(simulator = ui.copy(message = "请输入有效的 HEX 字节")) }
            return
        }
        viewModelScope.launch {
            active.injectNotification(target, bytes)
            if (simulator !== active) return@launch
            mutableState.update { it.copy(simulator = it.simulator?.copy(message = "已注入 ${bytes.size} 字节")) }
        }
    }

    fun importFixture(uri: Uri) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (content == null) {
                mutableState.update { it.copy(message = "无法读取选中的 .btfixture.json5 文件") }
                return@launch
            }
            val fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "imported.btfixture.json5"
            replayFixtureText(fileName, content)
        }
    }

    fun replayFixtureText(fileName: String, content: String) {
        if (!validate(showSuccessMessage = false)) {
            mutableState.update { it.copy(message = "请先修复定义校验错误再回放 Fixture") }
            return
        }
        val definition = state.value.preview?.definition ?: return
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, message = null) }
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    DeviceSimulator(definition, extensionRegistry = registry)
                        .replayFixture(content, fileName = fileName)
                }
            }
            result.onSuccess { outcome ->
                val report = outcome.report
                mutableState.update { current ->
                    val updatedPreview = if (outcome.finalState.isNotEmpty()) {
                        current.preview?.copy(base = outcome.finalState, overrides = emptyMap())
                    } else {
                        current.preview
                    }
                    current.copy(
                        busy = false,
                        preview = updatedPreview,
                        fixtureReplay = FixtureReplayUiState(
                            fileName = fileName,
                            suiteName = report.suiteName,
                            passedCount = report.passedCount,
                            totalCount = report.totalCount,
                            cases = report.cases,
                        ),
                        message = "Fixture 回放完成：${report.passedCount}/${report.totalCount} 通过",
                    )
                }
            }.onFailure { err ->
                mutableState.update { current ->
                    current.copy(
                        busy = false,
                        fixtureReplay = FixtureReplayUiState(
                            fileName = fileName,
                            suiteName = fileName,
                            passedCount = 0,
                            totalCount = 0,
                            error = err.message ?: "Fixture 解析或执行失败",
                        ),
                        message = "Fixture 回放失败：${err.message}",
                    )
                }
            }
        }
    }

    /** Writes the current definition as a `.dcpkg` to the SAF destination chosen by the user. */
    fun export(uri: Uri) {
        if (!validate(showSuccessMessage = false)) return
        val definition = state.value.preview?.definition ?: return
        val bytes = DevicePackageWriter.encode(
            packageId = definition.id,
            version = definition.manifest.version,
            definitionJson = mutableState.value.editor,
        )
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("无法打开所选文件")
                }
            }
            mutableState.update {
                it.copy(
                    message = outcome.fold(
                        onSuccess = { "已导出 ${definition.id} v${definition.manifest.version}" },
                        onFailure = { error -> "导出失败: ${error.message}" },
                    ),
                )
            }
        }
    }

    /** Directly installs or updates the current definition package inside BtRemix. */
    fun installToApp(replace: Boolean = false) {
        if (!validate(showSuccessMessage = false)) {
            mutableState.update { it.copy(message = "请先修复校验错误后再安装") }
            return
        }
        val definition = state.value.preview?.definition ?: return
        val bytes = DevicePackageWriter.encode(
            packageId = definition.id,
            version = definition.manifest.version,
            definitionJson = mutableState.value.editor,
        )
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    app.packageRepository.install(bytes, "studio:${definition.id}.dcpkg", replace)
                }
            }
            outcome.onSuccess { result ->
                when (result) {
                    is PackageInstallResult.Installed -> {
                        mutableState.update {
                            it.copy(
                                pendingInstallConflict = null,
                                message = "已安装 ${definition.id} v${definition.manifest.version} 到本机",
                            )
                        }
                    }
                    is PackageInstallResult.Conflict -> {
                        mutableState.update { it.copy(pendingInstallConflict = definition.id) }
                    }
                }
            }.onFailure { error ->
                val detail = if (error is PackageException && error.error.detail.contains("built-in", ignoreCase = true)) {
                    "内置包「${definition.id}」不可覆盖，请在「基础」修改包 ID 后安装"
                } else {
                    "安装失败：${error.message}"
                }
                mutableState.update { it.copy(pendingInstallConflict = null, message = detail) }
            }
        }
    }

    fun dismissInstallConflict() = mutableState.update { it.copy(pendingInstallConflict = null) }

    fun dismissMessage() = mutableState.update { it.copy(message = null) }

    private fun pushUndo(snapshot: String) {
        if (undoStack.lastOrNull() == snapshot) return
        if (undoStack.size >= MAX_HISTORY) undoStack.removeFirst()
        undoStack.addLast(snapshot)
    }

    private fun sanitize(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "draft" }

    private fun parseHex(input: String): ByteArray? {
        val tokens = input.trim().split(Regex("[\\s,:-]+")).filter(String::isNotBlank)
        if (tokens.isEmpty() || tokens.any { it.length !in 1..2 || it.toIntOrNull(16) == null }) return null
        return tokens.map { it.toInt(16).toByte() }.toByteArray()
    }

    private companion object {
        const val DRAFTS_DIRECTORY = "definition-drafts"
        const val MAX_HISTORY = 30
        const val AUTO_VALIDATE_DEBOUNCE_MS = 250L
    }
}

private val DEFAULT_STUDIO_TEMPLATE = StudioTemplates.all.first().json

private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
