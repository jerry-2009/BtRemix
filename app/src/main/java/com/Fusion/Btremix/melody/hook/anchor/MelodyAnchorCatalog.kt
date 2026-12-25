package com.Fusion.Btremix.melody.hook.anchor

/**
 * The single source of truth for every host anchor the module hooks
 * (`HANDOFF_MELODY_M6_PLAN.md` §1, revised after the first real host update).
 *
 * Anchor ids are stable and are what appears in `melody.anchor.*` events, the `melody_anchor_report_v1`
 * preference and the update prompt. Do not rename them.
 *
 * Matcher notes (all shapes are taken from the 17.6.3 dex, see `docs/melody-capability-map.md` §9):
 *  - framework/`com.oplus.melody`-stable types are the strongest handles (R8 cannot rename them);
 *  - the *recorded packages* are kept for documentation/reporting only - the DexKit scan is global,
 *    because the short packages (`c7`, `D0`, `A9`, `n7`, `Ba`, `i9`) are renamed every release too.
 */
internal object MelodyAnchorCatalog {

    const val DISCOVERY_ROUTER = "discovery.router"
    const val DISCOVERY_ACTION_MANAGER = "discovery.action_manager"
    const val DISCOVERY_VIEW_MODEL = "discovery.view_model"
    const val DISCOVERY_CONNECTED_STATE = "discovery.connected_state"

    // --- transport suppression (M3.4) --------------------------------------------------------------

    const val TRANSPORT_CLIENT = "transport.client"
    const val TRANSPORT_WRITE = "transport.write"

    // --- ANC write redirects (M5.1/M5.2/M5.3) ------------------------------------------------------

    const val REDIRECT_V0 = "redirect.v0"
    const val REDIRECT_V0_RESULT = "redirect.v0.result"
    const val REDIRECT_SETGATE = "redirect.setgate"
    const val REDIRECT_PROVIDER = "redirect.provider"

    // --- detail panel (M4.2) -----------------------------------------------------------------------

    const val PANEL_GROUP_OBSERVER = "panel.group_observer"
    const val PANEL_DEVICE_CONTROL_WIDGET = "panel.device_control_widget"
    const val PANEL_PREFERENCE_CATEGORY = "panel.preference_category"
    const val PANEL_COUI_MENU_PREFERENCE = "panel.coui_menu_preference"

    // --- registry / DTOs (M3.4, M4.3) --------------------------------------------------------------

    const val BTSDK_DEVICE_INFO_MANAGER = "btsdk.device_info_manager"
    const val BTSDK_DEVICE_INFO = "btsdk.device_info"
    const val BTSDK_NOISE_INFO = "btsdk.current_noise_mode_info"
    const val DTO_EARPHONE = "dto.earphone"

    // --- providers / whitelist (M3.3, M3.4b, M4.1) -------------------------------------------------

    const val PROVIDER_ALIVE = "provider.melody_alive"
    const val PROVIDER_MY_DEVICE = "provider.my_device"
    const val PROVIDER_BATTERY = "provider.battery"
    const val DTO_WHITELIST_CONFIG = "dto.whitelist_config"
    const val DTO_WHITELIST_CONTENT = "dto.whitelist_content"
    const val WHITELIST_REPO_MAPPER = "whitelist.repo_mapper"
    const val WHITELIST_REPO_IMPL = "whitelist.repo_impl"
    const val WHITELIST_UTILS = "whitelist.utils"

    // --- device card / refresh (M5.1 follow-up) ----------------------------------------------------

    const val CARD_SENDER = "card.data_sender"
    const val CARD_VO = "card.data_vo"
    const val CARD_MENU_BUILDER = "card.menu_builder"
    const val CARD_MENU_SDK_MANAGER = "card.menu_sdk_manager"
    const val CARD_WIDGET_PROVIDER = "card.widget_provider"
    const val ANC_REFRESH_ITEM = "anc.refresh_item"
    const val ANC_REFRESH_ONE_SPACE = "anc.refresh_one_space"
    const val ANC_REFRESH_VO = "anc.refresh_vo"
    const val EARPHONE_REPOSITORY = "repo.earphone"

    // --- header artwork (M7) -----------------------------------------------------------------------

