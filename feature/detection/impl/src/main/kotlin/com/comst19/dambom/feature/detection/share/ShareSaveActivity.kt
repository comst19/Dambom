package com.comst19.dambom.feature.detection.share

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.common.ui.locale.AppLanguagePreferences
import com.comst19.dambom.core.common.ui.resolve
import com.comst19.dambom.core.common.util.suspendRunCatching
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 다른 앱이 공유한 링크를 메인 앱을 열지 않고 하단 시트에서 저장합니다. */
@AndroidEntryPoint
class ShareSaveActivity : AppCompatActivity() {
    @Inject lateinit var appLanguagePreferences: AppLanguagePreferences

    private val viewModel: ShareSaveViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            lifecycleScope.launch { suspendRunCatching { appLanguagePreferences.syncSystemLanguage() } }
        }
        viewModel.start(intent.sharedText)
        setContent {
            ShareSaveRoute(
                viewModel = viewModel,
                onSaved = ::showSavedMessage,
                onOpenBrowser = ::openBrowser,
                onFinish = ::finish,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.restart(intent.sharedText)
    }

    private fun showSavedMessage(message: UiText) {
        Toast.makeText(applicationContext, message.resolve(this), Toast.LENGTH_SHORT).show()
    }

    private fun openBrowser() {
        lifecycleScope.launch {
            viewModel.requestBrowser()
            packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            finish()
        }
    }
}

private val Intent.sharedText: String?
    get() = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
