// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.ui

/**
 * testTag registry — verbatim from UI-SPEC elements[].testTag
 * (android-app-builder rule 4 / html-to-compose.md §3). Grid tile tags are
 * composed per file id (`tile_f1`, …) when the catalog layer lands (Stage 2).
 */
object TestTags {
    // ---- 底部双 Tab（__tabs__ 常驻） ----
    const val TABBAR = "com.xsh.lunaalbum:id/tabbar"
    const val BTN_TAB_ALBUM = "com.xsh.lunaalbum:id/btn_tab_album"
    const val BTN_TAB_SETTINGS = "com.xsh.lunaalbum:id/btn_tab_settings"

    // ---- P1 相册 Tab：连接卡片（disconnected/connecting） ----
    const val PAGE_P1 = "com.xsh.lunaalbum:id/page_P1"
    const val CONN_TITLE = "com.xsh.lunaalbum:id/conn_title"
    const val DEVICE_CARD = "com.xsh.lunaalbum:id/device_card"
    const val DEVICE_NAME = "com.xsh.lunaalbum:id/device_name"
    const val DEVICE_SUB = "com.xsh.lunaalbum:id/device_sub"
    const val STEPS_CARD = "com.xsh.lunaalbum:id/steps_card"
    const val STEP_1 = "com.xsh.lunaalbum:id/step_1"
    const val STEP_2 = "com.xsh.lunaalbum:id/step_2"
    const val STEP_3 = "com.xsh.lunaalbum:id/step_3"
    const val STEP_4 = "com.xsh.lunaalbum:id/step_4"
    const val STEP_5 = "com.xsh.lunaalbum:id/step_5"
    const val BTN_CONNECT = "com.xsh.lunaalbum:id/btn_connect"
    const val CONN_ERROR = "com.xsh.lunaalbum:id/conn_error"
    const val CONN_HINT = "com.xsh.lunaalbum:id/conn_hint"
    const val VPN_DIALOG = "com.xsh.lunaalbum:id/vpn_dialog"
    const val BTN_VPN_SETTINGS = "com.xsh.lunaalbum:id/btn_vpn_settings"
    const val BTN_VPN_OK = "com.xsh.lunaalbum:id/btn_vpn_ok"

    // ---- P1 相册 Tab：媒体库（connected/offline） ----
    const val LINK_DOT = "com.xsh.lunaalbum:id/link_dot"
    const val LINK_DOT_BAD = "com.xsh.lunaalbum:id/link_dot_bad"
    const val LINK_TEXT = "com.xsh.lunaalbum:id/link_text"
    const val BTN_RECONNECT = "com.xsh.lunaalbum:id/btn_reconnect"
    const val FILE_COUNT = "com.xsh.lunaalbum:id/file_count"
    const val BTN_SELECT = "com.xsh.lunaalbum:id/btn_select"
    const val BTN_STORAGE = "com.xsh.lunaalbum:id/btn_storage"
    const val BTN_STRATEGY = "com.xsh.lunaalbum:id/btn_strategy"
    const val LIST_LOADING = "com.xsh.lunaalbum:id/list_loading"
    const val LIST_EMPTY = "com.xsh.lunaalbum:id/list_empty"

    // ---- P1 媒体网格与单行传输条（R1.3/R1.4） ----
    const val MEDIA_GRID = "com.xsh.lunaalbum:id/media_grid"
    const val TRANSFER_PANEL = "com.xsh.lunaalbum:id/transfer_panel"
    const val TP_COUNT = "com.xsh.lunaalbum:id/tp_count"
    const val TP_NAME = "com.xsh.lunaalbum:id/tp_name"
    const val TP_STATUS = "com.xsh.lunaalbum:id/tp_status"
    const val TP_BAR = "com.xsh.lunaalbum:id/tp_bar"
    const val SEL_BAR = "com.xsh.lunaalbum:id/sel_bar"
    const val SEL_TEXT = "com.xsh.lunaalbum:id/sel_text"
    const val BTN_SELECT_ALL = "com.xsh.lunaalbum:id/btn_select_all"
    const val BTN_DELETE = "com.xsh.lunaalbum:id/btn_delete"
    const val BTN_DOWNLOAD = "com.xsh.lunaalbum:id/btn_download"

