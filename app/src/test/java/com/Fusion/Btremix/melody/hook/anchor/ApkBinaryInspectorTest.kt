package com.Fusion.Btremix.melody.hook.anchor

import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.FieldReference
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Only the data source differs from the injected solver. No host classes are loaded. */
private class OfflineGraph(apk: File) : SymbolGraph {
    private val container = DexFileFactory.loadDexContainer(apk, Opcodes.forApi(35))
    private val classes = container.dexEntryNames.flatMap { container.getEntry(it)!!.dexFile.classes }
        .associateBy { it.type.className() }
    private val definitions = classes.values.flatMap { it.methods }.associateBy { it.toString() }
    private val byProto = definitions.keys.groupBy { it.prototype }
    private val byOwner = definitions.keys.groupBy { it.owner }

    private fun Method.code() = implementation?.instructions ?: emptyList()
    private inline fun <reified T> references(m: String) = definitions.getValue(m).code()
        .mapNotNull { (it as? ReferenceInstruction)?.reference as? T }.map { it.toString() }

    override fun methods(filter: MethodFilter) = with(filter) {
        val scope = when {
            owner != null -> byOwner[owner].orEmpty()
            prototype != null -> byProto[prototype].orEmpty()
            else -> definitions.keys
        }
        scope.filter { m ->
            (name == null || m.memberName == name) && (prototype == null || m.prototype == prototype) &&
                usingStrings.all { text -> references<StringReference>(m).any { text in it } } &&
                usingNumbers.all { value -> definitions.getValue(m).code().any {
                    (it as? NarrowLiteralInstruction)?.narrowLiteral == value
                } }
        }
    }

    override fun parent(owner: String) = classes.getValue(owner).superclass?.className()
    override fun interfaces(owner: String) = classes.getValue(owner).interfaces.map { it.className() }
    override fun fields(owner: String) = classes.getValue(owner).fields.map { it.toString() }
    override fun invokes(method: String) = references<MethodReference>(method)
    override fun usingFields(method: String) = references<FieldReference>(method)
    override fun callers(method: String) = definitions.keys.filter { m ->
        definitions.getValue(m).code().any {
            val ref = (it as? ReferenceInstruction)?.reference as? MethodReference
            ref != null && ref.name == method.memberName && ref.toString() == method
        }
    }
    fun exists(descriptor: String) = descriptor in definitions || descriptor in fields(descriptor.owner)
}

class ApkBinaryInspectorTest {
    private fun apk(version: String) = File("../../extra/无线耳机_$version.apk").also { assumeTrue(it.isFile) }

    @Test fun binaryResources() {
        for (version in listOf("17.6.3", "17.8.1")) {
            val inspector = ApkBinaryInspector(apk(version).path)
            assertTrue(inspector.component("receiver:com.oplus.melody.setgate")!!.endsWith(".NoiseReductionCommand"))
            assertTrue(inspector.resolveResourceId("drawable", "melody_ui_detail_default_img") != null)
            assertTrue(inspector.resolveResourceId("drawable", "nonexistent") == null)
            assertTrue(inspector.resolveResourceId("id", "connected_foreground_anim") != null)
            assertTrue(inspector.resolveResourceId("layout", "melody_ui_battery_group_horizontal") != null)
        }
    }

    @Test fun baseline() = matrix("17.6.3")
    @Test fun updated() = matrix("17.8.1")

