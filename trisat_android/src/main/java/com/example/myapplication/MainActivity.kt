package com.example.myapplication

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.navigation.TRISATMainApp
import com.example.myapplication.ui.theme.TRISATTheme
import com.example.myapplication.ui.theme.ThemePreference
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.example.myapplication.ui.viewmodel.GnssViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        gnssViewModel.refreshPermissions()
    }

    /** Same instance as the screens: Compose's viewModel() uses this activity as its owner. */
    private val gnssViewModel: GnssViewModel by viewModels()

    /** Also covers a permission granted from the system settings. */
    override fun onResume() {
        super.onResume()
        gnssViewModel.refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )

        keepScreenOnWhileAuthenticating()

        ThemePreference.init(this)
        setContent {
            val themeMode by ThemePreference.mode.collectAsState()
            TRISATTheme(mode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    TRISATMainApp()
                }
            }
        }
    }

    /** A DSM-KROOT takes minutes to receive and Android stops raw GNSS data when the screen turns off. */
    private fun keepScreenOnWhileAuthenticating() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(gnssViewModel.liveOsnmaState, gnssViewModel.receiverMode) { osnma, mode ->
                    osnma.anchors != null && mode != GnssReceiverMode.SIMULATION_TLE
                }.distinctUntilChanged().collect { keepOn ->
                    if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }
}
