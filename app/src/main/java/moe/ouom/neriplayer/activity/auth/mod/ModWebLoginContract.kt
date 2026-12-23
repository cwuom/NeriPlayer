package moe.ouom.neriplayer.activity.auth.mod

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.os.bundleOf
import moe.ouom.neriplayer.activity.auth.loginIntent

/** 登录页在单独的进程里，来回只传文字 */
internal class ModWebLoginContract : ActivityResultContract<ModWebLoginPage, ModWebLoginAnswer?>() {
    override fun createIntent(context: Context, input: ModWebLoginPage): Intent = loginIntent(context, ModWebLoginActivity::class.java)
        .putExtra(TITLE, input.title).putExtra(URL, input.url)
        .putExtra(DONE, input.done.toTypedArray()).putExtra(HOSTS, input.hosts.toTypedArray()).putExtra(ATTEMPT, input.attempt)
        .putExtra(LAN, input.lan)

    override fun parseResult(resultCode: Int, intent: Intent?): ModWebLoginAnswer? {
        val cookies = intent?.takeIf { resultCode == Activity.RESULT_OK }?.getBundleExtra(COOKIES) ?: return null
        return ModWebLoginAnswer(
            cookies.keySet().associateWith { cookies.getString(it).orEmpty() },
            intent.getStringExtra(URL).orEmpty(), intent.getStringExtra(USER_AGENT).orEmpty(), intent.getStringExtra(ATTEMPT).orEmpty()
        )
    }

    companion object {
        private const val TITLE = "title"
        private const val URL = "url"
        private const val DONE = "done"
        private const val HOSTS = "hosts"
        private const val COOKIES = "cookies"
        private const val USER_AGENT = "user_agent"
        private const val ATTEMPT = "attempt"
        private const val LAN = "lan"

        fun page(intent: Intent): ModWebLoginPage? {
            val url = intent.getStringExtra(URL) ?: return null
            return ModWebLoginPage(
                intent.getStringExtra(TITLE).orEmpty(), url,
                intent.getStringArrayExtra(DONE).orEmpty().toList(), intent.getStringArrayExtra(HOSTS).orEmpty().toList(),
                intent.getStringExtra(ATTEMPT).orEmpty(), intent.getBooleanExtra(LAN, false)
            )
        }

        fun result(answer: ModWebLoginAnswer): Intent {
            val cookies: Bundle = bundleOf(*answer.cookies.toList().toTypedArray())
            return Intent().putExtra(COOKIES, cookies).putExtra(URL, answer.url).putExtra(USER_AGENT, answer.userAgent)
                .putExtra(ATTEMPT, answer.attempt)
        }
    }
}
