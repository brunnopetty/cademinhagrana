/*
 * =========================================================================
 *  PROJETO: CADÊ MINHA GRANA? 2.0
 *  DONO & DESENVOLVEDOR PRINCIPAL: Brunno Petty
 *  Todos os direitos reservados.
 * =========================================================================
 */
package com.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import com.example.ui.theme.FinanceMotion
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.database.Expense
import com.example.database.ExpenseReminder
import com.example.database.FinanceViewModel
import com.example.database.Income
import com.example.database.TransactionTypeFilter
import com.example.database.UnifiedTransactionItem
import com.example.nubank.PendingPurchaseNotifier
import com.example.security.AppSecurityManager
import com.example.ui.analytics.AnalyticsScreen
import com.example.ui.components.CategoryManagementScreen
import com.example.ui.components.PurchaseImpactSimulatorDialog
import com.example.ui.components.CrashRecoveryScreen
import com.example.ui.components.FinanceNavigationRail
import com.example.ui.components.FluidGlowBottomBar
import com.example.ui.components.FloatingBarGap
import com.example.ui.components.FloatingBarHeight
import com.example.ui.designsystem.AppLockOverlayScreen
import com.example.ui.designsystem.LocalChromePadding
import com.example.ui.designsystem.LocalScrollToTopSignal
import com.example.ui.designsystem.StatusBarFade
import com.example.ui.designsystem.backdropSource
import com.example.ui.designsystem.rememberBackdropState
import com.example.ui.forms.FormEntryMode
import com.example.ui.forms.TransactionFormSheet
import com.example.ui.home.HomeScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.theme.FinanceAppTheme
import com.example.ui.transactions.TransactionExpenseCard
import com.example.ui.transactions.TransactionsScreen
import com.example.utils.CrashDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class PendingReviewRouteEvent(
    val deepLink: PendingPurchaseNotifier.DeepLinkRequest,
    val nonce: Long
)

class MainActivity : ComponentActivity() {
    private val pendingReviewEventFlow = MutableStateFlow<PendingReviewRouteEvent?>(null)

    private fun handleIncomingDeepLink(incomingIntent: Intent?) {
        val validated = PendingPurchaseNotifier.extractValidatedDeepLink(this, incomingIntent) ?: return
        incomingIntent?.removeExtra(PendingPurchaseNotifier.EXTRA_PENDING_ID)
        incomingIntent?.removeExtra(PendingPurchaseNotifier.EXTRA_INTERNAL_TOKEN)
        incomingIntent?.action = Intent.ACTION_MAIN
        pendingReviewEventFlow.value = PendingReviewRouteEvent(
            deepLink = validated,
            nonce = System.nanoTime()
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    @androidx.annotation.VisibleForTesting
    internal fun dispatchNewIntentForTest(intent: Intent) {
        onNewIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CrashDiagnostics.installGlobalHandler(applicationContext)
        AppSecurityManager.applyWindowPrivacyFlag(
            this,
            AppSecurityManager.isHideInRecentsEnabled(this)
        )
        if (savedInstanceState == null) {
            handleIncomingDeepLink(intent)
        }

        // Mantém a tela de abertura até os dados estarem prontos (no máximo 700 ms).
        var contentReady = savedInstanceState != null
        val openedAt = SystemClock.uptimeMillis()
        val root = findViewById<View>(android.R.id.content)
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val release = contentReady || SystemClock.uptimeMillis() - openedAt > 700L
                if (release) root.viewTreeObserver.removeOnPreDrawListener(this)
                return release
            }
        })

        setContent {
            val financeViewModel: FinanceViewModel = viewModel(
                factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory(application)
            )
            LaunchedEffect(financeViewModel) {
                withTimeoutOrNull(2_000L) { financeViewModel.awaitInitialData() }
                contentReady = true
                root.invalidate()
            }
            val themeMode by financeViewModel.themeMode.collectAsState()
            val valuesHidden by financeViewModel.valuesHidden.collectAsState()
            val pendingReviewEvent by pendingReviewEventFlow.collectAsState()
            val systemDark = isSystemInDarkTheme()

            val effectiveDarkTheme = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> systemDark
            }

