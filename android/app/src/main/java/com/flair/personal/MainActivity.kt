package com.flair.personal

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.flair.personal.ui.FlairApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: FlairViewModel by viewModels()

    private val pickDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.completeScreenRequest(uri)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        viewModel.completeScreenRequest(uri)
    }
    private val calendarPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.completeScreenRequest(null)
    }
    private val exportDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.completeScreenRequest(result.data?.data?.takeIf { result.resultCode == RESULT_OK })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            FlairApp(state = state, actions = viewModel)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.checkOfficeOnFirstLaunch()
                viewModel.screenRequests.collect(::processRequest)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        when {
            intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ->
                viewModel.receiveShare(intent)
            else -> return
        }
        setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
    }

    private fun processRequest(call: ScreenCall) {
        if (!viewModel.beginScreenRequest(call)) return
        val request = call.request
        try {
            when (request) {
                is ScreenRequest.Pick -> pickDocument.launch(when (request.purpose) {
                    PickPurpose.TEXT -> arrayOf("text/plain", "text/markdown", "text/csv", "application/json")
                    PickPurpose.IMAGE -> arrayOf("image/jpeg", "image/png")
                    PickPurpose.SKILL -> arrayOf("text/markdown", "text/plain", "application/zip",
                        "application/x-zip-compressed", "application/x-skill", "application/octet-stream")
                    PickPurpose.AVATAR -> arrayOf("image/*")
                })
                is ScreenRequest.PickWorkspace -> pickFolder.launch(request.initial)
                ScreenRequest.CalendarPermission -> calendarPermission.launch(arrayOf(
                    Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR
                ))
                is ScreenRequest.Export -> exportDocument.launch(request.intent)
                is ScreenRequest.Launch -> {
                    startActivity(request.intent)
                    viewModel.completeScreenRequest(true)
                }
            }
        } catch (_: ActivityNotFoundException) {
            viewModel.completeScreenRequest(null)
        } catch (_: SecurityException) {
            viewModel.completeScreenRequest(null)
        }
    }
}