    const val DETAIL_IMAGE_PLACEHOLDER = "detail.image_placeholder"
    const val ONESPACE_IMAGE_PLACEHOLDER = "onespace.image_placeholder"
    const val DETAIL_HEADER_BIND = "detail.header_bind"
    const val DEVICE_RES_UTILS = "artwork.device_res_utils"
    const val DTO_DETAIL_SOURCE = "dto.detail_source"
    const val DETAIL_REPOSITORY = "repo.detail"
    const val DOWNLOAD_REPOSITORY = "repo.download"

    // --- wirelesssettings branch (M3.4c) -----------------------------------------------------------

    const val SETTINGS_PODS_DATA_MANAGER = "settings.pods_data_manager"
    const val SETTINGS_DEVICE_DETAIL = "settings.device_detail"

    private const val EARPHONE_PKG = "com.oplus.melody.model.repository.earphone"
    private const val BTSDK_MANAGER_PKG = "com.oplus.melody.btsdk.api.manager"
    private const val BTSDK_DATA_PKG = "com.oplus.melody.btsdk.api.data"
    private const val MY_DEVICES_PKG = "com.oplus.melody.mydevices.devicecard"
    private const val WHITELIST_PKG = "com.oplus.melody.common.data"
    private const val WHITELIST_UTIL_PKG = "com.oplus.melody.common.util"
    private const val SETGATE_PKG = "com.oplus.melody.mydevices.devicecard.noisereduction"
    private const val PROVIDER_PKG = "com.oplus.melody.provider"
    private const val DEVICE_CONTROL_PKG = "com.oplus.melody.ui.widget.devicecontrol"
    private const val NOISE_ITEM_PKG = "com.oplus.melody.ui.component.detail.noisereduction"

    private const val DISCOVERY = "com.oplus.melody.app.discovery"

    // Obfuscated owners have no name fallback. Only a complete graph match can activate them.
    private fun discovery(id: String, pkg: String, stable: String? = null) = MelodyAnchorSpec(
        id = id,
        host = MelodyAnchorHost.Melody,
        feature = id,
        baselineClasses = listOfNotNull(stable),
        packages = listOf(pkg),
        query = MelodyAnchorQuery.Graph(id),
    )