            // Ícones da barra de status acompanham o tema escolhido no app, não só o do sistema.
            LaunchedEffect(effectiveDarkTheme) {
                val bars = if (effectiveDarkTheme) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, 0x66000000)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }

            FinanceAppTheme(
                darkTheme = effectiveDarkTheme,
                valuesHidden = valuesHidden
            ) {
                CadeMinhaGranaRoot(
                    viewModel = financeViewModel,
                    pendingReviewEvent = pendingReviewEvent,
                    onConsumePendingReviewEvent = { pendingReviewEventFlow.value = null }
                )
            }
        }
    }
}

@Composable
fun CadeMinhaGranaRoot(
    viewModel: FinanceViewModel,
    pendingReviewEvent: PendingReviewRouteEvent? = null,
    onConsumePendingReviewEvent: () -> Unit = {}
) {
    val context = LocalContext.current
    var pendingCrashReport by remember { mutableStateOf(CrashDiagnostics.getPendingCrash(context)) }

    val appLockEnabled by viewModel.appLockEnabled.collectAsState()
    val hasCustomPin by viewModel.hasCustomPin.collectAsState()
    val hasDeviceCredential = remember(context) { AppSecurityManager.isDeviceCredentialAvailable(context) }
    var isSessionUnlocked by remember { mutableStateOf(!AppSecurityManager.isAppLockEnabled(context)) }

    val deviceCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            isSessionUnlocked = true
        }
    }

    // 1. Crash recovery screen if an uncaught exception occurred in a previous session
    val activeCrash = pendingCrashReport
    if (!activeCrash.isNullOrBlank()) {
        CrashRecoveryScreen(
            crashReport = activeCrash,
            onCopy = {
                CrashDiagnostics.copyToClipboard(context, "Diagnóstico Cadê Minha Grana?", activeCrash)
                Toast.makeText(context, "Relatório copiado para a área de transferência!", Toast.LENGTH_SHORT).show()
            },
            onContinue = {
                CrashDiagnostics.acknowledgePendingCrash(context)
                pendingCrashReport = null
            }
        )
        return
    }

    // 2. Optional Biometric / Device Credential / PIN Lock screen
    if (appLockEnabled && !isSessionUnlocked && (hasCustomPin || hasDeviceCredential)) {
        AppLockOverlayScreen(
            hasCustomPin = hasCustomPin,
            hasDeviceCredential = hasDeviceCredential,
            onVerifyPin = { candidate -> AppSecurityManager.verifyCustomPin(context, candidate) },
            onRequestDeviceCredential = {
                AppSecurityManager.createDeviceCredentialIntent(context)?.let { intent ->
                    deviceCredentialLauncher.launch(intent)
                }
            },
            onUnlocked = { isSessionUnlocked = true }
        )
        return
    }

    // 3. Main 4-Area Application Shell
    var activeTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(CurrentTab.INICIO) }
    var showCategoryManager by remember { mutableStateOf(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }
    val tabStates = rememberSaveableStateHolder()
    // As abas ficam lado a lado: dá para trocar arrastando a tela ou tocando na barra.
    val tabPager = androidx.compose.foundation.pager.rememberPagerState(initialPage = activeTab.ordinal) { CurrentTab.entries.size }
    val tabJump = remember { intArrayOf(-1, 0) } // [aba de destino de um toque, geração]
    LaunchedEffect(tabPager) {
        snapshotFlow { tabPager.settledPage }.collect { page ->
            if (tabJump[0] >= 0 && page != tabJump[0]) return@collect
            tabJump[0] = -1
            CurrentTab.entries[page].let { if (it != activeTab) activeTab = it }
        }
    }
    LaunchedEffect(activeTab) {
        val target = activeTab.ordinal
        if (tabPager.currentPage == target && tabPager.currentPageOffsetFraction == 0f) return@LaunchedEffect
        val generation = ++tabJump[1]
        tabJump[0] = target
        try {
            // Abas distantes não passam por todas as do meio: pula para a vizinha e desliza só uma.
            val distance = target - tabPager.currentPage
            if (kotlin.math.abs(distance) > 1) tabPager.scrollToPage(target - Integer.signum(distance))
            tabPager.animateScrollToPage(
                target,
                animationSpec = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)
            )
        } finally {
            // Se o dedo interrompeu a animação, vale a aba onde a tela parar.
            if (tabJump[1] == generation) {
                tabJump[0] = -1
                if (!tabPager.isScrollInProgress) {
                    CurrentTab.entries[tabPager.settledPage].let { if (it != activeTab) activeTab = it }
                }
            }
        }
    }
    val selectTab: (CurrentTab) -> Unit = { tab ->
        if (tab == activeTab && !showCategoryManager) scrollToTopSignal++
        showCategoryManager = false
        activeTab = tab
    }

    var showFormSheet by remember { mutableStateOf(false) }
    var showPurchaseSimulator by remember { mutableStateOf(false) }
    var formInitialMode by remember { mutableStateOf(FormEntryMode.EXPENSE) }
    var editingExpense by remember { mutableStateOf<Expense?>(null) }
    var editingIncome by remember { mutableStateOf<Income?>(null) }
    var pendingHomeDeepLink by remember { mutableStateOf<PendingReviewRouteEvent?>(null) }

    LaunchedEffect(pendingReviewEvent?.nonce, isSessionUnlocked, activeCrash) {
        val lockCleared = !appLockEnabled || isSessionUnlocked || (!hasCustomPin && !hasDeviceCredential)
        if (pendingReviewEvent != null && activeCrash.isNullOrBlank() && lockCleared) {
            showFormSheet = false
            editingExpense = null
            editingIncome = null
            showCategoryManager = false
            activeTab = CurrentTab.INICIO
            pendingHomeDeepLink = pendingReviewEvent
            onConsumePendingReviewEvent()
        }
    }

    BackHandler(enabled = showCategoryManager || activeTab != CurrentTab.INICIO) {
        if (showCategoryManager) {
            showCategoryManager = false
        } else {
            activeTab = CurrentTab.INICIO
        }
    }

    val openNewTransactionForm: (FormEntryMode) -> Unit = { mode ->
        editingExpense = null
        editingIncome = null
        formInitialMode = mode
        showFormSheet = true
    }

    val tabContent: @Composable () -> Unit = {
        MainTabContent(
            pagerState = tabPager,
            tabStates = tabStates,
            viewModel = viewModel,
            onNavigateToTab = { activeTab = it },
            onOpenCategoryManager = { showCategoryManager = true },
            onOpenQuickAdd = { openNewTransactionForm(FormEntryMode.EXPENSE) },
            onOpenPurchaseSimulator = { showPurchaseSimulator = true },
            onEditExpense = { exp ->
                editingIncome = null
                editingExpense = exp
                formInitialMode = FormEntryMode.EXPENSE
                showFormSheet = true
            },
            onEditIncome = { inc ->
                editingExpense = null
                editingIncome = inc
                formInitialMode = FormEntryMode.INCOME
                showFormSheet = true
            },
            pendingReviewRouteEvent = pendingHomeDeepLink,
            onClearPendingReviewRouteEvent = { pendingHomeDeepLink = null }
        )
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
    ) {
        val useWideNavigationRail = maxWidth >= 720.dp

        CompositionLocalProvider(LocalScrollToTopSignal provides scrollToTopSignal) {
            if (useWideNavigationRail) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    FinanceNavigationRail(
                        activeTab = activeTab,
                        onTabSelected = selectTab,
                        onQuickAddClick = { openNewTransactionForm(FormEntryMode.EXPENSE) }
                    )
                    Box(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Box(modifier = Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                            CategoryManagerHost(
                                visible = showCategoryManager,
                                viewModel = viewModel,
                                onClose = { showCategoryManager = false },
                                content = tabContent
                            )
                        }
                    }
                }
            } else {
                // Conteúdo de ponta a ponta: as listas rolam por trás da barra de status e do vidro.
                val backdrop = rememberBackdropState()
                val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val background = MaterialTheme.colorScheme.background
                CategoryManagerHost(
                    visible = showCategoryManager,
                    viewModel = viewModel,
                    onClose = { showCategoryManager = false },
                    managerModifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .backdropSource(backdrop)
                                .background(background)
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                                )
                                .imePadding()
                        ) {
                            CompositionLocalProvider(
                                LocalChromePadding provides PaddingValues(
                                    top = statusBar,
                                    bottom = navigationBar + FloatingBarHeight + FloatingBarGap
                                ),
                                content = tabContent
                            )
                        }
                        StatusBarFade(statusBar, background, Modifier.align(Alignment.TopCenter))
                        FluidGlowBottomBar(
                            activeTab = activeTab,
                            onTabSelected = selectTab,
                            pagerState = tabPager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            backdrop = backdrop,
                            onQuickAddClick = { openNewTransactionForm(FormEntryMode.EXPENSE) }
                        )
                    }
                }
            }
        }
    }

    if (showFormSheet) {
        TransactionFormSheet(
            viewModel = viewModel,
            initialMode = formInitialMode,
            editingExpense = editingExpense,
            editingIncome = editingIncome,
            onDismiss = {
                showFormSheet = false
                editingExpense = null
                editingIncome = null
            }
        )
    }

    if (showPurchaseSimulator) {
        val selectedMonth by viewModel.currentMonth.collectAsState()
        val expenses by viewModel.allExpenses.collectAsState()
        val incomes by viewModel.allIncomes.collectAsState()
        val cards by viewModel.creditCards.collectAsState()
        val budgets by viewModel.budgets.collectAsState()
        val projections by viewModel.futureProjections12m.collectAsState()
        PurchaseImpactSimulatorDialog(
            selectedMonth = selectedMonth,
            expenses = expenses,
            incomes = incomes,
            cards = cards,
            budgets = budgets,
            futureProjections = projections,
            onDismiss = { showPurchaseSimulator = false }
        )
    }
}

