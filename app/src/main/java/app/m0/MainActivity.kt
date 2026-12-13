package app.m0

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import app.m0.billing.BillingManager
import app.m0.core.design.theme.M0Theme
import app.m0.feature.chat.ChatViewModel
import app.m0.feature.memory.MemoryViewModel
import app.m0.feature.search.SearchViewModel
import app.m0.intelligence.engine.LocalSemanticSearch
import app.m0.ui.M0Scaffold
import app.m0.ui.preview.PreviewViewModel

class MainActivity : ComponentActivity() {

    private var billingManager: BillingManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as M0Application
        val activeBillingManager = if (BuildConfig.PERSONAL_BUILD) {
            null
        } else {
            BillingManager(applicationContext).also { billingManager = it }
        }
        val localDataResetter = LocalDataResetter(app)

        setContent {
            M0Theme {
                val chatViewModel = viewModel<ChatViewModel> {
                    ChatViewModel(app.chatRepository)
                }
                val memoryViewModel = viewModel<MemoryViewModel> {
                    MemoryViewModel(app.memoryRepository)
                }
                val searchViewModel = viewModel<SearchViewModel> {
                    SearchViewModel(app.searchRepository, LocalSemanticSearch(app.retrievalPipeline, app.searchRepository))
                }
                val previewViewModel = viewModel<PreviewViewModel> {
                    PreviewViewModel(app.documentPreviewRepository)
                }

                M0Scaffold(
                    chatViewModel = chatViewModel,
                    memoryViewModel = memoryViewModel,
                    searchViewModel = searchViewModel,
                    previewViewModel = previewViewModel,
                    folderRepository = app.folderRepository,
                    localModelManager = app.localModelManager,
                    adaptiveRuntime = app.adaptiveRuntime,
                    documentPreviewRepository = app.documentPreviewRepository,
                    localDataResetter = localDataResetter,
                    billingManager = activeBillingManager,
                    backupManager = app.backupManager,
                    identityManager = app.identityManager,
                    memoryPreferences = app.memoryPreferences,
                    backgroundAnswerHint = app.backgroundAnswerHint,
                    onLaunchPurchase = activeBillingManager?.let { manager ->
                        { manager.launchPurchase(this@MainActivity) }
                    },
                    showOnboarding = !app.hasCompletedOnboarding(),
                    onOnboardingComplete = app::completeOnboarding,
                    // Recreating releases old ViewModels and makes the now-cleared onboarding
                    // preference the sole source of the initial navigation state.
                    onLocalDataResetComplete = { recreate() }
                )
            }
        }
    }

    override fun onDestroy() {
        billingManager?.close()
        billingManager = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // A purchase can complete while the commercial M0 package is backgrounded in Play UI.
        billingManager?.refresh()
        // Shows the background-activity notice if an answer was left running, and hides it once the
        // reader has turned the switch on in system settings.
        (application as M0Application).backgroundAnswerHint.refresh()
    }

    override fun onStart() {
        super.onStart()
        (application as M0Application).onUiVisible()
    }

    override fun onStop() {
        val app = application as M0Application
        app.backgroundAnswerHint.onLeftApp(answerRunning = app.answerKeepAlive.running.value > 0)
        super.onStop()
    }
}