    val all: List<MelodyAnchorSpec> = listOf(
        discovery(DISCOVERY_ROUTER, "com.oplus.melody.ui.base"),
        discovery(DISCOVERY_ACTION_MANAGER, "com.oplus.melody.model.scan"),
        discovery(DISCOVERY_VIEW_MODEL, DISCOVERY, "$DISCOVERY.DiscoveryDialogViewModel"),
        discovery(DISCOVERY_CONNECTED_STATE, DISCOVERY),
        MelodyAnchorSpec(
            id = TRANSPORT_CLIENT,
            host = MelodyAnchorHost.Melody,
            feature = "transport.client",
            baselineClasses = listOf("c7.b"),
            packages = listOf("c7"),
            query = MelodyAnchorQuery.Graph(TRANSPORT_CLIENT),
            methodAnchor = true,
        ),
        MelodyAnchorSpec(
            id = TRANSPORT_WRITE,
            host = MelodyAnchorHost.Melody,
            feature = "transport.write",
            baselineClasses = listOf("d7.a"),
            packages = listOf("d7"),
            query = MelodyAnchorQuery.Graph(TRANSPORT_WRITE),
            methodAnchor = true,
            allowAbstract = true,
        ),
        MelodyAnchorSpec(
            id = REDIRECT_V0,
            host = MelodyAnchorHost.Melody,
            feature = "redirect.v0",
            baselineClasses = listOf("$EARPHONE_PKG.EarphoneRepositoryClientImpl", "$EARPHONE_PKG.J"),
            packages = listOf(EARPHONE_PKG),
            query = MelodyAnchorQuery.Graph(REDIRECT_V0),
            methodAnchor = true,
            allowMultiple = true,
        ),
        MelodyAnchorSpec(
            id = REDIRECT_V0_RESULT,
            host = MelodyAnchorHost.Melody,
            feature = "redirect.v0.return_dto",
            baselineClasses = listOf("$EARPHONE_PKG.O"),
            packages = listOf(EARPHONE_PKG),
            query = MelodyAnchorQuery.Graph(REDIRECT_V0_RESULT),
        ),
        MelodyAnchorSpec(
            id = REDIRECT_SETGATE,
            host = MelodyAnchorHost.Melody,
            feature = "redirect.setgate",
            baselineClasses = listOf("$SETGATE_PKG.NoiseReductionCommand"),
            packages = listOf(SETGATE_PKG),
            query = MelodyAnchorQuery.ManifestComponent("receiver:com.oplus.melody.setgate"),
            methodAnchor = true,
        ),
        MelodyAnchorSpec(
            id = REDIRECT_PROVIDER,
            host = MelodyAnchorHost.Melody,
            feature = "redirect.provider",
            baselineClasses = listOf("$PROVIDER_PKG.EarphoneControlProvider"),
            packages = listOf(PROVIDER_PKG),
            query = MelodyAnchorQuery.ManifestComponent("provider:com.oplus.melody.provider.EarphoneControlProvider"),
            methodAnchor = true,
        ),
        MelodyAnchorSpec(
            id = PANEL_GROUP_OBSERVER,
            host = MelodyAnchorHost.Melody,
            feature = "panel.model",
            baselineClasses = listOf("A9.f"),
            packages = listOf("A9"),
            query = MelodyAnchorQuery.Graph(PANEL_GROUP_OBSERVER),
        ),
        MelodyAnchorSpec(
            id = PANEL_DEVICE_CONTROL_WIDGET,
            host = MelodyAnchorHost.Melody,
            feature = "panel.anc_label",
            baselineClasses = listOf("$DEVICE_CONTROL_PKG.DeviceControlWidget"),
            packages = listOf(DEVICE_CONTROL_PKG),
            query = MelodyAnchorQuery.Graph(PANEL_DEVICE_CONTROL_WIDGET),
        ),
        MelodyAnchorSpec(
            id = PANEL_PREFERENCE_CATEGORY,
            host = MelodyAnchorHost.Melody,
            feature = "panel.category",
            baselineClasses = listOf(
                "com.oplus.melody.common.widget.MelodyCOUIPreferenceCategory",
                "com.coui.appcompat.preference.COUIPreferenceCategory",
            ),
            packages = listOf("com.oplus.melody.common.widget", "com.coui.appcompat.preference"),
            query = MelodyAnchorQuery.Graph(PANEL_PREFERENCE_CATEGORY),
        ),
        MelodyAnchorSpec(
            id = PANEL_COUI_MENU_PREFERENCE,
            host = MelodyAnchorHost.Melody,
            feature = "panel.menu_preference",
            baselineClasses = listOf("com.coui.appcompat.preference.COUIMenuPreference"),
            packages = listOf("com.coui.appcompat.preference"),
            query = MelodyAnchorQuery.Graph(PANEL_COUI_MENU_PREFERENCE),
        ),
        MelodyAnchorSpec(
            id = BTSDK_DEVICE_INFO_MANAGER,
            host = MelodyAnchorHost.Melody,
            feature = "deviceinfo.manager",
            baselineClasses = listOf("$BTSDK_MANAGER_PKG.DeviceInfoManager"),
            packages = listOf(BTSDK_MANAGER_PKG),
            query = MelodyAnchorQuery.Graph(BTSDK_DEVICE_INFO_MANAGER),
        ),
        MelodyAnchorSpec(
            id = BTSDK_DEVICE_INFO,
            host = MelodyAnchorHost.Melody,
            feature = "deviceinfo.data",
            baselineClasses = listOf("$BTSDK_DATA_PKG.DeviceInfo"),
            packages = listOf(BTSDK_DATA_PKG),
            query = MelodyAnchorQuery.Graph(BTSDK_DEVICE_INFO),
        ),
        MelodyAnchorSpec(
            id = BTSDK_NOISE_INFO,
            host = MelodyAnchorHost.Melody,
            feature = "anc.noise_info",
            baselineClasses = listOf("$BTSDK_DATA_PKG.CurrentNoiseModeInfo"),
            packages = listOf(BTSDK_DATA_PKG),
            query = MelodyAnchorQuery.Graph(BTSDK_NOISE_INFO),
        ),
        MelodyAnchorSpec(
            id = DTO_EARPHONE,
            host = MelodyAnchorHost.Melody,
            feature = "dto.earphone",
            baselineClasses = listOf("$EARPHONE_PKG.EarphoneDTO"),
            packages = listOf(EARPHONE_PKG),
            query = MelodyAnchorQuery.Graph(DTO_EARPHONE),
        ),
        MelodyAnchorSpec(
            id = PROVIDER_ALIVE,
            host = MelodyAnchorHost.Melody,
            feature = "provider.alive",
            baselineClasses = listOf("com.oplus.melody.alive.provider.MelodyAliveProvider"),
            packages = listOf("com.oplus.melody.alive.provider"),
            query = MelodyAnchorQuery.ManifestComponent("provider:com.oplus.melody.providers.MelodyProvider"),
        ),
        MelodyAnchorSpec(
            id = PROVIDER_BATTERY,
            host = MelodyAnchorHost.Melody,
            feature = "provider.battery",
            baselineClasses = listOf("$PROVIDER_PKG.BatteryProvider"),
            packages = listOf(PROVIDER_PKG),
            query = MelodyAnchorQuery.ManifestComponent("provider:com.oplus.melody.BatteryProvider"),
        ),
        MelodyAnchorSpec(
            id = PROVIDER_MY_DEVICE,
            host = MelodyAnchorHost.Melody,
            feature = "provider.my_device",
            baselineClasses = listOf("$MY_DEVICES_PKG.MyDeviceProvider"),
            packages = listOf(MY_DEVICES_PKG),
            query = MelodyAnchorQuery.ManifestComponent("provider:com.oplus.melody.devicecard.MyDeviceProvider"),
        ),
        MelodyAnchorSpec(
            id = DTO_WHITELIST_CONFIG,
            host = MelodyAnchorHost.Melody,
            feature = "whitelist.dto",
            baselineClasses = listOf("$WHITELIST_PKG.WhitelistConfigDTO"),
            packages = listOf(WHITELIST_PKG),
            query = MelodyAnchorQuery.Graph(DTO_WHITELIST_CONFIG),
        ),
        MelodyAnchorSpec(
            id = DTO_WHITELIST_CONTENT,
            host = MelodyAnchorHost.Melody,
            feature = "whitelist.content",
            baselineClasses = listOf("$WHITELIST_PKG.WhitelistContentDO"),
            packages = listOf(WHITELIST_PKG),
            query = MelodyAnchorQuery.Graph(DTO_WHITELIST_CONTENT),
        ),
        MelodyAnchorSpec(
            id = WHITELIST_REPO_MAPPER,
            host = MelodyAnchorHost.Melody,
            feature = "whitelist.live_data",
            baselineClasses = listOf("D0.d"),
            packages = listOf("D0"),
            query = MelodyAnchorQuery.Graph(WHITELIST_REPO_MAPPER),
        ),
        MelodyAnchorSpec(
            id = WHITELIST_REPO_IMPL,
            host = MelodyAnchorHost.Melody,
            feature = "whitelist.repo",
            baselineClasses = listOf("com.oplus.melody.model.repository.whitelist.a", "c9.b"),
            packages = listOf("com.oplus.melody.model.repository.whitelist", "c9"),
            query = MelodyAnchorQuery.Graph(WHITELIST_REPO_IMPL),
            allowMultiple = true,
        ),
        /**
         * `com.oplus.melody.common.util.T` (`WhitelistUtils`): the host's *collection* lookup
         * (`a(Collection, productId, name)` / `b(BluetoothDevice, Collection)`) that the device-centre
         * card rebuild falls back to when the repository answers nothing. It never asks the repository,
         * which is where the `findWhitelistConfig failed … 404` line in the card debug came from.
         *
         * The class name survives (`com.oplus.melody.common.util` is kept), so the baseline is the
         * normal path; the `(Collection, String, String) -> WhitelistConfigDTO` shape is the fallback
         * for a release that renames `T`.
         */
        MelodyAnchorSpec(
            id = WHITELIST_UTILS,
            host = MelodyAnchorHost.Melody,
            feature = "whitelist.lookup",
            baselineClasses = listOf("$WHITELIST_UTIL_PKG.T"),
            packages = listOf(WHITELIST_UTIL_PKG),
            query = MelodyAnchorQuery.Graph(WHITELIST_UTILS),
        ),
        MelodyAnchorSpec(
            id = CARD_SENDER,
            host = MelodyAnchorHost.Melody,
            feature = "card.push",
            baselineClasses = listOf("n7.e\$a"),
            packages = listOf("n7"),
            query = MelodyAnchorQuery.Graph(CARD_SENDER),
        ),
        MelodyAnchorSpec(
            id = CARD_VO,
            host = MelodyAnchorHost.Melody,
            feature = "card.push.vo",
            baselineClasses = listOf("n7.f"),
            packages = listOf("n7"),
            query = MelodyAnchorQuery.Graph(CARD_VO),
        ),
        MelodyAnchorSpec(
            id = CARD_MENU_BUILDER,
            host = MelodyAnchorHost.Melody,
            feature = "anc.card_menu",
            baselineClasses = listOf("i9.c"),
            packages = listOf("i9"),
            query = MelodyAnchorQuery.Graph(CARD_MENU_BUILDER),
        ),
        MelodyAnchorSpec(
            id = CARD_MENU_SDK_MANAGER,
            host = MelodyAnchorHost.Melody,
            feature = "anc.card_menu.sdk",
            baselineClasses = listOf("com.oplus.mydevices.sdk.DeviceInfoManager"),
            packages = listOf("com.oplus.mydevices.sdk"),
            query = MelodyAnchorQuery.Graph(CARD_MENU_SDK_MANAGER),
        ),
        MelodyAnchorSpec(
            id = CARD_WIDGET_PROVIDER,
            host = MelodyAnchorHost.Melody,
            feature = "card.widget",
            baselineClasses = listOf("com.oplus.melody.card.MelodyCardWidgetProvider"),
            packages = listOf("com.oplus.melody.card"),
            query = MelodyAnchorQuery.ManifestComponent("provider:com.oplus.melody.card.MelodyCardWidgetProvider"),
        ),
        MelodyAnchorSpec(
            id = ANC_REFRESH_ITEM,
            host = MelodyAnchorHost.Melody,
            feature = "anc.refresh.item",
            baselineClasses = listOf("$NOISE_ITEM_PKG.NoiseReductionItem"),
            packages = listOf(NOISE_ITEM_PKG),
            query = MelodyAnchorQuery.Graph(ANC_REFRESH_ITEM),
        ),
        MelodyAnchorSpec(
            id = ANC_REFRESH_ONE_SPACE,
            host = MelodyAnchorHost.Melody,
            feature = "anc.refresh.onespace",
            baselineClasses = listOf("com.oplus.melody.onespace.b"),
            packages = listOf("com.oplus.melody.onespace"),
            query = MelodyAnchorQuery.Graph(ANC_REFRESH_ONE_SPACE),
        ),
        MelodyAnchorSpec(
            id = ANC_REFRESH_VO,
            host = MelodyAnchorHost.Melody,
            feature = "anc.refresh.vo",
            baselineClasses = listOf("Ba.z"),
            packages = listOf("Ba"),
            query = MelodyAnchorQuery.Graph(ANC_REFRESH_VO),
        ),
        MelodyAnchorSpec(
            id = EARPHONE_REPOSITORY,
            host = MelodyAnchorHost.Melody,
            feature = "repo.earphone.base",
            baselineClasses = listOf("$EARPHONE_PKG.b"),
            packages = listOf(EARPHONE_PKG),
            query = MelodyAnchorQuery.Graph(EARPHONE_REPOSITORY),
        ),
        /**
         * M7 header artwork. `MelodyDetailModelView.e()` is the detail page's "no product image" branch:
         * it is reached from `d(detailSource)` when the source is empty and from the load-timeout
         * CountDownTimer, and it is the only place `melody_ui_detail_default_img` is painted. The class
         * name is kept because it is inflated from `res/OZ1.xml`; the method name is a recorded baseline,
         * so a renamed release degrades to "the placeholder stays" instead of painting something wrong.
         */
        MelodyAnchorSpec(
            id = DETAIL_IMAGE_PLACEHOLDER,
            host = MelodyAnchorHost.Melody,
            feature = "detail.artwork",
            baselineClasses = listOf("com.oplus.melody.ui.widget.MelodyDetailModelView"),
            packages = listOf("com.oplus.melody.ui.widget"),
            query = MelodyAnchorQuery.Fallback(
                listOf("melody_ui_detail_default_img", "melody_ui_detail_default_img_neck",
                    "melody_ui_detail_default_img_ows").map {
                    MelodyAnchorQuery.Graph(DETAIL_IMAGE_PLACEHOLDER, resource = "drawable/$it")
                },
            ),
            methodAnchor = true,
        ),
        /**
         * M7 header artwork for the OneSpace (负一屏) page. `OneSpaceHeaderPreference.j(ImageView)` is
         * the branch that paints `melody_ui_detail_default_img_*` when the control resource zip carries
         * no detail image; `i(ControlSourceDO)` calls it with the same view when the file is missing.
         * The class name survives R8 because the preference is instantiated by name, so the anchor only
         * depends on the recorded method name.
         */
        MelodyAnchorSpec(
            id = ONESPACE_IMAGE_PLACEHOLDER,
            host = MelodyAnchorHost.Melody,
            feature = "onespace.artwork",
            baselineClasses = listOf("com.oplus.melody.onespace.items.OneSpaceHeaderPreference"),
            packages = listOf("com.oplus.melody.onespace.items"),
            query = MelodyAnchorQuery.Graph(ONESPACE_IMAGE_PLACEHOLDER),
            methodAnchor = true,
        ),
        /**
         * M7 header artwork, early half. The header view is bound right after it is inflated, and that
         * is the first moment both the device view-model (`g`) and the loading animation (`e`, the
         * `LottieAnimationView` the header plays until the product picture resolves) are reachable.
         * Hooking it lets a managed device show its package picture immediately instead of waiting out
         * the 5 s load timer, and lets the spinner be cancelled as soon as the picture is in hand.
         */
        MelodyAnchorSpec(
            id = DETAIL_HEADER_BIND,
            host = MelodyAnchorHost.Melody,
            feature = "detail.artwork.bind",
            baselineClasses = listOf("com.oplus.melody.ui.widget.MelodyDetailModelView"),
            packages = listOf("com.oplus.melody.ui.widget"),
            query = MelodyAnchorQuery.Graph(DETAIL_HEADER_BIND),
            methodAnchor = true,
        ),
        /**
         * `DeviceResUtils` (`e9.h` in 17.6.3): supplies the `com.oplus.melody.fileProvider` box image
         * URI consumed by Device Center (`DeviceInfo.iconUrl`), desktop cards, OneSpace, and capsules.
         * Matched by its two stable shapes: `f(MelodyApplication) -> String` (fileProvider authority)
         * and `a/b/j(int, String, String) -> CompletableFuture` (box image / capsule video requests).
         */
        MelodyAnchorSpec(
            id = DEVICE_RES_UTILS,
            host = MelodyAnchorHost.Melody,
            feature = "artwork.device_res_utils",
            baselineClasses = listOf("e9.h"),
            packages = listOf("e9"),
            query = MelodyAnchorQuery.Graph(DEVICE_RES_UTILS),
        ),
        MelodyAnchorSpec(
            id = DTO_DETAIL_SOURCE,
            host = MelodyAnchorHost.Melody,
            feature = "detail.source_dto",
            baselineClasses = listOf("F8.i"),
            packages = listOf("F8"),
            query = MelodyAnchorQuery.Graph(DTO_DETAIL_SOURCE),
        ),
        MelodyAnchorSpec(
            id = DETAIL_REPOSITORY,
            host = MelodyAnchorHost.Melody,
            feature = "detail.repository",
            baselineClasses = listOf("F8.b", "F8.h"),
            packages = listOf("F8"),
            query = MelodyAnchorQuery.Graph(DETAIL_REPOSITORY),
            allowMultiple = true,
        ),
        MelodyAnchorSpec(
            id = DOWNLOAD_REPOSITORY,
            host = MelodyAnchorHost.Melody,
            feature = "download.repository",
            baselineClasses = listOf("J8.a"),
            packages = listOf("J8"),
            query = MelodyAnchorQuery.Graph(DOWNLOAD_REPOSITORY),
            allowAbstract = true,
        ),
        MelodyAnchorSpec(
            id = SETTINGS_PODS_DATA_MANAGER,
            host = MelodyAnchorHost.Settings,
            feature = "settings.pods",
            // 17.5.17 moved `OplusPodsDataManager` from `E2.b.d(String)` to `O3.b.c(String)`.
            // `E2.b` still exists in the APK, but it is now unrelated to the headset whitelist.
            baselineClasses = listOf("O3.b"),
            packages = listOf("O3"),
            query = MelodyAnchorQuery.Graph(SETTINGS_PODS_DATA_MANAGER),
        ),
        MelodyAnchorSpec(
            id = SETTINGS_DEVICE_DETAIL,
            host = MelodyAnchorHost.Settings,
            feature = "settings.device_detail",
            // `DeviceProfilesSettings.onResume()` owns the ready PreferenceScreen. Hooking the
            // lifecycle rather than the whitelist predicate lets the entry be built dynamically.
            baselineClasses = listOf("com.oplus.wirelesssettings.bluetooth.B"),
            packages = listOf("com.oplus.wirelesssettings.bluetooth"),
            query = MelodyAnchorQuery.Graph(SETTINGS_DEVICE_DETAIL),
            methodAnchor = true,
        ),
    )

