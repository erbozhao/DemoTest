package com.onus.demotest.feature.accountsync

import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.os.Bundle
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.onus.demotest.R
import java.util.concurrent.Executors

/** 使用系统认证响应返回结果；账号和密码仅检查非空，不保存或核对真实密码。 */
class AccountLoginActivity : AppCompatActivity() {
    private var response: AccountAuthenticatorResponse? = null
    private var authResult: Bundle? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var original: Account? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // 沿用项目现有主题，旧系统由控件自身设置保证白底上的文字可读。
        setTheme(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.style.ActivityMain_Light else R.style.ActivityMain)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        supportActionBar?.hide()
        response = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(
            AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, AccountAuthenticatorResponse::class.java)
        else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE)
        }
        response?.onRequestContinued()
        val manager = AccountManager.get(this)
        original = AccountSyncConfig.accounts(this).firstOrNull { it.name == intent.getStringExtra("account_name") }
        val padding = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundResource(R.color.white)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundResource(R.color.white)
            isFillViewport = true
            addView(container)
        }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        ViewCompat.requestApplyInsets(scroll)
        container.addView(TextView(this).apply { setText(R.string.account_sync_login_description); setTextColor(getColor(R.color.black)); textSize = 15f })
        fun input(hint: Int, value: String = "", password: Boolean = false): EditText {
            container.addView(TextView(this).apply {
                setText(hint)
                setTextColor(getColor(R.color.black))
                setPadding(0, padding, 0, 0)
                textSize = 14f
            })
            return EditText(this).apply {
                setHint(hint); setText(value); setSingleLine(true)
                setTextColor(getColor(R.color.black))
                setHintTextColor(android.graphics.Color.DKGRAY)
                backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.DKGRAY)
                inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                container.addView(this)
            }
        }
        val username = input(R.string.account_sync_username, original?.let {
            manager.getUserData(it, AccountSyncConfig.USERNAME) ?: it.name
        }.orEmpty())
        val password = input(R.string.account_sync_password, password = true)
        if (original != null) username.isEnabled = false
        val status = TextView(this).apply { textSize = 14f; setTextColor(android.graphics.Color.rgb(176, 0, 32)) }
        val login = Button(this).apply { setText(R.string.account_sync_login) }
        container.addView(login); container.addView(status)
        fun submit() {
            val user = username.text.toString().trim()
            val secret = password.text.toString()
            if (user.isBlank() || secret.isBlank()) {
                status.setText(R.string.account_sync_credentials_invalid); return
            }
            login.isEnabled = false
            status.setText(R.string.account_sync_working)
            worker.execute {
                try {
                    val token = SimulatedNotesCloud(applicationContext).use { it.login(user, secret) }
                    if (Thread.currentThread().isInterrupted) return@execute
                    val account = AccountSyncConfig.storeLogin(applicationContext, user, token)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        password.text.clear()
                        authResult = Bundle().apply {
                            putString(AccountManager.KEY_ACCOUNT_NAME, account.name)
                            putString(AccountManager.KEY_ACCOUNT_TYPE, account.type)
                            putString(AccountManager.KEY_AUTHTOKEN, token)
                            putBoolean(AccountManager.KEY_BOOLEAN_RESULT, true)
                        }
                        setResult(RESULT_OK)
                        finish()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            status.text = e.message; login.isEnabled = true
                        }
                    }
                }
            }
        }
        login.setOnClickListener { submit() }
    }

    override fun finish() {
        // 认证结果通过系统提供的响应对象返回，取消时也必须明确通知系统。
        response?.let { target ->
            val result = authResult
            if (result != null) target.onResult(result)
            else target.onError(AccountManager.ERROR_CODE_CANCELED, "用户取消登录")
        }
        response = null
        super.finish()
    }

    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
