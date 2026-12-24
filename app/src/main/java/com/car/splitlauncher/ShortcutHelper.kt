package com.car.splitlauncher

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.util.Log
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * v1.4.5 — 홈 화면(바탕화면) 바로가기 도우미.
 *
 * - `ShortcutManager.requestPinShortcut()` 으로 프리셋 하나를 홈 화면에 고정한다.
 * - 바로가기를 누르면 `QuickSplitActivity` 가 `com.car.splitlauncher.RUN_PROFILE` + `preset_id`
 *   (또는 `carsplit://preset/<id>` data URI) 를 받아 메인 화면 없이 바로 2분할을 실행한다.
 * - 프리셋 삭제 시 BYD 런처 대응으로 `android.intent.action.CANCEL_PIN_SHORTCUT` 브로드캐스트를
 *   `com.android.launcher3/com.android.launcher3.ShortcutReceiver` 에 `package_name=<presetId>` 로 보낸다.
 *
 * intent/extras 빌더는 Android API 없이도 JVM 단위 테스트가 가능하도록 순수 데이터로 분리했다.
 */
object ShortcutHelper {

    private const val TAG = "ShortcutHelper"

    const val ACTION_RUN_PROFILE = "com.car.splitlauncher.RUN_PROFILE"
    const val EXTRA_PRESET_ID = "preset_id"

    const val ACTION_CANCEL_PIN_SHORTCUT = "android.intent.action.CANCEL_PIN_SHORTCUT"
    const val EXTRA_PACKAGE_NAME = "package_name"
    const val BYD_LAUNCHER_PACKAGE = "com.android.launcher3"
    const val BYD_SHORTCUT_RECEIVER = "com.android.launcher3.ShortcutReceiver"

    /** 바로가기 data URI 접두사: carsplit://preset/<presetId> */
    const val DATA_PREFIX = "carsplit://preset/"

    private const val ACTION_SHORTCUT_PINNED = "com.car.splitlauncher.SHORTCUT_PINNED"
    private const val SHORT_LABEL_MAX = 18

    enum class PinResult { Requested, AlreadyPinned, Unsupported, Failed }

    /** 바로가기 하나에 대한 순수 요청 정보 (단위 테스트 대상) */
    data class ShortcutRequest(
        val shortcutId: String,
        val label: String,
        val action: String,
        val extraKey: String,
        val presetId: String,
        val dataUri: String
    )

    /** BYD 런처 바로가기 제거 브로드캐스트 요청 (단위 테스트 대상) */
    data class CancelRequest(
        val action: String,
        val receiverPackage: String,
        val receiverClass: String,
        val extras: Map<String, String>
    ) {
        val component: String get() = "$receiverPackage/$receiverClass"
    }

    /** 카드/바로가기에 표시할 이름: 프리셋 이름이 비어 있으면 "앱1 + 앱2" */
    fun shortcutLabel(preset: Preset, leftLabel: String, rightLabel: String): String {
        val name = preset.name.trim()
        if (name.isNotEmpty()) return name
        val left = leftLabel.trim()
        val right = rightLabel.trim()
        val combined = listOf(left, right).filter { it.isNotEmpty() }.joinToString(" + ")
        return combined.ifEmpty { "CarSplit" }
    }

    fun dataUri(presetId: String): String = DATA_PREFIX + encode(presetId)

    fun requestFor(preset: Preset, label: String): ShortcutRequest = ShortcutRequest(
        shortcutId = preset.id,
        label = label.trim().ifEmpty { preset.id },
        action = ACTION_RUN_PROFILE,
        extraKey = EXTRA_PRESET_ID,
        presetId = preset.id,
        dataUri = dataUri(preset.id)
    )

    fun cancelRequestFor(presetId: String): CancelRequest = CancelRequest(
        action = ACTION_CANCEL_PIN_SHORTCUT,
        receiverPackage = BYD_LAUNCHER_PACKAGE,
        receiverClass = BYD_SHORTCUT_RECEIVER,
        extras = mapOf(EXTRA_PACKAGE_NAME to presetId)
    )

