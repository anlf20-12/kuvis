package com.t.kuvis

import android.content.Context
import android.net.Uri
import android.os.Bundle

/**
 * 알림 읽기·답장은 별도 앱 '쿠비스 알림 도우미'(com.t.kuvis.notify)가 맡는다.
 * (알림 권한이 있는 앱은 Play 프로텍트가 휴대폰에서 바로 설치를 막기 때문에 본체에서 분리)
 */
object NotifyHelper {
    const val PKG = "com.t.kuvis.notify"
    private val URI: Uri = Uri.parse("content://com.t.kuvis.notify")

    fun installed(ctx: Context): Boolean = try { ctx.packageManager.getPackageInfo(PKG, 0); true } catch (_: Exception) { false }

    /** 켜져 있으면 true, 꺼져 있으면 false, 설치 안 됐으면 null */
    fun enabled(ctx: Context): Boolean? {
        if (!installed(ctx)) return null
        return try { ctx.contentResolver.call(URI, "status", null, null)?.getBoolean("enabled") ?: false } catch (_: Exception) { false }
    }

    private fun call(ctx: Context, method: String, arg: String?, extras: Bundle?): String {
        if (!installed(ctx)) throw IllegalStateException("알림 도우미 앱이 설치되어 있지 않음. 컴퓨터로 한 번 설치해야 한다고 짧게 안내 (쿠비스 설정 > 알림 읽기·답장에 방법이 있음)")
        val b = ctx.contentResolver.call(URI, method, arg, extras) ?: throw IllegalStateException("알림 도우미가 응답하지 않음")
        b.getString("error")?.let { throw IllegalStateException(it) }
        return b.getString("text") ?: ""
    }

    fun read(ctx: Context, app: String) = call(ctx, "list", app, null)

    fun reply(ctx: Context, index: Int, message: String) =
        call(ctx, "reply", null, Bundle().apply { putInt("index", index); putString("message", message) })

    /** 도우미 버전 (설치 안 됨/응답 없음이면 0) */
    fun version(ctx: Context): Int {
        if (!installed(ctx)) return 0
        return try { ctx.contentResolver.call(URI, "status", null, null)?.getInt("version") ?: 0 } catch (_: Exception) { 0 }
    }

    /** 돈 메모 목록(JSON 배열 글자, 최신순) */
    fun moneyList(ctx: Context): String = call(ctx, "money_list", null, null)

    fun moneyMemo(ctx: Context, id: String, memo: String): Boolean = try {
        ctx.contentResolver.call(URI, "money_memo", null, Bundle().apply { putString("id", id); putString("memo", memo) })?.getBoolean("ok") ?: false
    } catch (_: Exception) { false }

    fun moneyDelete(ctx: Context, id: String): Boolean = try {
        ctx.contentResolver.call(URI, "money_delete", null, Bundle().apply { putString("id", id) })?.getBoolean("ok") ?: false
    } catch (_: Exception) { false }

    fun moneyPatch(ctx: Context, id: String, json: String): Boolean = try {
        ctx.contentResolver.call(URI, "money_patch", null, Bundle().apply { putString("id", id); putString("json", json) })?.getBoolean("ok") ?: false
    } catch (_: Exception) { false }

    /** 빠른 메모 목록(JSON 배열). json을 주면 저장하고 저장된 것을 돌려줌 */
    fun moneyQuick(ctx: Context, json: String? = null): String = try {
        ctx.contentResolver.call(URI, "money_quick", null, Bundle().apply { if (json != null) putString("json", json) })?.getString("text") ?: "[]"
    } catch (_: Exception) { "[]" }

    /** 빠른 메모 — 수입용 (도우미 5 이상). json을 주면 저장 */
    fun moneyQuickIn(ctx: Context, json: String? = null): String = try {
        ctx.contentResolver.call(URI, "money_quick_in", null, Bundle().apply { if (json != null) putString("json", json) })?.getString("text") ?: "[]"
    } catch (_: Exception) { "[]" }

    /** 고정 메모 규칙(JSON 객체 "사용처|in/out" → 메모) */
    fun moneyRules(ctx: Context, json: String? = null): String = try {
        ctx.contentResolver.call(URI, "money_rules", null, Bundle().apply { if (json != null) putString("json", json) })?.getString("text") ?: "{}"
    } catch (_: Exception) { "{}" }

    /** 등록한 통장 목록(JSON 배열). json을 주면 도우미에 저장 */
    fun moneyAccounts(ctx: Context, json: String? = null): String = try {
        ctx.contentResolver.call(URI, "money_accounts", null, Bundle().apply { if (json != null) putString("json", json) })?.getString("text") ?: "[]"
    } catch (_: Exception) { "[]" }
}
