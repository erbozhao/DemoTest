package com.onus.demotest.feature.accountsync

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.onus.demotest.R

/** 将账号认证能力接到系统；演示登录在本机签发模拟令牌，不访问服务端。 */
class AccountAuthenticatorService : Service() {
    private lateinit var authenticator: DemoAuthenticator
    override fun onCreate() { super.onCreate(); authenticator = DemoAuthenticator(this) }
    override fun onBind(intent: Intent?) = authenticator.iBinder
}

private class DemoAuthenticator(private val context: Context) : AbstractAccountAuthenticator(context) {
    private fun login(response: AccountAuthenticatorResponse, account: Account? = null) = Bundle().apply {
        putParcelable(AccountManager.KEY_INTENT, Intent(context, AccountLoginActivity::class.java).apply {
            putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response)
            putExtra("account_name", account?.name)
        })
    }
    private fun unsupported() = Bundle().apply {
        putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
        putString(AccountManager.KEY_ERROR_MESSAGE, context.getString(R.string.account_sync_unsupported))
    }
    override fun addAccount(response: AccountAuthenticatorResponse, accountType: String,
        authTokenType: String?, requiredFeatures: Array<out String>?, options: Bundle?) =
        if (authTokenType == null || authTokenType == AccountSyncConfig.TOKEN_TYPE) login(response) else unsupported()
    override fun getAuthToken(response: AccountAuthenticatorResponse, account: Account,
        authTokenType: String, options: Bundle?): Bundle {
        if (authTokenType != AccountSyncConfig.TOKEN_TYPE) return unsupported()
        val token = AccountManager.get(context).peekAuthToken(account, authTokenType)
        if (token.isNullOrBlank()) return login(response, account)
        return Bundle().apply {
            putString(AccountManager.KEY_ACCOUNT_NAME, account.name)
            putString(AccountManager.KEY_ACCOUNT_TYPE, account.type)
            putString(AccountManager.KEY_AUTHTOKEN, token)
        }
    }
    override fun updateCredentials(response: AccountAuthenticatorResponse, account: Account,
        authTokenType: String?, options: Bundle?) = login(response, account)
    override fun confirmCredentials(response: AccountAuthenticatorResponse, account: Account, options: Bundle?) = login(response, account)
    override fun getAuthTokenLabel(authTokenType: String) = context.getString(R.string.account_sync_title)
    override fun editProperties(response: AccountAuthenticatorResponse, accountType: String) = unsupported()
    override fun hasFeatures(response: AccountAuthenticatorResponse, account: Account, features: Array<out String>) =
        Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, features.isEmpty()) }
}