/** Categorias abrem por cima, empurrando a tela atual, e voltam pelo mesmo caminho. */
@Composable
private fun CategoryManagerHost(
    visible: Boolean,
    viewModel: FinanceViewModel,
    onClose: () -> Unit,
    managerModifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    AnimatedContent(
        targetState = visible,
        transitionSpec = {
            val enter = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 1f, stiffness = 420f)
            if (targetState) {
                slideInHorizontally(enter) { it } togetherWith
                    (slideOutHorizontally(enter) { -it / 4 } + fadeOut(tween(260)))
            } else {
                ((slideInHorizontally(enter) { -it / 4 } + fadeIn(tween(220))) togetherWith
                    slideOutHorizontally(enter) { it }).apply { targetContentZIndex = -1f }
            }.using(SizeTransform(clip = false))
        },
        label = "category_manager",
        modifier = Modifier.fillMaxSize()
    ) { showing ->
        if (showing) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(managerModifier)) {
                CategoryManagementScreen(viewModel = viewModel, onBack = onClose)
            }
        } else {
            content()
        }
    }
}

@Composable
private fun MainTabContent(
    pagerState: androidx.compose.foundation.pager.PagerState,
    tabStates: SaveableStateHolder,
    viewModel: FinanceViewModel,
    onNavigateToTab: (CurrentTab) -> Unit,
    onOpenCategoryManager: () -> Unit,
    onOpenQuickAdd: () -> Unit,
    onOpenPurchaseSimulator: () -> Unit,
    onEditExpense: (Expense) -> Unit,
    onEditIncome: (Income) -> Unit,
    pendingReviewRouteEvent: PendingReviewRouteEvent? = null,
    onClearPendingReviewRouteEvent: () -> Unit = {}
) {
    // Abas lado a lado, na ordem da barra: arrastar para a esquerda leva à próxima.
    // Cada uma reaparece exatamente onde foi deixada.
    androidx.compose.foundation.pager.HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        key = { CurrentTab.entries[it].name },
        verticalAlignment = Alignment.Top
    ) { page ->
        val target = CurrentTab.entries[page]
        tabStates.SaveableStateProvider(target.name) {
            MainTabDestination(
                activeTab = target,
                viewModel = viewModel,
                onNavigateToTab = onNavigateToTab,
                onOpenCategoryManager = onOpenCategoryManager,
                onOpenQuickAdd = onOpenQuickAdd,
                onOpenPurchaseSimulator = onOpenPurchaseSimulator,
                onEditExpense = onEditExpense,
                onEditIncome = onEditIncome,
                pendingReviewRouteEvent = pendingReviewRouteEvent,
                onClearPendingReviewRouteEvent = onClearPendingReviewRouteEvent
            )
        }
    }
}