    /** Complete role contract for cache validation and the two independent DEX readers. */
    val roles: Map<String, Set<String>> = mapOf(
        DISCOVERY_ROUTER to setOf("flagMethod", "extraMethod", "navigateMethod", "optionsField"),
        DISCOVERY_ACTION_MANAGER to setOf("instance", "isShowing", "applicationCreate"),
        DISCOVERY_VIEW_MODEL to setOf(
            "viewModel", "create", "destroy", "load", "project", "setDiscoveryStates", "setRootPath",
            "setConnectedState", "setBackConnectedState", "setBatteryGroupStyle", "setShowTitleRes",
            "setShowBatteryRes", "setCloseDelay", "setFgAnimRes", "setPath",
            "setId", "setName", "setProductId", "setProductColorId", "setConnectState", "setDiscoveryState",
            "setDeviceBonded", "setLeftBattery", "setRightBattery", "setBoxBattery",
            "setLeftCharging", "setRightCharging", "setBoxCharging",
        ),
        DISCOVERY_CONNECTED_STATE to setOf("loadImage"),
        TRANSPORT_CLIENT to setOf("target"),
        TRANSPORT_WRITE to setOf("target"),
        REDIRECT_V0 to setOf("target"),
        REDIRECT_V0_RESULT to setOf("setAddress", "setStatus", "status", "address"),
        REDIRECT_SETGATE to setOf("target"),
        REDIRECT_PROVIDER to setOf("target"),
        PANEL_GROUP_OBSERVER to setOf("changed", "capture", "registration"),
        PANEL_DEVICE_CONTROL_WIDGET to setOf("bind", "label"),
        PANEL_PREFERENCE_CATEGORY to setOf("onAttached"),
        PANEL_COUI_MENU_PREFERENCE to setOf("entries", "values", "value"),
        BTSDK_DEVICE_INFO_MANAGER to setOf("create", "findByAddress", "checkGet", "getOrGenerate", "addWithProductId", "addAddressWithProductId", "setProductId", "updateStateC", "updateStateE"),
        BTSDK_DEVICE_INFO to setOf("getDeviceAddress"),
        BTSDK_NOISE_INFO to setOf("index", "set"),
        DTO_EARPHONE to setOf("getMacAddress"),
        PROVIDER_ALIVE to setOf("target"),
        PROVIDER_BATTERY to setOf("target"),
        PROVIDER_MY_DEVICE to setOf("target"),
        DTO_WHITELIST_CONFIG to setOf("function", "parse"),
        DTO_WHITELIST_CONTENT to setOf("getWhiteList"),
        WHITELIST_REPO_MAPPER to setOf("liveData", "map", "apply"),
        WHITELIST_REPO_IMPL to setOf("byMac", "byIdName"),
        WHITELIST_UTILS to setOf("byProduct", "byDevice"),
        CARD_SENDER to setOf("push"),
        CARD_VO to setOf("enabled", "transparent", "close", "anc"),
        CARD_MENU_BUILDER to setOf("build", "restore"),
        CARD_MENU_SDK_MANAGER to setOf("find", "add", "update"),
        CARD_WIDGET_PROVIDER to setOf("target", "observe", "create"),
        ANC_REFRESH_ITEM to setOf("changed", "vo"),
        ANC_REFRESH_ONE_SPACE to setOf("refresh", "vo", "mode", "menu"),
        ANC_REFRESH_VO to setOf("support", "index"),
        EARPHONE_REPOSITORY to setOf("current", "instance", "raw", "derived", "stream", "active"),
        DETAIL_IMAGE_PLACEHOLDER to setOf("target", "image", "loading", "vm"),
        ONESPACE_IMAGE_PLACEHOLDER to setOf("target", "image", "vm", "getVm"),
        DETAIL_HEADER_BIND to setOf("target"),
        DEVICE_RES_UTILS to setOf("box_image_str_outer", "box_image_str_inner", "box_image_future"),
        DTO_DETAIL_SOURCE to setOf("setProductId", "setColorId", "setPicFilePath", "getPicFilePath", "getWebpFilePath", "getModelFilePath"),
        DETAIL_REPOSITORY to setOf("cached", "defaultSource", "modelSource"),
        DOWNLOAD_REPOSITORY to setOf("controlSource"),
        SETTINGS_PODS_DATA_MANAGER to setOf("factory", "check", "rows"),
        SETTINGS_DEVICE_DETAIL to setOf("target"),
    )

