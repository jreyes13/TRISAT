package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.data.gnss.model.*
import com.example.myapplication.navigation.AppNavigator
import com.example.myapplication.navigation.Screen
import com.example.myapplication.ui.cockpit.*
import com.example.myapplication.ui.components.*
import com.example.myapplication.ui.viewmodel.GnssViewModel
import androidx.compose.material.icons.rounded.Route


@Composable
fun LogScreen(navigator: AppNavigator, gnssViewModel: GnssViewModel = viewModel()) {
    val logMessage by gnssViewModel.logMessage.collectAsState()
    val replay by gnssViewModel.replayState.collectAsState()
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { ScreenTitle("Log") }
        item { DesignTabs(listOf("Session", "Replay"), navigator.logTab) { navigator.logTab = it } }
        if (navigator.logTab == 0) {
            item {
                SessionLogCard(
                    message = logMessage,
                    loadLogs = { gnssViewModel.savedSessionLogs() },
                    onExport = { log, target -> gnssViewModel.exportSessionLog(log, target) },
                    recordingStatus = { gnssViewModel.sessionLogStatus() },
                    isRecording = { gnssViewModel.isSessionLogRecording() },
                    onNewFile = { gnssViewModel.startNewSessionLog() }
                )
            }
            item { EntryRow(Icons.Rounded.Route, "GPX routes", "Recorded in Navigate, apart from the session log") { navigator.open(Screen.Navigate, 1) } }
            item { EntryRow(Screen.Security.icon, "Events of this session", "Results of the checks and of OSNMA") { navigator.open(Screen.Security, 2) } }
        } else item {
            SessionLogReplayCard(
                state = replay,
                loadLogs = { gnssViewModel.savedSessionLogs() },
                onLoadSaved = { gnssViewModel.loadReplay(it) },
                onLoadDocument = { gnssViewModel.loadReplay(it) },
                onStartOffset = { gnssViewModel.setReplayStart(it) },
                onSpeed = { gnssViewModel.setReplaySpeed(it) },
                onPlay = { gnssViewModel.playReplay() },
                onPause = { gnssViewModel.pauseReplay() },
                onStop = { gnssViewModel.stopReplay() }
            )
        }
    }
}
