package com.onus.demotest.feature.accountsync

import android.accounts.Account
import android.accounts.AccountManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.concurrent.thread

/** 接收系统账号删除（含重命名）广播，清理已不存在账号的本机数据。 */
class AccountRemovedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AccountManager.ACTION_ACCOUNT_REMOVED) return
        val name = intent.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        val type = intent.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
        Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED received: name=$name type=$type")
        if (type != AccountSyncConfig.type(context) || name.isNullOrBlank()) {
            Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED ignored: unrelated type or missing name")
            return
        }

        val app = context.applicationContext
        val pendingResult = goAsync()
        thread(name = "account-removal-cleanup") {
            try {
                val account = Account(name, type)
                synchronized(AccountSyncConfig.lock(account)) {
                    // 广播可能延迟到达，避免误删同名重新添加账号的数据。
                    if (AccountSyncConfig.exists(app, account)) {
                        Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED skipped: account exists name=$name")
                    } else {
                        Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED cleanup started: name=$name")
                        checkNotNull(app.contentResolver.call(
                            AccountSyncProvider.root(app), "clear_account", name, null
                        )) { "AccountSyncProvider returned no result" }
                        Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED cleanup completed: name=$name")
                    }
                }
            } catch (e: Exception) {
                Log.d("onuszhao", "ACTION_ACCOUNT_REMOVED cleanup failed: name=$name", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
