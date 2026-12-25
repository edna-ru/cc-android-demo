package edna.chatcenter.demo.integrationCode

import android.app.Application
import android.content.Intent
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatDelegate
import com.google.firebase.messaging.FirebaseMessaging
import com.microsoft.appcenter.AppCenter
import com.microsoft.appcenter.analytics.Analytics
import com.microsoft.appcenter.crashes.Crashes
import edna.chatcenter.core.config.transport.ChatNetworkConfig
import edna.chatcenter.core.config.transport.ChatSSLCertificate
import edna.chatcenter.core.config.transport.ChatTransportConfig
import edna.chatcenter.core.config.transport.HTTPConfig
import edna.chatcenter.core.config.transport.SSLPinningConfig
import edna.chatcenter.core.config.transport.WSConfig
import edna.chatcenter.core.logger.ChatLogLevel
import edna.chatcenter.core.logger.ChatLoggerConfig
import edna.chatcenter.core.main.ChatCenterUIListener
import edna.chatcenter.core.models.enums.ChatApiVersion
import edna.chatcenter.demo.R
import edna.chatcenter.demo.appCode.business.PreferencesProvider
import edna.chatcenter.demo.appCode.business.ServersProvider
import edna.chatcenter.demo.appCode.business.appModule
import edna.chatcenter.demo.appCode.fragments.log.LogViewModel
import edna.chatcenter.demo.appCode.business.SettingsStorage
import edna.chatcenter.demo.appCode.models.LogModel
import edna.chatcenter.demo.appCode.models.ServerConfig
import edna.chatcenter.demo.appCode.push.HCMTokenRefresher
import edna.chatcenter.demo.integrationCode.fragments.launch.LaunchFragment
import edna.chatcenter.ui.visual.ChatConfig
import edna.chatcenter.ui.visual.core.ChatCenterUI
import edna.chatcenter.ui.visual.uiStyle.settings.ChatTheme
import edna.chatcenter.ui.visual.uiStyle.settings.components.ChatComponents
import edna.chatcenter.ui.visual.uiStyle.settings.flows.ChatFlows
import edna.chatcenter.ui.visual.uiStyle.settings.configs.EdgeToEdgeConfig
import edna.chatcenter.ui.visual.uiStyle.settings.configs.InsetsConfig
import edna.chatcenter.ui.visual.uiStyle.settings.structures.SideSize
import edna.chatcenter.ui.visual.uiStyle.settings.styles.ChatFontStyle
import edna.chatcenter.ui.visual.uiStyle.settings.styles.ImagesChatStyle
import edna.chatcenter.ui.visual.uiStyle.settings.styles.EccSystemBarStyle
import edna.chatcenter.ui.visual.uiStyle.settings.styles.MessageFeedbackStyle
import edna.chatcenter.ui.visual.uiStyle.settings.styles.TextButtonChatStyle
import edna.chatcenter.ui.visual.uiStyle.settings.styles.messages.TextMessageStyle
import edna.chatcenter.ui.visual.uiStyle.settings.theme.ChatColors
import edna.chatcenter.ui.visual.uiStyle.settings.theme.ChatImages
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EdnaChatCenterApplication : Application() {
    private var chatLightTheme: ChatTheme? = null
    private var chatDarkTheme: ChatTheme? = null
    private val coroutineScope = CoroutineScope(Dispatchers.IO)
    private val mainCoroutineScope =  CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val serversProvider: ServersProvider by inject()
    private val preferences: PreferencesProvider by inject()
    private val settings: SettingsStorage by inject()

    var chatCenterUI: ChatCenterUI? = null
    var isSdkInitializing = false
        private set

    val unreadCountMessagesFlow = MutableStateFlow(0U)

    override fun onCreate() {
        super.onCreate()
        startAppCenter()

        startKoin {
            androidContext(this@EdnaChatCenterApplication)
            modules(appModule)
        }

        // Зависит от SettingsStorage из DI, поэтому вызывается после startKoin.
        setupAppDayNightMode()

        preferences.resetDemoMode()
        initLibrary()
    }

    private fun initLibrary() {
        initChatCenterUI { isAsyncInit ->
            checkAndUpdateTokens()

            if (isAsyncInit) {
                val intent = Intent(LaunchFragment.APP_INIT_THREADS_LIB_ACTION)
                    .setClass(
                        this@EdnaChatCenterApplication,
                        LaunchFragment.InitThreadsLibReceiver::class.java
                    )
                applicationContext.sendBroadcast(intent)
            }
        }
    }

    fun initChatCenterUI(
        serverConfig: ServerConfig? = null,
        chatConfig: ChatConfig? = null,
        apiVersion: ChatApiVersion = ChatApiVersion.defaultApiVersionEnum,
        onInitComplete: (isAsyncInit: Boolean) -> Unit = {},
    ) {
        val isSdkInitDelayEnabled = settings.sdkInitDelayEnabled

        if (isSdkInitDelayEnabled) {
            isSdkInitializing = true

            mainCoroutineScope.launch {
                delay(timeMillis = 1_000)

                initializeChatCenterUI(
                    serverConfig = serverConfig,
                    chatConfig = chatConfig,
                    apiVersion = apiVersion,
                    onInitComplete = onInitComplete,
                )
            }

            return
        }


        initializeChatCenterUI(
            serverConfig = serverConfig,
            chatConfig = chatConfig,
            apiVersion = apiVersion,
            onInitComplete = onInitComplete,
        )
    }

    fun subscribeToUnreadMessages() {
        chatCenterUI?.setChatCenterUIListener(object : ChatCenterUIListener {
            override fun unreadMessageCountChanged(count: UInt) {
                Log.i("ELog", "New unread messages count: $count")
                CoroutineScope(Dispatchers.Main).launch { unreadCountMessagesFlow.emit(count) }
            }

            override fun urlClicked(url: String) {
                super.urlClicked(url)
                Log.i("UrlClicked", url)
            }
        })
    }

    private fun checkAndUpdateTokens() {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                val token = task.result
                ChatCenterUI.setFCMToken(token, applicationContext)
            }
        }
        coroutineScope.launch {
            HCMTokenRefresher.requestToken(this@EdnaChatCenterApplication)
        }
    }

    private fun initThemes() {
        // Пример задания тем
        val lightColors = ChatColors(
            main = R.color.light_main,
            searchingProgressLoader = R.color.light_main,
            bodyIconsTint = R.color.light_main,
            incomingText = R.color.black_color,
            incomingTimeText = R.color.light_time_text,
            outgoingTimeText = R.color.light_time_text,
            outgoingText = R.color.black_color,
            incomingBubble = R.color.alt_white,
            outgoingBubble = R.color.light_outgoing_bubble,
            toolbarText = R.color.white_color,
            messageSendingStatus = R.color.light_icons,
            messageSentStatus = R.color.light_icons,
            messageDeliveredStatus = R.color.light_icons,
            messageReadStatus = R.color.light_icons,
            messageFailedStatus = R.color.light_icons,
            incomingLink = R.color.light_links,
            outgoingLink = R.color.light_links,
            toolbar = R.color.light_main,
            statusBar = R.color.light_statusbar,
            menuItem = R.color.light_main
        )
        val darkColors = ChatColors(
            main = R.color.dark_main,
            searchingProgressLoader = R.color.dark_main,
            bodyIconsTint = R.color.dark_main,
            chatBackground = R.color.dark_chat_background,
            incomingText = R.color.dark_messages_text,
            incomingTimeText = R.color.dark_time_text,
            outgoingText = R.color.dark_messages_text,
            incomingBubble = R.color.dark_incoming_bubble,
            outgoingBubble = R.color.dark_outgoing_bubble,
            toolbarText = R.color.white_color,
            outgoingTimeText = R.color.dark_time_text,
            messageSendingStatus = R.color.dark_icons,
            messageSentStatus = R.color.dark_icons,
            messageDeliveredStatus = R.color.dark_icons,
            messageReadStatus = R.color.dark_icons,
            messageFailedStatus = R.color.dark_icons,
            messagePopupMenuBackground = R.color.dark_main,
            messagePopupMenuItem = R.color.white_color,
            incomingLink = R.color.dark_links,
            outgoingLink = R.color.dark_links,
            statusBar = R.color.alt_threads_chat_status_bar,
            toolbar = R.color.dark_main,
            toolbarContextMenu = R.color.alt_threads_chat_context_menu,
            menuItem = R.color.alt_threads_chat_toolbar_menu_item_black,
            systemMessage = R.color.dark_system_text,
            welcomeScreenTitleText = R.color.dark_system_text,
            welcomeScreenSubtitleText = R.color.dark_system_text,
            chatErrorScreenImageTint = R.color.white_color,
            searchResultsItemRightArrowTint = R.color.white_color,
            searchResultBackground = R.color.dark_chat_background,
            searchResultsDivider = R.color.dark_time_text,
            searchLoaderTint = R.color.white_color,
            searchResultsItemMessageText = R.color.dark_messages_text,
            searchResultsItemNameText = R.color.white_color,
            searchResultsItemDateText = R.color.dark_messages_text,
            buttonSurveyTextButtonColor = R.color.dark_messages_text,
            surveyButtonBackgroundTintColor = R.color.dark_incoming_bubble,
            quickReplyButtonBackgroundTint = R.color.dark_incoming_bubble,
            quickRepliesText = R.color.dark_messages_text,
            popupsBackground = R.color.dark_chat_background
        )
        val lightImages = ChatImages(
            backBtn = R.drawable.alt_ic_arrow_back_24dp,
            scrollDownButtonIcon = R.drawable.alt_threads_scroll_down_icon_light
        )
        val darkImages = ChatImages(
            backBtn = R.drawable.alt_ic_arrow_back_24dp,
            scrollDownButtonIcon = R.drawable.alt_threads_scroll_down_icon_black
        )
        val subtitleShowOrgUnit = settings.subtitleShowOrgUnitEnabled
        val lightChatComponents = ChatComponents(
            applicationContext,
            colors = lightColors,
            images = lightImages
        ).apply {
            navigationBarStyle = navigationBarStyle.copy(
                closeButtonEnabled = false,
                subtitleShowOrgUnit = subtitleShowOrgUnit
            )
        }

        val darkChatComponents = ChatComponents(
            applicationContext,
            colors = darkColors,
            images = darkImages
        ).apply {
            navigationBarStyle = navigationBarStyle.copy(
                closeButtonEnabled = false,
                subtitleShowOrgUnit = subtitleShowOrgUnit
            )
        }

        // chatDarkTheme = ChatTheme(darkChatComponents) // темная тема
        // chatLightTheme = ChatTheme(lightChatComponents) // светлая тема

        // Пример альтернативной инициализации
        /*chatLightTheme = ChatTheme(
            lightChatComponents.apply {
                inputTextComponent.inputMessageColor = R.color.alt_blue
            }
        ) // создайте инстанс, задав основные компоненты. В данном случае цвет текста во всех инпутах изменен*/

        // chatLightTheme = ChatTheme(applicationContext, lightColors, lightImages) // можно передать только нужные ресуры

        val lightFlows = ChatFlows(lightChatComponents).apply {
            // Чат и галерея настраиваются независимо. Конфигурация edge-to-edge задаётся только
            // когда режим активен; иначе остаётся null (режим совместимости).
            val edgeToEdgeActive = settings.edgeToEdgeMode.isActiveOn()
            chatFlow.edgeToEdge = if (edgeToEdgeActive) {
                EdgeToEdgeConfig(statusBarStyle = EccSystemBarStyle.Dark())
            } else {
                null
            }
            // Встроенный ChatFragment обрабатывает отступы согласно hostInsets.
            chatFlow.hostInsets = if (edgeToEdgeActive) InsetsConfig() else null
            galleryFlow.edgeToEdge = if (edgeToEdgeActive) {
                EdgeToEdgeConfig(
                    statusBarStyle = EccSystemBarStyle.Dark(),
                    navigationBarStyle = EccSystemBarStyle.Dark()
                )
            } else {
                null
            }
            chatFlow.outcomeMessages.imagesTimeTextWhenError = chatFlow.outcomeMessages.imagesTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.outcomeMessages.timeTextWhenError = chatFlow.outcomeMessages.timeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.outcomeMessages.openGraphTimeTextWhenError = chatFlow.outcomeMessages.openGraphTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.imagesTimeTextWhenError = chatFlow.incomeMessages.imagesTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.timeTextWhenError = chatFlow.incomeMessages.timeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.openGraphTimeTextWhenError = chatFlow.incomeMessages.openGraphTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.messageFeedbackStyle = createMessageFeedbackStyle(
                accentColor = R.color.light_main,
                textColor = R.color.black_color,
                disabledColor = R.color.gray_color_b5,
                placeholderColor = R.color.gray_color,
                inputBackgroundColor = R.color.gray_color_f4,
            )
        }
        chatLightTheme = ChatTheme(lightFlows) // создайте инстанс, переопределив точечно нужные элементы

        val darkFlows = ChatFlows(darkChatComponents).apply {
            val edgeToEdgeActive = settings.edgeToEdgeMode.isActiveOn()
            chatFlow.edgeToEdge = if (edgeToEdgeActive) EdgeToEdgeConfig() else null
            chatFlow.hostInsets = if (edgeToEdgeActive) InsetsConfig() else null
            galleryFlow.edgeToEdge = if (edgeToEdgeActive) EdgeToEdgeConfig() else null
            chatFlow.outcomeMessages.imagesTimeTextWhenError = chatFlow.outcomeMessages.imagesTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.outcomeMessages.timeTextWhenError = chatFlow.outcomeMessages.timeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.outcomeMessages.openGraphTimeTextWhenError = chatFlow.outcomeMessages.openGraphTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.imagesTimeTextWhenError = chatFlow.incomeMessages.imagesTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.timeTextWhenError = chatFlow.incomeMessages.timeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.incomeMessages.openGraphTimeTextWhenError = chatFlow.incomeMessages.openGraphTimeText.copy(
                textColor = R.color.white_color
            )
            chatFlow.quotePlayPauseButton = ImagesChatStyle(
                imageResId = edna.chatcenter.ui.R.drawable.ecc_voice_message_play,
                tintColor = R.color.dark_main
            )
            chatFlow.systemMessages = chatFlow.systemMessages.copy(
                scheduleMessage = chatFlow.systemMessages.scheduleMessage.copy(
                    textColor = R.color.white_color
                ),
                scheduleIconContainer = chatFlow.systemMessages.scheduleIconContainer.copy(
                    backgroundColor = R.color.dark_incoming_bubble
                )
            )
            chatFlow.messageFeedbackStyle = createMessageFeedbackStyle(
                accentColor = R.color.dark_links,
                textColor = R.color.dark_messages_text,
                disabledColor = R.color.dark_time_text,
                placeholderColor = R.color.dark_time_text,
                inputBackgroundColor = R.color.dark_incoming_bubble,
            )
        }
        chatDarkTheme = ChatTheme(darkFlows) // создайте инстанс, переопределив точечно нужные элементы
    }

    /**
     * Пример стилизации оценки сообщения бота: блока в сообщении и `BottomSheet` комментария
     *
     * @param [accentColor] цвет линии над блоком, кнопок оценки, сохранённого комментария, текста
     * «Добавить комментарий», рамки поля комментария в фокусе
     * @param [textColor] цвет текста поля комментария
     * @param [disabledColor] цвет недоступной кнопки оценки и рамки поля комментария
     * @param [placeholderColor] цвет подсказки поля комментария
     * @param [inputBackgroundColor] цвет фона поля комментария
     */
    private fun createMessageFeedbackStyle(
        @ColorRes accentColor: Int,
        @ColorRes textColor: Int,
        @ColorRes disabledColor: Int,
        @ColorRes placeholderColor: Int,
        @ColorRes inputBackgroundColor: Int,
    ): MessageFeedbackStyle {
        val positiveIcon = edna.chatcenter.ui.R.drawable.ecc_message_feedback_positive
        val negativeIcon = edna.chatcenter.ui.R.drawable.ecc_message_feedback_negative

        return MessageFeedbackStyle(
            margin = SideSize(top = R.dimen.margin_8),
            padding = SideSize(top = R.dimen.margin_8),
            separatorColor = accentColor,
            positiveImage = ImagesChatStyle(imageResId = positiveIcon, tintColor = accentColor),
            negativeImage = ImagesChatStyle(imageResId = negativeIcon, tintColor = accentColor),
            positiveSelectedImage = ImagesChatStyle(
                imageResId = edna.chatcenter.ui.R.drawable.ecc_message_feedback_positive_selected,
                tintColor = accentColor,
            ),
            negativeSelectedImage = ImagesChatStyle(
                imageResId = edna.chatcenter.ui.R.drawable.ecc_message_feedback_negative_selected,
                tintColor = accentColor,
            ),
            positiveDisabledImage = ImagesChatStyle(imageResId = positiveIcon, tintColor = disabledColor),
            negativeDisabledImage = ImagesChatStyle(imageResId = negativeIcon, tintColor = disabledColor),
            commentInputColor = textColor,
            commentInputBackgroundColor = inputBackgroundColor,
            commentInputBorderColor = disabledColor,
            commentInputFocusBorderColor = accentColor,
            commentInputBorderRadius = R.dimen.margin_8,
            commentInputFont = ChatFontStyle(fontSize = R.dimen.text_size_16),
            commentInputPlaceholderColor = placeholderColor,
            commentColor = accentColor,
            commentFont = ChatFontStyle(fontSize = R.dimen.text_size_14),
            errorColor = R.color.white_color,
            errorBackgroundColor = R.color.log_error_color,
            errorBorderRadius = R.dimen.margin_8,
            errorFont = ChatFontStyle(fontSize = R.dimen.text_size_12),
            addCommentButton = TextButtonChatStyle(
                chatText = TextMessageStyle(
                    textColor = accentColor,
                    font = ChatFontStyle(fontSize = R.dimen.text_size_14),
                ),
            ),
        )
    }

    private fun initializeChatCenterUI(
        serverConfig: ServerConfig?,
        chatConfig: ChatConfig?,
        apiVersion: ChatApiVersion,
        onInitComplete: (isAsyncInit: Boolean) -> Unit,
    ) {
        isSdkInitializing = true

        initThemes()

        val loggerConfig = ChatLoggerConfig(
            applicationContext,
            logFileSize = 50,
            logInterceptor = object : ChatLoggerConfig.LogInterceptor {
                override fun addLogEvent(logLevel: ChatLogLevel, logText: String) {
                    coroutineScope.launch(Dispatchers.IO) {
                        val pattern = "yyyy-MM-dd HH:mm:ss.SSS"
                        val simpleDateFormat = SimpleDateFormat(pattern, Locale.getDefault())
                        val time = simpleDateFormat.format(Date(System.currentTimeMillis()))
                        LogViewModel.logsData.add(LogModel(time, logLevel, logText))
                    }
                }
            },
            shouldShowSendMenu = settings.showSendMenuOnShakeEnabled,
        )

        val server = serverConfig ?: try {
            serversProvider.getSelectedServer() ?: serversProvider.readServersFromFile().first()
        } catch (exc: Exception) {
            Toast.makeText(
                applicationContext,
                applicationContext.getString(R.string.no_servers),
                Toast.LENGTH_LONG
            ).show()

            isSdkInitializing = false
            return
        }

        val transportConfig = ChatTransportConfig(
            server.serverBaseUrl ?: "",
            server.threadsGateUrl ?: "",
            server.datastoreUrl ?: "",
            hashMapOf(),
            apiVersion = apiVersion
        )
        val certificates = server.trustedSSLCertificates?.map {
            ChatSSLCertificate(it)
        }?.toTypedArray() ?: arrayOf()
        val isReconnectEnabled = settings.webSocketReconnectEnabled
        val networkConfig = ChatNetworkConfig(
            HTTPConfig(),
            WSConfig(isReconnectEnabled = isReconnectEnabled, maxReconnectAttempts = 8),
            SSLPinningConfig(certificates, server.allowUntrustedSSLCertificate)
        )

        val isSearchEnabled = settings.searchEnabled
        val isLinkPreviewEnabled = settings.openGraphEnabled
        val isVoiceRecordingEnabled = settings.voiceMessagesEnabled
        val isKeepWebSocketActive = settings.keepWebSocketEnabled
        val isKeepWebSocketActiveDuringSession = settings.keepWebSocketDuringSessionEnabled

        chatConfig?.apply {
            searchEnabled = isSearchEnabled
            linkPreviewEnabled = isLinkPreviewEnabled
            voiceRecordingEnabled = isVoiceRecordingEnabled
            keepWebSocketActive = isKeepWebSocketActive
            keepSocketActiveDuringOperatorSession = isKeepWebSocketActiveDuringSession
        }

        val chatConf = chatConfig ?: ChatConfig(
            transportConfig,
            networkConfig,
            searchEnabled = isSearchEnabled,
            linkPreviewEnabled = isLinkPreviewEnabled,
            voiceRecordingEnabled = isVoiceRecordingEnabled,
            keepWebSocketActive = isKeepWebSocketActive,
            keepSocketActiveDuringOperatorSession = isKeepWebSocketActiveDuringSession,
            autoScrollToLatest = true
        ).apply {
            userInputEnabled = server.isInputEnabled
        }

        val needInitAsynchronously = settings.asyncInitEnabled
        chatCenterUI = ChatCenterUI(applicationContext, loggerConfig).apply {
            theme = chatLightTheme
            darkTheme = chatDarkTheme

            if (needInitAsynchronously) {
                val crashOnInitExceptionHandler = CoroutineExceptionHandler { _, throwable -> throw throwable }
                initAsync(
                    providerUid = server.threadsGateProviderUid ?: "",
                    appMarker = server.appMarker ?: "",
                    config = chatConf,
                    coroutineContext = Dispatchers.Main + crashOnInitExceptionHandler,
                    onInitComplete = {
                        isSdkInitializing = false
                        onInitComplete(true)
                    }
                )
            } else {
                init(
                    providerUid = server.threadsGateProviderUid ?: "",
                    appMarker = server.appMarker ?: "",
                    config = chatConf,
                )
                isSdkInitializing = false
                onInitComplete(false)
            }
        }
    }

    private fun setupAppDayNightMode() {
        val defaultMode = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            AppCompatDelegate.MODE_NIGHT_NO
        } else {
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }

        val dayNightMode = settings.appDayNightTheme(defaultMode)
        AppCompatDelegate.setDefaultNightMode(dayNightMode)

        if (defaultMode == dayNightMode) {
            settings.setAppDayNightTheme(dayNightMode)
        }
    }

    private fun startAppCenter() {
        if (edna.chatcenter.demo.BuildConfig.DEBUG.not()) {
            System.getenv("APP_CENTER_KEY")?.let { appCenterKey ->
                AppCenter.start(
                    this,
                    appCenterKey,
                    Analytics::class.java,
                    Crashes::class.java
                )
            }
        }
    }
}

const val ednaMockScheme = "http"
const val ednaMockHost = "localhost"
const val ednaMockPort = 8080
const val ednaMockUrl = "$ednaMockScheme://$ednaMockHost:$ednaMockPort/"
const val ednaMockThreadsGateUrl = "ws://$ednaMockHost:$ednaMockPort/gate/socket"
const val ednaMockThreadsGateProviderUid = "TEST_93jLrtnipZsfbTddRfEfbyfEe5LKKhTl"
const val ednaMockAllowUntrustedSSLCertificate = true
