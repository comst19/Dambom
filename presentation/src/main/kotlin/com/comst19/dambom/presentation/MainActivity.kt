package com.comst19.dambom.presentation

import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.feature.library.api.InterruptedExportRecovery
import com.comst19.dambom.presentation.contract.AppStartupState
import com.comst19.dambom.presentation.system.VideoOrientationCoordinator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    @Inject lateinit var navigationDispatcher: NavigationDispatcher

    @Inject lateinit var appEventBus: AppEventBus

    @Inject lateinit var interruptedExportRecovery: InterruptedExportRecovery

    private val mainViewModel: MainViewModel by viewModels()
    private val videoOrientationCoordinator by lazy { VideoOrientationCoordinator(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        val viewModel = mainViewModel
        videoOrientationCoordinator.applyInitialPolicy(savedInstanceState)
        splashScreen.setKeepOnScreenCondition {
            viewModel.startupState.value is AppStartupState.Initializing
        }
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        lifecycleScope.launch { interruptedExportRecovery.recoverInterruptedExports() }
        setContent {
            MainActivityContent(
                viewModel = viewModel,
                dispatcher = navigationDispatcher,
                appEventBus = appEventBus,
                onVideoFullscreenChange = videoOrientationCoordinator::onFullscreenChanged,
                onVideoRotate = videoOrientationCoordinator::onRotateRequested,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        videoOrientationCoordinator.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        mainViewModel.onAppResumed()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        videoOrientationCoordinator.onConfigurationChanged(newConfig)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        videoOrientationCoordinator.onPictureInPictureModeChanged(isInPictureInPictureMode)
    }
}
