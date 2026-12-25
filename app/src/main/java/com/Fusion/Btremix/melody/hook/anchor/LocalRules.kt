package com.Fusion.Btremix.melody.hook.anchor

import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog as C

private const val S = "Ljava/lang/String;"
private const val OBJ = "Ljava/lang/Object;"
private const val BT = "Landroid/bluetooth/BluetoothDevice;"
private const val APP = "Lcom/oplus/melody/MelodyApplication;"
private const val ROW = "Lcom/oplus/mydevices/sdk/device/DeviceInfo;"
private const val INFO = "Lcom/oplus/melody/btsdk/api/data/DeviceInfo;"
private const val CONFIG = "Lcom/oplus/melody/common/data/WhitelistConfigDTO;"
private const val FUTURE = "Ljava/util/concurrent/CompletableFuture;"
private const val VM = "Lcom/oplus/melody/ui/component/detail/DetailMainViewModel;"
private const val IMAGE = "Landroid/widget/ImageView;"
private const val BUNDLE = "Landroid/os/Bundle;"
private const val CLIENT = "com.oplus.melody.model.repository.earphone.EarphoneRepositoryClientImpl"
private const val MENU = "com.coui.appcompat.preference.COUIMenuPreference"

internal class CandidateMismatch(val count: Int) : IllegalStateException("Expected one candidate, found $count")

private fun <T> List<T>.unique(predicate: (T) -> Boolean = { true }): T {
    val matches = filter(predicate)
    if (matches.size != 1) throw CandidateMismatch(matches.size)
    return matches.first()
}

internal class LocalRules(private val apk: ApkBinaryInspector, graphFactory: () -> SymbolGraph) {
    private val graph by lazy(graphFactory)
    private val solved = mutableMapOf<String, List<SymbolBundle>>()

    fun solve(spec: MelodyAnchorSpec): List<SymbolBundle> =
        solved.getOrPut(spec.id) { resolve(spec) }

    private fun owner(id: String) = solve(requireNotNull(C.spec(id))).unique().className

    private fun find(
        cls: String? = null,
        proto: String? = null,
        name: String? = null,
        text: String? = null,
        number: Int? = null,
        usingResourceNames: List<String> = emptyList(),
    ): List<String> {
        val numbers = listOfNotNull(number) + usingResourceNames.map {
            apk.resolveResourceId(it.substringBefore('/'), it.substringAfter('/')) ?: return emptyList()
        }
        return graph.methods(MethodFilter(cls, name, proto, listOfNotNull(text), numbers))
    }

    private fun method(cls: String, proto: String? = null, name: String? = null, text: String? = null) =
        find(cls, proto, name, text).unique()

    private fun field(cls: String, type: String) = graph.fields(cls).unique { it.endsWith(":$type") }

    private fun whitelist() = find(proto = "($S)$CONFIG").filter {
        val parent = graph.parent(it.owner)
        parent != null && parent != "java.lang.Object" && find(it.owner, "($S$S)$CONFIG").size == 1 &&
            find(parent).any { m -> m.prototype.startsWith("($S$S)Landroidx/lifecycle/") }
    }.also { require(it.size == 2 && it.map { m -> graph.parent(m.owner) }.distinct().size == 1) }

