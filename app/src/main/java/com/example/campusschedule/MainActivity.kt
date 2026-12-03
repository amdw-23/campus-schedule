package com.example.campusschedule

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.campusschedule.data.RoomScheduleRepository
import com.example.campusschedule.data.ScheduleDatabase
import com.example.campusschedule.importing.ScheduleImportViewModel
import com.example.campusschedule.importing.ImportDraftStore
import com.example.campusschedule.ui.schedule.ScheduleRoute
import com.example.campusschedule.ui.schedule.ScheduleViewModel
import com.example.campusschedule.ui.theme.ScheduleTheme

class MainActivity : ComponentActivity() {
    private val repository by lazy { RoomScheduleRepository(ScheduleDatabase.getInstance(applicationContext)) }
    private val scheduleFactory by lazy { ScheduleViewModel.factory(repository) }
    private val importFactory by lazy { ScheduleImportViewModel.factory(repository, ImportDraftStore(noBackupFilesDir)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(0xFFF7F9FD.toInt(), 0xFF101722.toInt()),
        )
        setContent {
            ScheduleTheme {
                ScheduleRoute(viewModel(factory = scheduleFactory), viewModel(factory = importFactory))
            }
        }
    }
}