    fun tile(id: String) = "com.xsh.lunaalbum:id/tile_$id"
    fun tileDuration(id: String) = "com.xsh.lunaalbum:id/tile_duration_$id"
    fun tileDl(id: String) = "com.xsh.lunaalbum:id/tile_dl_$id"
    fun tileCheck(id: String) = "com.xsh.lunaalbum:id/tile_check_$id"
    fun tileCaption(id: String) = "com.xsh.lunaalbum:id/tile_caption_$id"

    // ---- P2 设置 Tab ----
    const val PAGE_P2 = "com.xsh.lunaalbum:id/page_P2"
    const val SETTINGS_TITLE = "com.xsh.lunaalbum:id/settings_title"
    const val CARD_PATH = "com.xsh.lunaalbum:id/card_path"
    const val LABEL_PATH = "com.xsh.lunaalbum:id/label_path"
    const val PATH_DCIM = "com.xsh.lunaalbum:id/path_dcim"
    const val PATH_MOVIES = "com.xsh.lunaalbum:id/path_movies"
    const val PATH_DOWNLOAD = "com.xsh.lunaalbum:id/path_download"
    const val CARD_STRATEGY = "com.xsh.lunaalbum:id/card_strategy"
    const val LABEL_STRATEGY = "com.xsh.lunaalbum:id/label_strategy"
    const val OPT_PROXY = "com.xsh.lunaalbum:id/opt_proxy"
    const val OPT_RAW = "com.xsh.lunaalbum:id/opt_raw"
    const val CARD_ABOUT = "com.xsh.lunaalbum:id/card_about"
    const val LABEL_ABOUT = "com.xsh.lunaalbum:id/label_about"
    const val ABOUT_VERSION = "com.xsh.lunaalbum:id/about_version"
    const val ABOUT_CONN = "com.xsh.lunaalbum:id/about_conn"

    // ---- P3 全屏素材预览页（R1.4） ----
    const val PAGE_P3 = "com.xsh.lunaalbum:id/page_P3"
    const val BTN_PREVIEW_BACK = "com.xsh.lunaalbum:id/btn_preview_back"
    const val PREVIEW_TITLE = "com.xsh.lunaalbum:id/preview_title"
    const val PREVIEW_SUB = "com.xsh.lunaalbum:id/preview_sub"
    const val PREVIEW_INDEX = "com.xsh.lunaalbum:id/preview_index"
    const val PREVIEW_STAGE = "com.xsh.lunaalbum:id/preview_stage"
    const val PREVIEW_MEDIA = "com.xsh.lunaalbum:id/preview_media"
    const val PREVIEW_STREAM_TAG = "com.xsh.lunaalbum:id/preview_stream_tag"
    const val BTN_PREVIEW_PREV = "com.xsh.lunaalbum:id/btn_preview_prev"
    const val BTN_PREVIEW_NEXT = "com.xsh.lunaalbum:id/btn_preview_next"
    const val PREVIEW_CONTROLS = "com.xsh.lunaalbum:id/preview_controls"
    const val BTN_PLAY_TOGGLE = "com.xsh.lunaalbum:id/btn_play_toggle"
    const val PREVIEW_CUR_TIME = "com.xsh.lunaalbum:id/preview_cur_time"
    const val PREVIEW_SEEK = "com.xsh.lunaalbum:id/preview_seek"
    const val PREVIEW_DUR_TIME = "com.xsh.lunaalbum:id/preview_dur_time"
    const val PREVIEW_ACTIONS = "com.xsh.lunaalbum:id/preview_actions"
    const val BTN_PREVIEW_DELETE = "com.xsh.lunaalbum:id/btn_preview_delete"
    const val BTN_PREVIEW_DOWNLOAD = "com.xsh.lunaalbum:id/btn_preview_download"
}