    private val byId: Map<String, MelodyAnchorSpec> = all.associateBy { it.id }

    fun spec(id: String): MelodyAnchorSpec? = byId[id]

    /** Every anchor of one host package, in catalog order. */
    fun forHost(host: MelodyAnchorHost): List<MelodyAnchorSpec> = all.filter { it.host == host }

    /**
     * Human label for an anchor id, used by the update prompt so a miss reads as a feature
     * ("设备卡片菜单") instead of a symbol. Falls back to the id.
     */
    fun labelOf(id: String): String = LABELS[id] ?: id

    private val LABELS: Map<String, String> = mapOf(
        DISCOVERY_ROUTER to "连接弹窗路由",
        DISCOVERY_ACTION_MANAGER to "连接弹窗显示状态",
        DISCOVERY_VIEW_MODEL to "连接弹窗资源与电量",
        DISCOVERY_CONNECTED_STATE to "连接弹窗主图",
        TRANSPORT_CLIENT to "传输抑制·客户端绑定",
        TRANSPORT_WRITE to "传输抑制·写入拦截",
        REDIRECT_V0 to "官方 ANC 写入收口",
        REDIRECT_V0_RESULT to "ANC 写入返回值",
        REDIRECT_SETGATE to "setgate 广播接管",
        REDIRECT_PROVIDER to "设备中心 SDK 接管",
        PANEL_GROUP_OBSERVER to "详情页分组模型",
        PANEL_DEVICE_CONTROL_WIDGET to "ANC 模式文案",
        PANEL_PREFERENCE_CATEGORY to "面板分组行容器",
        PANEL_COUI_MENU_PREFERENCE to "面板选项行",
        BTSDK_DEVICE_INFO_MANAGER to "设备注册表",
        BTSDK_DEVICE_INFO to "设备信息对象",
        BTSDK_NOISE_INFO to "设备卡片降噪状态",
        DTO_EARPHONE to "详情页头部投影",
        PROVIDER_ALIVE to "白名单查询通道",
        PROVIDER_MY_DEVICE to "设备中心卡片通道",
        PROVIDER_BATTERY to "电量查询通道",
        DTO_WHITELIST_CONFIG to "白名单配置对象",
        DTO_WHITELIST_CONTENT to "白名单内容对象",
        WHITELIST_REPO_MAPPER to "详情页能力表数据源",
        WHITELIST_REPO_IMPL to "白名单仓库注入",
        WHITELIST_UTILS to "白名单集合查找兜底",
        CARD_SENDER to "桌面卡片数据推送",
        CARD_VO to "桌面卡片数据对象",
        CARD_MENU_BUILDER to "设备卡片菜单构建",
        CARD_MENU_SDK_MANAGER to "设备卡片 SDK",
        CARD_WIDGET_PROVIDER to "桌面卡片入口",
        ANC_REFRESH_ITEM to "ANC 状态重刷·详情页",
        ANC_REFRESH_ONE_SPACE to "ANC 状态重刷·OneSpace",
        ANC_REFRESH_VO to "ANC 状态重刷·VO",
        EARPHONE_REPOSITORY to "耳机仓库基类",
        DETAIL_IMAGE_PLACEHOLDER to "详情页占位图",
        ONESPACE_IMAGE_PLACEHOLDER to "OneSpace 占位图",
        DETAIL_HEADER_BIND to "详情页头图绑定",
        DEVICE_RES_UTILS to "设备卡片图标资源",
        DTO_DETAIL_SOURCE to "详情页头图数据对象",
        DETAIL_REPOSITORY to "详情页头图资源仓库",
        DOWNLOAD_REPOSITORY to "控件资源下载仓库",
        SETTINGS_PODS_DATA_MANAGER to "蓝牙设置页“耳机功能”入口",
        SETTINGS_DEVICE_DETAIL to "蓝牙设备详情页动态入口",
    )

    /** The nearest host frame helper used by the redirect logs; kept here so ids and prefixes stay together. */
    const val HOST_PACKAGE_PREFIX: String = "com.oplus."
}
