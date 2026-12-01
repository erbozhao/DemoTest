package com.onus.demotest.feature.accountsync

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.os.Bundle
import com.onus.demotest.R
import java.util.concurrent.ConcurrentHashMap

/** 管理账号身份、令牌与同步生命周期；笔记读写由 Provider 负责。 */
object AccountSyncConfig {
    const val TAG = "AccountNotesDemo"
    const val TOKEN_TYPE = "notes"
    const val USERNAME = "notes_username"
    const val PERIOD_SECONDS = 3600L
    private val locks = ConcurrentHashMap<String, Any>()

    fun authority(context: Context) = context.getString(R.string.account_sync_authority)
    fun type(context: Context) = context.getString(R.string.account_sync_type)
    fun accounts(context: Context): List<Account> = AccountManager.get(context).getAccountsByType(type(context)).toList()
    fun selected(context: Context): Account? {
        val name = context.getSharedPreferences("account_notes", Context.MODE_PRIVATE).getString("selected", null)
        return accounts(context).let { list -> list.firstOrNull { it.name == name } ?: list.firstOrNull() }
    }
    fun select(context: Context, account: Account) {
        require(accounts(context).contains(account))
        context.getSharedPreferences("account_notes", Context.MODE_PRIVATE).edit().putString("selected", account.name).apply()
    }
    fun exists(context: Context, account: Account) = accounts(context).contains(account)
    internal fun lock(account: Account) = locks.getOrPut(account.name) { Any() }

    /** 由系统转交认证器，再打开登录页面；不再创建没有凭据的占位账号。 */
    fun add(activity: Activity, done: (Exception?) -> Unit) {
        AccountManager.get(activity).addAccount(type(activity), TOKEN_TYPE, null, null, activity, { future ->
            try { future.result; done(null) } catch (e: Exception) { done(e) }
        }, null)
    }

    fun loginAgain(activity: Activity, account: Account, done: (Exception?) -> Unit) {
        AccountManager.get(activity).updateCredentials(account, TOKEN_TYPE, null, activity, { future ->
            try { future.result; done(null) } catch (e: Exception) { done(e) }
        }, null)
    }

    internal fun storeLogin(context: Context, username: String, token: String): Account {
        val manager = AccountManager.get(context)
        val account = Account(username, type(context))
        synchronized(lock(account)) {
            if (!exists(context, account)) {
                check(manager.addAccountExplicitly(account, null, null)) { "添加系统账号失败" }
                stop(context, account)
            }
            manager.setUserData(account, USERNAME, username)
            manager.setAuthToken(account, TOKEN_TYPE, token)
            select(context, account)
        }
        return account
    }

    fun enable(context: Context, account: Account) = synchronized(lock(account)) {
        check(exists(context, account)) { context.getString(R.string.account_sync_create_first) }
        check(!AccountManager.get(context).getUserData(account, USERNAME).isNullOrBlank()) { "请先通过模拟登录添加账号" }
        ContentResolver.setIsSyncable(account, authority(context), 1)
        ContentResolver.setSyncAutomatically(account, authority(context), true)
        ContentResolver.addPeriodicSync(account, authority(context), Bundle.EMPTY, PERIOD_SECONDS)
    }

    fun request(context: Context, account: Account) = synchronized(lock(account)) {
        check(exists(context, account)) { context.getString(R.string.account_sync_create_first) }
        ContentResolver.setIsSyncable(account, authority(context), 1)
        ContentResolver.requestSync(account, authority(context), Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        })
    }

    fun stop(context: Context, account: Account) {
        if (!exists(context, account)) return
        ContentResolver.removePeriodicSync(account, authority(context), Bundle.EMPTY)
        ContentResolver.setSyncAutomatically(account, authority(context), false)
        ContentResolver.setIsSyncable(account, authority(context), 0)
        ContentResolver.cancelSync(account, authority(context))
    }

    /** 删除系统账号和本机数据；保留独立模拟云端中的笔记。 */
    fun remove(context: Context, account: Account) {
        stop(context, account)
        synchronized(lock(account)) {
            val manager = AccountManager.get(context)
            if (exists(context, account)) {
                manager.peekAuthToken(account, TOKEN_TYPE)?.let { token ->
                    SimulatedNotesCloud(context).use { it.logout(token) }
                }
                check(manager.removeAccountExplicitly(account)) { context.getString(R.string.account_sync_remove_failed) }
            }
            context.contentResolver.call(AccountSyncProvider.root(context), "clear_account", account.name, null)
        }
    }
}
