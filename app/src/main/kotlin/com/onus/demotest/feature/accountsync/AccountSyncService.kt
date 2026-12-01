package com.onus.demotest.feature.accountsync

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.util.Log
import com.onus.demotest.R
import org.json.JSONArray
import org.json.JSONObject

class AccountSyncService : Service() {
    private lateinit var adapter: NotesSyncAdapter
    override fun onCreate() { super.onCreate(); adapter = NotesSyncAdapter(applicationContext) }
    override fun onBind(intent: Intent?) = adapter.syncAdapterBinder
}

/** 框架提供后台线程；本次请求全部处理完成后才返回，不启动脱离生命周期的子线程。 */
internal class NotesSyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context, false) {
    override fun onPerformSync(account: Account, extras: Bundle, authority: String,
                               provider: ContentProviderClient, syncResult: SyncResult) {
        synchronized(AccountSyncConfig.lock(account)) {
            if (Thread.currentThread().isInterrupted || !AccountSyncConfig.exists(context, account)) return
            if (extras.getBoolean(ContentResolver.SYNC_EXTRAS_INITIALIZE)) {
                if (ContentResolver.getIsSyncable(account, authority) < 0) ContentResolver.setIsSyncable(account, authority, 0)
                return
            }
            fun status(message: String) {
                if (AccountSyncConfig.exists(context, account)) provider.call("record_status", account.name,
                    Bundle().apply { putString("message", message) })
            }
            try {
                status(context.getString(R.string.account_sync_working))
                val manager = AccountManager.get(context)
                val result = manager.getAuthToken(account, AccountSyncConfig.TOKEN_TYPE, null, false, null, null).result
                val token = result.getString(AccountManager.KEY_AUTHTOKEN)
                if (token.isNullOrEmpty()) {
                    syncResult.stats.numAuthExceptions++
                    status(context.getString(R.string.account_sync_login_required)); return
                }
                val uploads = JSONArray()
                provider.query(AccountSyncProvider.uri(context, account.name).buildUpon().appendQueryParameter("dirty", "1").build(),
                    null, null, null, null)?.use { rows ->
                    while (rows.moveToNext()) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        fun text(key: String) = rows.getString(rows.getColumnIndexOrThrow(key))
                        fun number(key: String) = rows.getLong(rows.getColumnIndexOrThrow(key))
                        // 未选择解决方式的冲突不会反复上传；仍会下载新的云端快照。
                        if (number("remote_revision") == 0L) uploads.put(JSONObject()
                            .put("id", text("_id")).put("title", text("title")).put("body", text("body"))
                            .put("base_revision", number("revision")).put("client_version", number("local_version")))
                    }
                }
                val payload = try {
                    SimulatedNotesCloud(context).use { it.sync(token, uploads) }
                } catch (e: DemoSessionExpired) {
                    manager.invalidateAuthToken(account.type, token)
                    throw e
                }
                if (Thread.currentThread().isInterrupted || !AccountSyncConfig.exists(context, account)) throw InterruptedException()
                provider.call("apply_sync", account.name, Bundle().apply { putString("payload", payload.toString()) })
                val accepted = payload.getJSONArray("acknowledged").length()
                val downloaded = payload.getJSONArray("notes").length()
                var conflicts = 0
                var pending = 0
                provider.query(AccountSyncProvider.uri(context, account.name), arrayOf("dirty", "remote_revision"), null, null, null)?.use {
                    while (it.moveToNext()) {
                        if (it.getInt(0) != 0) pending++
                        if (it.getLong(1) > 0) conflicts++
                    }
                }
                syncResult.stats.numUpdates += accepted.toLong()
                status(context.getString(R.string.account_sync_result, accepted, downloaded, pending, conflicts))
            } catch (e: Exception) {
                if (Thread.currentThread().isInterrupted || e is InterruptedException) {
                    status(context.getString(R.string.account_sync_cancelled))
                } else {
                    when {
                        e is DemoSessionExpired -> syncResult.stats.numAuthExceptions++
                        else -> syncResult.databaseError = true
                    }
                    Log.w(AccountSyncConfig.TAG, "笔记同步失败", e)
                    status(if (e is DemoSessionExpired) context.getString(R.string.account_sync_login_required)
                        else context.getString(R.string.account_sync_failed, e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }
}