    private fun matrix(version: String) {
        val file = apk(version)
        val graph = OfflineGraph(file)
        val rules = LocalRules(ApkBinaryInspector(file.path)) { graph }
        val errors = mutableListOf<String>()
        val current = version == "17.8.1"
        // Independent regression expectations from the two disassemblies. Only the assertions consume them.
        val earphone = "com.oplus.melody.model.repository.earphone."
        val changedOwners = mapOf(
            "redirect.v0" to listOf(earphone + "EarphoneRepositoryClientImpl", earphone + "N"),
            "redirect.v0.result" to listOf(earphone + "T"),
            "whitelist.repo_impl" to listOf("com.oplus.melody.model.repository.whitelist.a", "V8.b"),
            "whitelist.utils" to listOf("com.oplus.melody.common.util.X"),
            "panel.group_observer" to listOf("eb.w"),
            "card.menu_builder" to listOf("b9.f"),
            "anc.refresh_vo" to listOf("ua.p"),
            "artwork.device_res_utils" to listOf("X8.i"),
            "dto.detail_source" to listOf("y8.d"),
            "repo.detail" to listOf("y8.b", "y8.c"),
            "repo.download" to listOf("C8.a"),
        )
        val discovery = "com.oplus.melody.app.discovery."
        val popupOwners = mapOf(
            "discovery.router" to "com.oplus.melody.ui.base.h",
            "discovery.action_manager" to if (current) "r6.i" else "r6.g",
            "discovery.view_model" to discovery + "DiscoveryDialogViewModel",
            "discovery.connected_state" to discovery + if (current) "j1" else "i1",
        )
        val roles = mapOf(
            "discovery.router" to mapOf("flagMethod" to "a", "extraMethod" to "e", "navigateMethod" to "b", "optionsField" to "g"),
            "discovery.action_manager" to mapOf("isShowing" to "i", "instance" to "a"),
            "discovery.view_model" to mapOf("load" to "i", "project" to "d"),
            "discovery.connected_state" to mapOf("loadImage" to "s"),
            "detail.image_placeholder" to mapOf("target" to if (current) "g" else "e"),
            "onespace.image_placeholder" to mapOf("getVm" to if (current) "e" else "f"),
            "panel.coui_menu_preference" to mapOf("entries" to if (current) "e" else "f", "values" to "g"),
            "artwork.device_res_utils" to mapOf("box_image_str_outer" to "a", "box_image_str_inner" to "b", "box_image_future" to "j"),
            "dto.detail_source" to mapOf(
                "setProductId" to "setProductId",
                "setColorId" to "setColorId",
                "setPicFilePath" to "setPicFilePath",
                "getPicFilePath" to "getPicFilePath",
                "getWebpFilePath" to "getWebpFilePath",
                "getModelFilePath" to "getModelFilePath",
            ),
            "repo.detail" to mapOf("cached" to "c", "defaultSource" to "a", "modelSource" to "b"),
            "repo.download" to mapOf("controlSource" to "f"),
            "redirect.v0" to mapOf("target" to "v0"),
            "card.menu_sdk_manager" to mapOf("find" to "d", "add" to "b", "update" to "h"),
        )
        for (spec in MelodyAnchorCatalog.forHost(MelodyAnchorHost.Melody)) {
            runCatching {
                val results = rules.solve(spec)
                require(results.size == if (spec.allowMultiple) 2 else 1)
                require(results.distinctBy { it.className }.size == results.size)
                val expected = when {
                    spec.id in popupOwners -> listOf(popupOwners.getValue(spec.id))
                    spec.id == "whitelist.repo_mapper" -> listOf(if (current) "V8.a" else "c9.a")
                    current && spec.id in changedOwners -> changedOwners.getValue(spec.id)
                    spec.allowMultiple -> spec.baselineClasses
                    else -> listOf(spec.baselineClasses.first())
                }
                require(results.map { it.className }.toSet() == expected.toSet()) { results }
                for (hit in results) {
                    if (spec.id == MelodyAnchorCatalog.DISCOVERY_VIEW_MODEL) {
                        val project = hit.members.getValue("project")
                        val calls = graph.invokes(project)
                        val dto = (earphone + "EarphoneDTO").dexType()
                        for (slot in listOf("Left", "Right", "Box")) {
                            require("$dto->is${slot}Charging()Z" in calls)
                            require("$dto->get${slot}Battery()I" in calls)
                        }
                        require("$dto->getConnectionState()I" in calls)
                        require(hit.members.getValue("setDiscoveryStates").owner == discovery + "E1")
                        require(hit.members.getValue("setId").owner == discovery + if (current) "H0" else "G0")
                    }
                    roles[spec.id]?.forEach { (role, name) -> require(hit.members.getValue(role).memberName == name) }
                    require(hit.members.keys == MelodyAnchorCatalog.roles[spec.id]) { hit.members.keys }
                    require(hit.members.values.toSet().size == hit.members.size)
                    require(hit.members.values.any { it.owner == hit.className })
                    require(hit.members.values.all { com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast.isRelocatableHostClass(it.owner) })
                    if (spec.methodAnchor) require("target" in hit.members)
                    hit.members.values.forEach { require(graph.exists(it)) { it } }
                    println("$version|${spec.id}|${hit.className}|${hit.members}")
                }
            }.onFailure { e ->
                errors += "${spec.id} $e ${e.stackTrace.firstOrNull { it.fileName == "LocalRules.kt" }}"
            }
        }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }
}