@Composable
private fun MainTabDestination(
    activeTab: CurrentTab,
    viewModel: FinanceViewModel,
    onNavigateToTab: (CurrentTab) -> Unit,
    onOpenCategoryManager: () -> Unit,
    onOpenQuickAdd: () -> Unit,
    onOpenPurchaseSimulator: () -> Unit,
    onEditExpense: (Expense) -> Unit,
    onEditIncome: (Income) -> Unit,
    pendingReviewRouteEvent: PendingReviewRouteEvent?,
    onClearPendingReviewRouteEvent: () -> Unit
) {
    when (activeTab) {
        CurrentTab.INICIO -> {
            HomeScreen(
                viewModel = viewModel,
                onNavigateToTransactions = { filter ->
                    if (filter != null) {
                        viewModel.setTransactionTypeFilter(filter)
                    }
                    onNavigateToTab(CurrentTab.MOVIMENTACOES)
                },
                onOpenCardTransactions = { cardId ->
                    viewModel.openCardTransactions(cardId)
                    onNavigateToTab(CurrentTab.MOVIMENTACOES)
                },
                onNavigateToAnalytics = { onNavigateToTab(CurrentTab.ANALISES) },
                onOpenQuickAdd = onOpenQuickAdd,
                onOpenPurchaseSimulator = onOpenPurchaseSimulator,
                onEditTransaction = { item ->
                    when (item) {
                        is UnifiedTransactionItem.ExpenseEntry -> onEditExpense(item.expense)
                        is UnifiedTransactionItem.IncomeEntry -> onEditIncome(item.income)
                    }
                },
                pendingReviewRouteEvent = pendingReviewRouteEvent,
                onClearPendingReviewRouteEvent = onClearPendingReviewRouteEvent
            )
        }
        CurrentTab.MOVIMENTACOES -> {
            TransactionsScreen(
                viewModel = viewModel,
                onOpenQuickAdd = onOpenQuickAdd,
                onEditExpense = onEditExpense,
                onEditIncome = onEditIncome
            )
        }
        CurrentTab.ANALISES -> {
            AnalyticsScreen(viewModel = viewModel, onOpenCategory = { categoryId ->
                viewModel.openCategoryTransactions(categoryId)
                onNavigateToTab(CurrentTab.MOVIMENTACOES)
            })
        }
        CurrentTab.AJUSTES -> {
            SettingsScreen(
                viewModel = viewModel,
                onOpenCategoryManager = onOpenCategoryManager,
                onEditExpense = onEditExpense,
                onEditIncome = onEditIncome
            )
        }
    }
}

/**
 * Top-level compatibility composable preserving existing test and caller contracts.
 */
@Composable
fun ExpenseItemCard(
    expense: Expense,
    catColor: Color,
    categoryName: String,
    categoryEmoji: String = "💰",
    activeReminder: ExpenseReminder? = null,
    onClick: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    TransactionExpenseCard(
        expense = expense,
        catColor = catColor,
        categoryName = categoryName,
        categoryEmoji = categoryEmoji,
        activeReminder = activeReminder,
        onClick = onClick,
        onDelete = onDelete
    )
}