    private fun resolve(spec: MelodyAnchorSpec): List<SymbolBundle> {
        val stable = spec.baselineClasses.firstOrNull().orEmpty()
        fun bundle(cls: String, vararg roles: Pair<String, String>) = SymbolBundle(cls, mapOf(*roles))
        fun one(cls: String, vararg roles: Pair<String, String>) = listOf(bundle(cls, *roles))
        fun target(m: String) = one(m.owner, "target" to m)
        fun checked(name: String, proto: String? = null) = one(stable, name to method(stable, proto, name))
        val component = spec.query as? MelodyAnchorQuery.ManifestComponent
        if (component != null) {
            val cls = apk.component(component.key) ?: return emptyList()
            val signature = when (spec.id) {
                C.REDIRECT_SETGATE -> "onReceive(Landroid/content/Context;Landroid/content/Intent;)V"
                C.PROVIDER_MY_DEVICE -> "call($S$S$S$BUNDLE)$BUNDLE"
                C.PROVIDER_BATTERY -> "query(Landroid/net/Uri;[$S$S[$S$S)Landroid/database/Cursor;"
                else -> "call($S$S$BUNDLE)$BUNDLE"
            }
            val prefix = "${cls.dexType()}->"
            if (spec.id == C.CARD_WIDGET_PROVIDER) {
                return one(cls, "target" to prefix + signature,
                    "observe" to prefix + "onCardsObserve(Landroid/content/Context;Ljava/util/List;)V",
                    "create" to prefix + "onCardCreate(Landroid/content/Context;$S)V")
            }
            return target(prefix + signature)
        }
        return when (spec.id) {
            C.DISCOVERY_ROUTER -> {
                val route = graph.methods(MethodFilter(usingStrings = listOf("HeyRouter", "navigation to ", "route_path"))).unique()
                val cls = route.owner
                method(cls, "($S)V", "<init>")
                val navigate = method(cls, "(Landroid/content/Context;)V")
                require(route in graph.invokes(navigate))
                one(cls, "flagMethod" to method(cls, "(I)V"), "extraMethod" to method(cls, "($S$S)V"),
                    "navigateMethod" to navigate, "optionsField" to field(cls, BUNDLE))
            }
            C.DISCOVERY_ACTION_MANAGER -> {
                val showing = find(proto = "($S)Z", text = "isDiscoveryShowing true from starting").unique()
                val cls = showing.owner
                val show = method(cls, "($S$S${S}IIZ)V", text = "showDiscoveryActivity pid=")
                require(showing in graph.invokes(show))
                val parent = requireNotNull(graph.parent(cls))
                require(parent.startsWith("com.oplus.melody.model.scan."))
                one(cls, "isShowing" to showing, "instance" to method(parent, "()${parent.dexType()}"),
                    "applicationCreate" to method(APP.className(), "()V", "onCreate"))
            }
            C.DISCOVERY_VIEW_MODEL -> listOf(discoveryViewModel(stable))
            C.DISCOVERY_CONNECTED_STATE -> {
                val image = find(proto = "(${IMAGE}Ljava/io/File;Z)V", text = "DiscoveryViewStateConnectedImpl").unique()
                find(image.owner, usingResourceNames = listOf("id/melody_app_discovery_connected_batteries_horizontal")).unique()
                one(image.owner, "loadImage" to image)
            }
            C.SETTINGS_PODS_DATA_MANAGER -> {
                val check = find(proto = "($S)Z").unique { candidate ->
                    val cls = candidate.owner
                    graph.usingFields(candidate).any { it.owner == cls && it.endsWith(":Ljava/util/List;") } &&
                        find(cls, "()${cls.dexType()}").size == 1
                }
                val cls = check.owner
                one(cls, "check" to check, "factory" to method(cls, "()${cls.dexType()}"),
                    "rows" to field(cls, "Ljava/util/List;"))
            }
            C.SETTINGS_DEVICE_DETAIL -> {
                val cls = find(text = "enter_my_bluetooth_earphone_key").map { it.owner }.distinct().unique {
                    find(it, "()V", "onResume").size == 1
                }
                target(method(cls, "()V", "onResume"))
            }
            C.TRANSPORT_CLIENT -> target(find(proto = "(Ljava/util/UUID;)V", text = "BRClientDevice").unique())
            C.TRANSPORT_WRITE -> target(find(proto = "([B[BJ)V", text = "composeData").unique())
            C.REDIRECT_V0 -> {
                val proto = "(I$S)$FUTURE"
                val client = find(CLIENT, proto, text = "macAddress", number = 3058).unique()
                val write = find(proto = "(II$S)$FUTURE", text = "setCurrentNoiseReduction addr is null!").unique()
                val server = graph.callers(write).unique {
                    it.owner == write.owner && it.prototype == proto && it.memberName == client.memberName
                }
                require(server.owner != CLIENT && graph.parent(server.owner) == graph.parent(CLIENT))
                listOf(bundle(CLIENT, "target" to client), bundle(server.owner, "target" to server))
            }
            C.REDIRECT_V0_RESULT -> {
                val status = find(proto = "()I", name = "getSetCommandStatus").unique {
                    find(it.owner, "()$S", "getAddress").size == 1
                }
                one(status.owner, "setAddress" to method(status.owner, "($S)V", "setAddress"),
                    "setStatus" to method(status.owner, "(I)V", "setSetCommandStatus"),
                    "status" to status, "address" to method(status.owner, "()$S", "getAddress"))
            }
            C.PANEL_GROUP_OBSERVER -> {
                val callback = find(proto = "($OBJ)V", name = "onChanged", text = "settingListChanged...").unique()
                val capture = field(callback.owner, OBJ)
                require(capture in graph.usingFields(callback))
                val ctor = method(callback.owner, "(I$OBJ)V", "<init>")
                val registration = find(proto = "(Landroid/view/View;$BUNDLE)V", name = "onViewCreated",
                    text = "DetailMainPreferenceFragment").unique { ctor in graph.invokes(it) }
                one(callback.owner, "changed" to callback, "capture" to capture, "registration" to registration)
            }
            C.PANEL_DEVICE_CONTROL_WIDGET -> {
                val bind = method(stable, "(Ljava/util/ArrayList;)V")
                val mode = "com.oplus.iotui.model.ModeItem"
                require(graph.invokes(bind).any { it.owner == mode })
                val setter = find(mode, "($S)V").unique {
                    "${mode.dexType()}->name:$S" in graph.usingFields(it)
                }
                one(stable, "bind" to bind, "label" to setter)
            }
            C.PANEL_PREFERENCE_CATEGORY -> checked("onAttached", "()V")
            C.PANEL_COUI_MENU_PREFERENCE -> {
                val setters = find(MENU, "([Ljava/lang/CharSequence;)V")
                // Only the values setter also reads the entries array.
                val arrays = setters.associateWith { m ->
                    graph.usingFields(m).distinct().count { it.endsWith(":[Ljava/lang/CharSequence;") }
                }
                one(MENU, "entries" to setters.unique { arrays[it] == 1 },
                    "values" to setters.unique { arrays[it] == 2 }, "value" to method(MENU, "($S)V"))
            }
            C.BTSDK_DEVICE_INFO_MANAGER -> {
                val update = find(stable, "(I$S)V")
                val add = method(stable, "(I$S)V", text = "addDeviceAddressWithProductId")
                val set = update.unique { it != add && graph.invokes(it).any { call -> call.memberName == "setProductId" } }
                one(stable, "create" to method(stable, "(I$BT$S$S)$INFO"),
                    "findByAddress" to method(stable, "($S)$INFO"), "checkGet" to method(stable, "($BT)$INFO"),
                    "getOrGenerate" to method(stable, "($BT)V"), "addWithProductId" to method(stable, "(I$BT)V"),
                    "addAddressWithProductId" to add, "setProductId" to set,
                    "updateStateC" to method(stable, "($INFO)V", text = "updateConnectionState bluetoothDevice is null"),
                    "updateStateE" to method(stable, "($INFO)V", text = "checkUpdateConnectionState deviceInfo is null!"))
            }
            C.BTSDK_DEVICE_INFO -> checked("getDeviceAddress", "()$S")
            C.BTSDK_NOISE_INFO -> one(stable,
                "index" to method(stable, "()I", "getCurrentNoiseReductionModeIndex"),
                "set" to method(stable, "(IZ)V", "setCurrentNoiseReductionModeValue"))
            C.DTO_EARPHONE -> checked("getMacAddress", "()$S")
            C.DTO_WHITELIST_CONFIG -> one(stable,
                "function" to method(stable, "()Lcom/oplus/melody/common/data/WhitelistConfigDTO\$Function;", "getFunction"),
                "parse" to method("com.oplus.melody.common.util.JsonUtils", "(${S}Ljava/lang/reflect/Type;)$OBJ"))
            C.DTO_WHITELIST_CONTENT -> checked("getWhiteList", "()Ljava/util/List;")
            C.WHITELIST_REPO_IMPL -> whitelist().map {
                bundle(it.owner, "byMac" to it, "byIdName" to method(it.owner, "($S$S)$CONFIG"))
            }
            C.WHITELIST_REPO_MAPPER -> {
                val base = requireNotNull(graph.parent(whitelist().first().owner))
                val source = find(base).unique { it.prototype.startsWith("($S$S)Landroidx/lifecycle/") }
                val calls = graph.invokes(source)
                val map = calls.unique { it.prototype.startsWith("(Landroidx/lifecycle/") &&
                    it.substringAfter(')') == source.substringAfter(')') }
                val mapper = calls.unique { it.endsWith("-><init>(I$OBJ$OBJ)V") }.owner
                val apply = method(mapper, "($OBJ)$OBJ", "apply")
                require(graph.invokes(apply).any { it.contains("WhitelistContentDO;->getWhiteList(") })
                require(graph.interfaces(mapper).any { map.contains(it.dexType()) })
                one(base, "liveData" to source, "map" to map, "apply" to apply)
            }
            C.WHITELIST_UTILS -> {
                val product = find(proto = "(Ljava/util/Collection;$S$S)$CONFIG").unique()
                one(product.owner, "byProduct" to product,
                    "byDevice" to method(product.owner, "(${BT}Ljava/util/Collection;)$CONFIG"))
            }
            C.CARD_VO -> {
                val enabled = find(proto = "()Z", name = "getNoiseEnabled").unique {
                    find(it.owner, "()$S", "getMDeviceId").size == 1 &&
                        find(it.owner, "()$S", "getProductImageSrc").size == 1
                }
                val cls = enabled.owner
                one(cls, "enabled" to enabled, "transparent" to method(cls, name = "getNoiseTransparent"),
                    "close" to method(cls, name = "getNoiseClose"), "anc" to method(cls, name = "getNoiseReduction"))
            }
            C.CARD_SENDER -> {
                val push = find(proto = "(${owner(C.CARD_VO).dexType()})V", text = "MelodyCardDataSender").unique()
                one(push.owner, "push" to push)
            }
            C.CARD_MENU_BUILDER -> {
                val build = find(proto = "($APP$S${ROW}Lcom/oplus/melody/btsdk/api/data/CurrentNoiseModeInfo;Ljava/util/List;I)V").unique()
                one(build.owner, "build" to build, "restore" to method(build.owner, "($APP$ROW)V"))
            }
            C.CARD_MENU_SDK_MANAGER -> one(stable,
                "find" to method(stable, "($S)$ROW", text = "query by mac count: "),
                "add" to method(stable, "($ROW)V", text = "add device: "),
                "update" to method(stable, "($ROW)V", text = "update device: "))
            C.ANC_REFRESH_ITEM -> {
                val vo = owner(C.ANC_REFRESH_VO).dexType()
                one(stable, "changed" to method(stable, "($vo)V", "onEarphoneDataChanged"), "vo" to field(stable, vo))
            }
            C.ANC_REFRESH_ONE_SPACE -> {
                val refresh = find(proto = "()V", text = "updateNoiseMenuCheckState mNoiseReductionVO is null!").unique()
                val cls = refresh.owner
                one(cls, "refresh" to refresh, "vo" to field(cls, owner(C.ANC_REFRESH_VO).dexType()),
                    "mode" to field(cls, "Lcom/oplus/melody/common/data/WhitelistConfigDTO\$NoiseReductionMode;"),
                    "menu" to field(cls, MENU.dexType()))
            }
            C.ANC_REFRESH_VO -> {
                val support = find(name = "supportStrongNoiseReductionRealTime").unique {
                    find("com.oplus.melody.ui.component.detail.noisereduction.NoiseReductionItem",
                        "(${it.owner.dexType()})V", "onEarphoneDataChanged").size == 1
                }
                one(support.owner, "support" to support, "index" to graph.fields(support.owner).unique {
                    it.endsWith("->mCurrentNoiseReductionModeIndex:I")
                })
            }
            C.EARPHONE_REPOSITORY -> {
                val base = requireNotNull(graph.parent(CLIENT))
                val instance = method(base, "()${base.dexType()}")
                val active = find(CLIENT, number = 3071).unique { it.prototype.startsWith("()Landroidx/lifecycle/") }
                val stream = find(CLIENT, number = 3025).unique { it.prototype.startsWith("($S)Landroidx/lifecycle/") }
                val derived = find(base).unique { m ->
                    m.prototype.startsWith("($S)Landroidx/lifecycle/") &&
                        graph.invokes(m).any { it.owner == base && it.prototype == stream.prototype }
                }
                val raw = graph.invokes(derived).unique { it.owner == base && it.prototype == stream.prototype }
                val dto = method(CLIENT, "($S)Lcom/oplus/melody/model/repository/earphone/EarphoneDTO;")
                one(base, "current" to method(base, dto.prototype, dto.memberName), "instance" to instance, "raw" to raw, "derived" to derived,
                    "stream" to method(base, stream.prototype, stream.memberName),
                    "active" to method(base, active.prototype, active.memberName))
            }
            C.DETAIL_IMAGE_PLACEHOLDER -> {
                val query = spec.query as MelodyAnchorQuery.Fallback
                val candidates = query.queries.asSequence().map {
                    val resource = (it as MelodyAnchorQuery.Graph).resource ?: error("Missing drawable")
                    find(stable, "()V", usingResourceNames = listOf(resource))
                }.firstOrNull { it.isNotEmpty() }.orEmpty()
                one(stable, "target" to candidates.unique(),
                    "image" to field(stable, IMAGE), "loading" to field(stable, "Lcom/airbnb/lottie/LottieAnimationView;"),
                    "vm" to field(stable, VM))
            }
            C.ONESPACE_IMAGE_PLACEHOLDER -> {
                val base = requireNotNull(graph.parent(stable))
                val vm = "Lcom/oplus/melody/onespace/OneSpaceVM;"
                one(stable, "target" to method(stable, "($IMAGE)V"), "image" to field(stable, IMAGE),
                    "vm" to field(base, vm), "getVm" to method(base, "()$vm"))
            }
            C.DETAIL_HEADER_BIND -> target(method(stable, "($VM)V", "setViewModel"))
            C.DEVICE_RES_UTILS -> {
                val args = "(I$S$S)"
                val future = find(proto = args + FUTURE, text = "requestBoxImage address = ").unique()
                val outer = graph.callers(future).unique { it.owner == future.owner && it.prototype == args + S }
                val inner = graph.invokes(outer).unique { it.owner == future.owner && it.prototype == args + S }
                one(future.owner, "box_image_str_outer" to outer, "box_image_str_inner" to inner,
                    "box_image_future" to future)
            }
            C.DTO_DETAIL_SOURCE -> {
                val getPic = find(proto = "()$S", name = "getPicFilePath").unique {
                    find(it.owner, "()$S", "getWebpFilePath").size == 1 &&
                        find(it.owner, "()$S", "getModelFilePath").size == 1
                }
                val cls = getPic.owner
                one(cls,
                    "setProductId" to method(cls, "($S)V", "setProductId"),
                    "setColorId" to method(cls, "(I)V", "setColorId"),
                    "setPicFilePath" to method(cls, "($S)V", "setPicFilePath"),
                    "getPicFilePath" to getPic,
                    "getWebpFilePath" to method(cls, "()$S", "getWebpFilePath"),
                    "getModelFilePath" to method(cls, "()$S", "getModelFilePath"))
            }
            C.DETAIL_REPOSITORY -> {
                val dto = owner(C.DTO_DETAIL_SOURCE).dexType()
                val cachedProto = "(I$S)$dto"
                val impls = find(proto = cachedProto).filter { m ->
                    val parent = graph.parent(m.owner)
                    parent != null && parent != "java.lang.Object" && find(parent, cachedProto).size == 1
                }
                require(impls.size == 2 && impls.map { graph.parent(it.owner) }.distinct().size == 1)
                val client = impls.unique { find(it.owner, "(I$S)$FUTURE", number = 11002).size == 1 }
                val server = impls.unique { it.owner != client.owner }
                val clientDefault = find(client.owner, "(I$S)$FUTURE", number = 11002).unique()
                val clientModel = find(client.owner, "(I$S)$FUTURE", number = 11003).unique()
                val serverDefault = method(server.owner, "(I$S)$FUTURE", clientDefault.memberName)
                val serverModel = method(server.owner, "(I$S)$FUTURE", clientModel.memberName)
                val handle = method(server.owner, "(Landroid/os/Message;)Z", "handleMessage")
                val calls = graph.invokes(handle)
                require(serverDefault in calls && serverModel in calls)
                listOf(
                    bundle(client.owner, "cached" to client, "defaultSource" to clientDefault, "modelSource" to clientModel),
                    bundle(server.owner, "cached" to server, "defaultSource" to serverDefault, "modelSource" to serverModel),
                )
            }
            C.DOWNLOAD_REPOSITORY -> {
                val control = find(proto = "(I$S)$FUTURE", text = "control_").unique { candidate ->
                    graph.invokes(candidate).any { it.owner == candidate.owner && it.prototype == "(I$S$S${S}Z)$FUTURE" }
                }
                one(control.owner, "controlSource" to control)
            }
            else -> emptyList()
        }
    }