    /**
     * QuickSplitActivity 로 들어온 인텐트에서 프리셋 id 를 읽는다.
     * 1) extra `preset_id` 가 있으면 우선
     * 2) 없으면 data URI `carsplit://preset/<id>` 에서 읽는다
     * 둘 다 없거나 비어 있으면 null.
     */
    fun parsePresetId(extra: String?, data: String?): String? {
        val e = extra?.trim()
        if (!e.isNullOrEmpty()) return e
        val d = data?.trim()
        if (d.isNullOrEmpty() || !d.startsWith(DATA_PREFIX)) return null
        val raw = d.removePrefix(DATA_PREFIX).substringBefore('?').substringBefore('#')
        if (raw.isEmpty()) return null
        return try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Throwable) {
            raw
        }
    }

    fun isPinned(shortcutId: String, pinnedIds: List<String>): Boolean = pinnedIds.contains(shortcutId)

    private fun encode(value: String): String = try {
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    } catch (_: Throwable) {
        value
    }

    /** QuickSplitActivity 를 여는 바로가기 인텐트 */
    fun shortcutIntent(context: Context, request: ShortcutRequest): Intent =
        Intent(context, QuickSplitActivity::class.java)
            .setAction(request.action)
            .putExtra(request.extraKey, request.presetId)
            .setData(Uri.parse(request.dataUri))

    /**
     * 홈 화면에 프리셋 바로가기 고정 요청.
     * 아이콘은 왼쪽+오른쪽 앱 아이콘을 나란히 합성한 다크 라운드 비트맵(없으면 CarSplit 아이콘).
     */
    fun requestPinShortcut(context: Context, preset: Preset, label: String): PinResult {
        val request = requestFor(preset, label)
        return try {
            val sm = context.getSystemService(Context.SHORTCUT_SERVICE) as? ShortcutManager
                ?: return PinResult.Unsupported
            if (!sm.isRequestPinShortcutSupported) return PinResult.Unsupported
            val pinnedIds = try {
                sm.pinnedShortcuts.map { it.id }
            } catch (_: Throwable) {
                emptyList()
            }
            if (isPinned(request.shortcutId, pinnedIds)) return PinResult.AlreadyPinned
            val icon = ShortcutIconFactory.create(context, preset)
            val shortcut = ShortcutInfo.Builder(context, request.shortcutId)
                .setShortLabel(request.label.take(SHORT_LABEL_MAX))
                .setLongLabel(request.label)
                .setIcon(Icon.createWithBitmap(icon))
                .setIntent(shortcutIntent(context, request))
                .build()
            val callback = PendingIntent.getBroadcast(
                context,
                0,
                Intent(ACTION_SHORTCUT_PINNED),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (sm.requestPinShortcut(shortcut, callback.intentSender)) PinResult.Requested else PinResult.Failed
        } catch (e: Throwable) {
            Log.w(TAG, "홈 화면 바로가기를 추가하지 못했습니다", e)
            PinResult.Failed
        }
    }

    /**
     * 프리셋 삭제 시 BYD 런처가 고정해 둔 바로가기를 정리하도록 CANCEL_PIN_SHORTCUT 브로드캐스트를 보낸다.
     * (지원하지 않는 런처/버전에서는 아무 일도 일어나지 않는다 — try/catch)
     */
    fun cancelPinnedShortcutBroadcast(context: Context, presetId: String) {
        if (presetId.isBlank()) return
        val request = cancelRequestFor(presetId)
        try {
            val intent = Intent(request.action)
                .setComponent(ComponentName(request.receiverPackage, request.receiverClass))
            request.extras.forEach { (key, value) -> intent.putExtra(key, value) }
            context.sendBroadcast(intent)
        } catch (e: Throwable) {
            Log.w(TAG, "바로가기 제거 브로드캐스트를 보내지 못했습니다", e)
        }
    }
}