    private fun discoveryViewModel(vm: String): SymbolBundle {
        val activity = "com.oplus.melody.app.discovery.DiscoveryDialogActivity"
        val load = method(vm, "(I$S$S)$FUTURE")
        val dto = owner(C.DTO_EARPHONE).dexType()
        val project = find(vm, text = "createLiveDataHolder start").unique {
            it.prototype.startsWith("($S$dto")
        }
        val vo = project.prototype.substringAfter(')').className()
        require(project.prototype == "($S$dto${vo.dexType()})${vo.dexType()}")
        val calls = graph.invokes(project)
        val getStates = find(name = "getDiscoveryStates").unique { it.owner.startsWith("${vm.substringBeforeLast('.')}.") }
        val zip = getStates.owner
        val states = getStates.prototype.substringAfter(')').className()
        val anim = method(states, name = "getConnectedState").prototype.substringAfter(')').className()
        val resource = "com.oplus.melody.model.zipdata.MelodyResourceDO"
        listOf(vo, zip, states, anim, resource).forEach { method(it, "()V", "<init>") }
        val members = mutableMapOf(
            "viewModel" to field(activity, vm.dexType()),
            "create" to method(activity, "($BUNDLE)V", "onCreate"),
            "destroy" to method(activity, "()V", "onDestroy"),
            "load" to load,
            "project" to project,
        )
        fun setter(cls: String, name: String, type: String) {
            val descriptor = method(cls, "($type)V", name)
            if (cls == vo) require(descriptor in calls)
            members[name] = descriptor
        }
        setter(zip, "setDiscoveryStates", states.dexType())
        setter(requireNotNull(graph.parent(zip)), "setRootPath", S)
        setter(states, "setConnectedState", anim.dexType())
        setter(states, "setBackConnectedState", anim.dexType())
        setter(anim, "setBatteryGroupStyle", "I")
        setter(anim, "setShowTitleRes", "Z")
        setter(anim, "setShowBatteryRes", "Z")
        setter(anim, "setCloseDelay", "J")
        setter(anim, "setFgAnimRes", resource.dexType())
        setter(resource, "setPath", S)
        for (name in listOf("setId", "setName", "setProductId")) setter(vo, name, S)
        for (name in listOf("setProductColorId", "setConnectState", "setDiscoveryState")) setter(vo, name, "I")
        setter(vo, "setDeviceBonded", "Z")
        for (slot in listOf("Left", "Right", "Box")) {
            setter(vo, "set${slot}Battery", "I")
            setter(vo, "set${slot}Charging", "Z")
        }
        return SymbolBundle(vm, members)
    }
}
