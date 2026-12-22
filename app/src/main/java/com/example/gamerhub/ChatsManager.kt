
package com.example.gamerhub

// Android: интерфейс и обработка ввода.
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// Загрузка аватарок.
import com.bumptech.glide.Glide

// Firebase.
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

// Остальные библиотеки.
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Класс отвечает за поиск пользователей,
// создание чатов и работу с сообщениями.
class ChatsManager(
    private val activity: AppCompatActivity,
    private val openPage: (Int) -> Unit,
    private val openPublicProfile: (String, () -> Unit) -> Unit
) {

    private val db = FirebaseFirestore.getInstance()

    // Текущая переписка.
    private var currentChatId: String? = null
    private var currentChatUsername = ""
    private var currentChatAvatarUrl = ""

    // Слушатели Firestore.
    private var chatListener: ListenerRegistration? = null
    private var messagesListener: ListenerRegistration? = null

    // ---------------------------------------------------------
    // Настройки адаптивного поиска
    // ---------------------------------------------------------

    // Handler позволяет выполнять поиск с небольшой задержкой.
    private val searchHandler = Handler(Looper.getMainLooper())

    // Последний отложенный запрос.
    private var searchRunnable: Runnable? = null

    // Номер запроса для защиты от устаревших результатов.
    private var searchRequestVersion = 0

    // Кэш публичных профилей.
    private var cachedPublicProfiles: List<SearchUser>? = null

    // Информация о пользователе, необходимая для поиска.
    private data class SearchUser(
        val uid: String,
        val username: String,
        val tag: String,
        val avatarUrl: String
    )

    // Данные одной строки списка чатов.
    private data class ChatRowData(
        val chatId: String,
        val username: String,
        val avatarUrl: String,
        val lastMessage: String,
        val lastMessageAt: Timestamp?
    )

    // ---------------------------------------------------------
    // Настройка экранов
    // ---------------------------------------------------------

    fun setupPage(layoutId: Int, view: View) {

        // Если покинули экран чатов, отключаем его слушатель.
        if (layoutId != R.layout.screen_chats) {
            chatListener?.remove()
            chatListener = null
        }

        // Если покинули личную переписку, отключаем сообщения.
        if (layoutId != R.layout.screen_private_chat) {
            messagesListener?.remove()
            messagesListener = null
        }

        // Настраиваем нужный экран.
        when (layoutId) {

            R.layout.screen_chats -> {

                setupPlayerSearch(view)
                setupChatList(view)

                view.findViewById<View>(R.id.newChatButton)
                    ?.setOnClickListener {
                        openPage(R.layout.screen_new_chat)
                    }
            }

            R.layout.screen_new_chat -> {
                setupUserSearch(view)
            }

            R.layout.screen_private_chat -> {
                setupPrivateChat(view)
            }
        }
    }

    // ---------------------------------------------------------
    // Поиск пользователей на экране создания чата
    // ---------------------------------------------------------

    private fun setupUserSearch(view: View) {

        val searchInput =
            view.findViewById<EditText>(R.id.userSearchInput)

        val resultsContainer =
            view.findViewById<LinearLayout>(R.id.userResultsContainer)

        val statusText =
            view.findViewById<TextView>(R.id.searchUsersStatus)

        val currentUid =
            FirebaseAuth.getInstance().currentUser?.uid

        searchInput.addTextChangedListener(object : TextWatcher {

            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) {}

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {

                // Подготавливаем запрос.
                val query = s?.toString()
                    ?.trim()
                    ?.removePrefix("@")
                    ?.lowercase(Locale.ROOT)
                    .orEmpty()

                // Отменяем предыдущий отложенный поиск.
                searchRunnable?.let {
                    searchHandler.removeCallbacks(it)
                }

                // Увеличиваем номер запроса.
                searchRequestVersion++
                val requestVersion = searchRequestVersion

                // Убираем предыдущие результаты.
                resultsContainer.removeAllViews()

                if (query.isEmpty()) {
                    statusText.text = "Введи имя или тег игрока"
                    return
                }

                if (query.length < 2) {
                    statusText.text = "Введи ещё хотя бы один символ"
                    return
                }

                statusText.text = "Ищем пользователей..."

                // Создаём отложенный запрос.
                val runnable = Runnable {

                    loadPublicProfiles { users, error ->

                        // Не показываем результаты старого запроса.
                        if (requestVersion != searchRequestVersion) {
                            return@loadPublicProfiles
                        }

                        if (error != null) {
                            statusText.text =
                                "Не удалось загрузить пользователей"
                            return@loadPublicProfiles
                        }

                        // Фильтруем пользователей по нику и тегу.
                        val foundUsers = users
                            .filter { user ->

                                val normalizedTag = user.tag
                                    .removePrefix("@")
                                    .lowercase(Locale.ROOT)

                                user.uid != currentUid &&
                                        (
                                                user.username.lowercase(Locale.ROOT)
                                                    .contains(query) ||
                                                        normalizedTag.contains(query)
                                                )
                            }
                            .take(30)

                        resultsContainer.removeAllViews()

                        if (foundUsers.isEmpty()) {
                            statusText.text = "Пользователи не найдены"
                            return@loadPublicProfiles
                        }

                        statusText.text =
                            "Найдено: ${foundUsers.size}"

                        // Создаём отдельную строку для каждого пользователя.
                        foundUsers.forEach { user ->

                            addUserSearchItem(
                                container = resultsContainer,
                                user = user
                            ) {

                                createPrivateChat(
                                    user.uid,
                                    user.username,
                                    user.avatarUrl
                                )
                            }
                        }
                    }
                }

                // Запускаем поиск через 350 миллисекунд.
                searchRunnable = runnable
                searchHandler.postDelayed(runnable, 350)
            }

            override fun afterTextChanged(s: Editable?) {}
        })
    }

    // ---------------------------------------------------------
    // Поиск игроков на основном экране чатов
    // ---------------------------------------------------------

    private fun setupPlayerSearch(view: View) {

        val search =
            view.findViewById<EditText>(R.id.chatSearch)

        val results =
            view.findViewById<LinearLayout>(R.id.playerSearchResults)

        val currentUid =
            FirebaseAuth.getInstance().currentUser?.uid

        search.addTextChangedListener(object : TextWatcher {

            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) {}

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {

                val query = s?.toString()
                    ?.trim()
                    ?.removePrefix("@")
                    ?.lowercase(Locale.ROOT)
                    .orEmpty()

                // Отменяем предыдущий поиск.
                searchRunnable?.let {
                    searchHandler.removeCallbacks(it)
                }

                searchRequestVersion++
                val requestVersion = searchRequestVersion

                results.removeAllViews()

                if (query.isEmpty()) {
                    results.visibility = View.GONE
                    return
                }

                results.visibility = View.VISIBLE

                if (query.length < 2) {

                    results.addView(TextView(activity).apply {
                        text = "Введи ещё хотя бы один символ"
                        setTextColor(Color.LTGRAY)
                        setPadding(
                            dp(12),
                            dp(12),
                            dp(12),
                            dp(12)
                        )
                    })

                    return
                }

                val runnable = Runnable {

                    loadPublicProfiles { users, error ->

                        if (requestVersion != searchRequestVersion) {
                            return@loadPublicProfiles
                        }

                        results.removeAllViews()

                        if (error != null) {

                            results.addView(TextView(activity).apply {
                                text = "Не удалось загрузить игроков"
                                setTextColor(Color.LTGRAY)
                                setPadding(
                                    dp(12),
                                    dp(14),
                                    dp(12),
                                    dp(14)
                                )
                            })

                            return@loadPublicProfiles
                        }

                        val foundUsers = users
                            .filter { user ->

                                val normalizedTag = user.tag
                                    .removePrefix("@")
                                    .lowercase(Locale.ROOT)

                                user.uid != currentUid &&
                                        (
                                                user.username.lowercase(Locale.ROOT)
                                                    .contains(query) ||
                                                        normalizedTag.contains(query)
                                                )
                            }
                            .take(20)

                        if (foundUsers.isEmpty()) {

                            results.addView(TextView(activity).apply {
                                text = "Игроки не найдены"
                                setTextColor(Color.LTGRAY)
                                setPadding(
                                    dp(12),
                                    dp(14),
                                    dp(12),
                                    dp(14)
                                )
                            })

                            return@loadPublicProfiles
                        }

                        foundUsers.forEach { user ->

                            addUserSearchItem(
                                container = results,
                                user = user
                            ) {

                                createPrivateChat(
                                    user.uid,
                                    user.username,
                                    user.avatarUrl
                                )
                            }
                        }
                    }
                }

                searchRunnable = runnable
                searchHandler.postDelayed(runnable, 350)
            }

            override fun afterTextChanged(s: Editable?) {}
        })
    }

    // ---------------------------------------------------------
    // Загрузка публичных профилей
    // ---------------------------------------------------------

    private fun loadPublicProfiles(
        onResult: (List<SearchUser>, Exception?) -> Unit
    ) {

        // Если профили уже загружались, используем кэш.
        cachedPublicProfiles?.let { cached ->
            onResult(cached, null)
            return
        }

        db.collection("publicProfiles")
            .get()
            .addOnSuccessListener { snapshot ->

                val users = snapshot.documents.mapNotNull { document ->

                    val uid =
                        document.getString("uid") ?: document.id

                    val username =
                        document.getString("username")
                            ?: return@mapNotNull null

                    val tag =
                        document.getString("tag")
                            ?: document.getString("usernameTag")
                            ?: ""

                    val avatarUrl =
                        document.getString("avatarUrl").orEmpty()

                    SearchUser(
                        uid = uid,
                        username = username,
                        tag = tag,
                        avatarUrl = avatarUrl
                    )
                }

                cachedPublicProfiles = users

                onResult(users, null)
            }
            .addOnFailureListener { error ->
                onResult(emptyList(), error)
            }
    }

    // ---------------------------------------------------------
    // Отображение найденного пользователя
    // ---------------------------------------------------------

    private fun addUserSearchItem(
        container: LinearLayout,
        user: SearchUser,
        onClick: () -> Unit
    ) {

        // Вся строка результата.
        val row = LinearLayout(activity).apply {

            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL

            setPadding(
                dp(12),
                dp(10),
                dp(12),
                dp(10)
            )

            background = roundedBackground(
                Color.rgb(26, 26, 32),
                14
            )

            isClickable = true
            isFocusable = true
        }

        // Аватар пользователя.
        val avatar = ImageView(activity).apply {

            scaleType = ImageView.ScaleType.CENTER_CROP

            background = roundedBackground(
                Color.rgb(48, 38, 62),
                50
            )

            clipToOutline = true
        }

        // Загружаем настоящее изображение, если ссылка существует.
        if (
            user.avatarUrl.startsWith("http://") ||
            user.avatarUrl.startsWith("https://")
        ) {

            Glide.with(avatar)
                .load(user.avatarUrl)
                .placeholder(R.drawable.ic_launcher_foreground)
                .error(R.drawable.ic_launcher_foreground)
                .circleCrop()
                .into(avatar)

        } else {

            avatar.setImageResource(
                R.drawable.ic_launcher_foreground
            )
        }

        row.addView(
            avatar,
            LinearLayout.LayoutParams(
                dp(48),
                dp(48)
            )
        )

        // Контейнер имени и тега.
        val textColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Ник пользователя.
        val username = TextView(activity).apply {

            text = user.username
            textSize = 15f

            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)

            maxLines = 1
        }

        // Тег пользователя.
        val tag = TextView(activity).apply {

            text = if (user.tag.isNotBlank()) {

                if (user.tag.startsWith("@")) {
                    user.tag
                } else {
                    "@${user.tag}"
                }

            } else {
                "Игрок GamerHub"
            }

            textSize = 12f
            setTextColor(Color.rgb(150, 145, 160))

            maxLines = 1
        }

        textColumn.addView(username)
        textColumn.addView(tag)

        val textParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ).apply {
            marginStart = dp(12)
        }

        row.addView(textColumn, textParams)

        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(8)
        }

        container.addView(row, rowParams)

        // Нажатие на строку открывает или создаёт личный чат.
        row.setOnClickListener {
            onClick()
        }
    }

    // ---------------------------------------------------------
    // Создание или открытие личного чата
    // ---------------------------------------------------------

    private fun createPrivateChat(
        otherUid: String,
        otherUsername: String,
        otherAvatarUrl: String = ""
    ) {

        val currentUser =
            FirebaseAuth.getInstance().currentUser

        if (currentUser == null) {

            Toast.makeText(
                activity,
                "Сначала войди в аккаунт",
                Toast.LENGTH_SHORT
            ).show()

            return
        }

        if (currentUser.uid == otherUid) {

            Toast.makeText(
                activity,
                "Нельзя создать чат с самим собой",
                Toast.LENGTH_SHORT
            ).show()

            return
        }

        // Проверяем, существует ли уже переписка.
        db.collection("chats")
            .whereArrayContains("participants", currentUser.uid)
            .get()
            .addOnSuccessListener { snapshot ->

                val existingChat = snapshot.documents.firstOrNull { document ->

                    val participants =
                        document.get("participants") as? List<*>

                    participants?.contains(otherUid) == true
                }

                if (existingChat != null) {

                    // Если чат уже существует, открываем его.
                    openPrivateChat(
                        existingChat.id,
                        otherUsername,
                        otherAvatarUrl
                    )

                } else {

                    // Создаём отсортированный список участников.
                    val participants =
                        listOf(currentUser.uid, otherUid).sorted()

                    val chatId =
                        "${participants[0]}_${participants[1]}"

                    val chatData = hashMapOf(
                        "chatId" to chatId,
                        "participants" to participants,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "lastMessage" to "",
                        "lastMessageAt" to FieldValue.serverTimestamp()
                    )

                    db.collection("chats")
                        .document(chatId)
                        .set(chatData)
                        .addOnSuccessListener {

                            openPrivateChat(
                                chatId,
                                otherUsername,
                                otherAvatarUrl
                            )
                        }
                        .addOnFailureListener { error ->

                            Toast.makeText(
                                activity,
                                "Не удалось создать чат: ${error.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                }
            }
            .addOnFailureListener { error ->

                Toast.makeText(
                    activity,
                    "Не удалось загрузить чаты: ${error.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    // Сохраняет данные чата и открывает переписку.
    private fun openPrivateChat(
        chatId: String,
        username: String,
        avatarUrl: String = ""
    ) {

        currentChatId = chatId
        currentChatUsername = username
        currentChatAvatarUrl = avatarUrl

        openPage(R.layout.screen_private_chat)
    }

    // ---------------------------------------------------------
    // Загрузка списка переписок
    // ---------------------------------------------------------

    private fun setupChatList(view: View) {

        val container =
            view.findViewById<LinearLayout>(R.id.chatsListContainer)

        val emptyText =
            view.findViewById<TextView>(R.id.chatsEmptyText)

        chatListener?.remove()
        chatListener = null

        val uid =
            FirebaseAuth.getInstance().currentUser?.uid

        if (uid == null) {

            emptyText.text =
                "Войди в аккаунт, чтобы увидеть чаты"

            emptyText.visibility = View.VISIBLE

            return
        }

        emptyText.text = "Загружаем чаты..."
        emptyText.visibility = View.VISIBLE

        // Подписываемся на изменения списка переписок.
        chatListener = db.collection("chats")
            .whereArrayContains("participants", uid)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {

                    android.util.Log.e(
                        "GamerHubChats",
                        "Ошибка списка чатов: ${error.message}",
                        error
                    )

                    emptyText.text =
                        "Ошибка Firestore: ${error.code}\n${error.message}"

                    emptyText.visibility = View.VISIBLE

                    return@addSnapshotListener
                }

                if (snapshot == null) {

                    emptyText.text = "Ожидание данных чатов..."
                    emptyText.visibility = View.VISIBLE

                    return@addSnapshotListener
                }

                // Сортируем чаты от новых к старым.
                val documents = snapshot.documents.sortedByDescending {
                    it.getTimestamp("lastMessageAt")
                        ?.toDate()?.time ?: 0L
                }

                container.removeAllViews()

                if (documents.isEmpty()) {

                    emptyText.text =
                        "У тебя пока нет чатов.\nНажми +, чтобы найти игрока."

                    emptyText.visibility = View.VISIBLE

                    return@addSnapshotListener
                }

                emptyText.visibility = View.GONE

                // Подготавливаем данные строк чатов.
                val rows =
                    arrayOfNulls<ChatRowData>(documents.size)

                var remaining = documents.size

                documents.forEachIndexed { index, document ->

                    val participants =
                        document.get("participants") as? List<*>

                    val otherUid = participants
                        ?.filterIsInstance<String>()
                        ?.firstOrNull { it != uid }

                    if (otherUid == null) {

                        remaining--

                        if (remaining == 0) {
                            renderChatRows(container, rows)
                        }

                        return@forEachIndexed
                    }

                    // Загружаем публичный профиль собеседника.
                    db.collection("publicProfiles")
                        .document(otherUid)
                        .get()
                        .addOnSuccessListener { profile ->

                            rows[index] = ChatRowData(
                                chatId = document.id,

                                username =
                                    profile.getString("username")
                                        ?: "Игрок",

                                avatarUrl =
                                    profile.getString("avatarUrl")
                                        .orEmpty(),

                                lastMessage =
                                    document.getString("lastMessage")
                                        ?: "Начните общение!",

                                lastMessageAt =
                                    document.getTimestamp("lastMessageAt")
                            )

                            remaining--

                            if (remaining == 0) {
                                renderChatRows(container, rows)
                            }
                        }
                        .addOnFailureListener { profileError ->

                            android.util.Log.e(
                                "GamerHubChats",
                                "Не удалось загрузить профиль $otherUid: ${profileError.message}",
                                profileError
                            )

                            // Даже если профиль недоступен,
                            // сам чат всё равно показываем.
                            rows[index] = ChatRowData(
                                chatId = document.id,
                                username = "Игрок",
                                avatarUrl = "",
                                lastMessage =
                                    document.getString("lastMessage")
                                        ?: "Начните общение!",
                                lastMessageAt =
                                    document.getTimestamp("lastMessageAt")
                            )

                            remaining--

                            if (remaining == 0) {
                                renderChatRows(container, rows)
                            }
                        }
                }
            }
    }

    // ---------------------------------------------------------
    // Отображение списка переписок
    // ---------------------------------------------------------

    private fun renderChatRows(
        container: LinearLayout,
        rows: Array<ChatRowData?>
    ) {

        container.removeAllViews()

        rows.filterNotNull().forEach { chat ->

            val row = LinearLayout(activity).apply {

                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL

                setPadding(
                    dp(12),
                    dp(12),
                    dp(12),
                    dp(12)
                )

                background = roundedBackground(
                    Color.rgb(26, 26, 32),
                    14
                )

                isClickable = true
                isFocusable = true
            }

            // Аватар собеседника.
            val avatar = ImageView(activity).apply {

                scaleType = ImageView.ScaleType.CENTER_CROP

                background = roundedBackground(
                    Color.rgb(48, 38, 62),
                    25
                )

                clipToOutline = true
            }

            if (
                chat.avatarUrl.startsWith("http://") ||
                chat.avatarUrl.startsWith("https://")
            ) {

                Glide.with(avatar)
                    .load(chat.avatarUrl)
                    .placeholder(R.drawable.ic_launcher_foreground)
                    .error(R.drawable.ic_launcher_foreground)
                    .circleCrop()
                    .into(avatar)

            } else {

                avatar.setImageResource(
                    R.drawable.ic_launcher_foreground
                )
            }

            row.addView(
                avatar,
                LinearLayout.LayoutParams(
                    dp(50),
                    dp(50)
                )
            )

            // Имя и последнее сообщение.
            val textColumn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }

            val name = TextView(activity).apply {

                text = chat.username
                textSize = 15f

                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)

                maxLines = 1
            }

            val lastMessage = TextView(activity).apply {

                text = chat.lastMessage.ifBlank {
                    "Начните общение!"
                }

                textSize = 13f
                setTextColor(Color.rgb(146, 146, 157))

                maxLines = 1

                ellipsize =
                    android.text.TextUtils.TruncateAt.END
            }

            textColumn.addView(name)
            textColumn.addView(lastMessage)

            val textParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = dp(12)
            }

            row.addView(textColumn, textParams)

            // Время последнего сообщения.
            val time = TextView(activity).apply {

                text = formatTime(chat.lastMessageAt)
                textSize = 11f

                setTextColor(Color.rgb(119, 119, 128))
            }

            val timeParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }

            row.addView(time, timeParams)

            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }

            container.addView(row, rowParams)

            // Открываем выбранную переписку.
            row.setOnClickListener {

                currentChatId = chat.chatId
                currentChatUsername = chat.username
                currentChatAvatarUrl = chat.avatarUrl

                openPage(R.layout.screen_private_chat)
            }
        }
    }

    // ---------------------------------------------------------
    // Личная переписка
    // ---------------------------------------------------------

    private fun setupPrivateChat(view: View) {

        val chatId = currentChatId ?: run {

            Toast.makeText(
                activity,
                "Не удалось открыть чат",
                Toast.LENGTH_SHORT
            ).show()

            openPage(R.layout.screen_chats)

            return
        }

        val title =
            view.findViewById<TextView>(R.id.chatTitle)

        val backButton =
            view.findViewById<TextView>(R.id.backButton)

        val input =
            view.findViewById<EditText>(R.id.messageInput)

        val sendButton =
            view.findViewById<TextView>(R.id.sendButton)

        val messagesContainer =
            view.findViewById<LinearLayout>(R.id.messagesContainer)

        val messagesScroll =
            view.findViewById<ScrollView>(R.id.messagesScroll)

        title.text = currentChatUsername

        val avatar =
            view.findViewById<ImageView>(R.id.chatAvatar)

        // Открытие публичного профиля собеседника.
        val openChatProfile = {

            val currentUid =
                FirebaseAuth.getInstance().currentUser?.uid

            if (currentUid == null) {

                Toast.makeText(
                    activity,
                    "Сначала войди в аккаунт",
                    Toast.LENGTH_SHORT
                ).show()

            } else {

                db.collection("chats")
                    .document(chatId)
                    .get()
                    .addOnSuccessListener { document ->

                        val participants =
                            document.get("participants") as? List<*>

                        val otherUid = participants
                            ?.filterIsInstance<String>()
                            ?.firstOrNull { it != currentUid }

                        if (!otherUid.isNullOrBlank()) {

                            openPublicProfile(otherUid) {

                                openPage(
                                    R.layout.screen_private_chat
                                )
                            }

                        } else {

                            Toast.makeText(
                                activity,
                                "Не удалось найти профиль собеседника",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .addOnFailureListener {

                        Toast.makeText(
                            activity,
                            "Не удалось открыть профиль",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
            }
        }

        // Нажатие на аватар или ник открывает профиль.
        avatar.setOnClickListener {
            openChatProfile()
        }

        title.setOnClickListener {
            openChatProfile()
        }

        // Загружаем аватар собеседника.
        if (
            currentChatAvatarUrl.startsWith("http://") ||
            currentChatAvatarUrl.startsWith("https://")
        ) {

            Glide.with(avatar)
                .load(currentChatAvatarUrl)
                .placeholder(R.drawable.ic_launcher_foreground)
                .error(R.drawable.ic_launcher_foreground)
                .circleCrop()
                .into(avatar)

        } else {

            avatar.setImageResource(
                R.drawable.ic_launcher_foreground
            )
        }

        backButton.setOnClickListener {
            openPage(R.layout.screen_chats)
        }

        // -----------------------------------------------------
        // Отправка сообщения
        // -----------------------------------------------------

        fun sendMessage() {

            val text = input.text.toString().trim()

            if (text.isEmpty()) return

            val uid =
                FirebaseAuth.getInstance().currentUser?.uid

            if (uid == null) {

                Toast.makeText(
                    activity,
                    "Сначала войди в аккаунт",
                    Toast.LENGTH_SHORT
                ).show()

                return
            }

            val chatRef =
                db.collection("chats").document(chatId)

            val messageRef =
                chatRef.collection("messages").document()

            val message = hashMapOf(
                "senderId" to uid,
                "text" to text,
                "createdAt" to FieldValue.serverTimestamp(),
                "readBy" to listOf(uid)
            )

            sendButton.isEnabled = false

            messageRef.set(message)
                .addOnSuccessListener {

                    chatRef.update(
                        mapOf(
                            "lastMessage" to text,
                            "lastMessageAt" to FieldValue.serverTimestamp()
                        )
                    ).addOnFailureListener { error ->

                        Toast.makeText(
                            activity,
                            "Сообщение отправлено, но превью чата не обновилось: ${error.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }

                    input.text.clear()
                    sendButton.isEnabled = true
                }
                .addOnFailureListener { error ->

                    sendButton.isEnabled = true

                    Toast.makeText(
                        activity,
                        "Не удалось отправить сообщение: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
        }

        sendButton.setOnClickListener {
            sendMessage()
        }

        // Отправка по кнопке Send или Enter.
        input.setOnEditorActionListener { _, actionId, event ->

            val sendAction =
                actionId == EditorInfo.IME_ACTION_SEND

            val enterPressed =
                event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                        event.action == KeyEvent.ACTION_UP &&
                        !event.isShiftPressed

            if (sendAction || enterPressed) {

                sendMessage()

                true

            } else {

                false
            }
        }

        // -----------------------------------------------------
        // Получение сообщений в реальном времени
        // -----------------------------------------------------

        messagesListener?.remove()

        messagesListener = db.collection("chats")
            .document(chatId)
            .collection("messages")
            .orderBy("createdAt")
            .addSnapshotListener { snapshot, error ->

                if (error != null) {

                    Toast.makeText(
                        activity,
                        "Не удалось загрузить сообщения: ${error.message}",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@addSnapshotListener
                }

                if (snapshot == null) {
                    return@addSnapshotListener
                }

                messagesContainer.removeAllViews()

                val currentUid =
                    FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

                snapshot.documents.forEach { document ->

                    val senderId =
                        document.getString("senderId").orEmpty()

                    val text =
                        document.getString("text")
                            ?: return@forEach

                    val isMine = senderId == currentUid

                    val readBy =
                        (document.get("readBy") as? List<*>)
                            ?.filterIsInstance<String>()
                            ?: emptyList()

                    // Помечаем входящее сообщение прочитанным.
                    if (
                        !isMine &&
                        currentUid.isNotEmpty() &&
                        currentUid !in readBy
                    ) {

                        document.reference.update(
                            "readBy",
                            FieldValue.arrayUnion(currentUid)
                        )
                    }

                    // Проверяем, прочитал ли собеседник наше сообщение.
                    val isReadByRecipient =
                        isMine && readBy.any {
                            it != senderId
                        }

                    val timestamp =
                        document.getTimestamp("createdAt")

                    val timeText = timestamp?.toDate()?.let {

                        SimpleDateFormat(
                            "HH:mm",
                            Locale.getDefault()
                        ).format(it)

                    } ?: ""

                    // Контейнер сообщения.
                    val wrapper = LinearLayout(activity).apply {

                        orientation = LinearLayout.HORIZONTAL

                        gravity = if (isMine) {
                            Gravity.END
                        } else {
                            Gravity.START
                        }
                    }

                    // Фон сообщения.
                    val bubble = LinearLayout(activity).apply {

                        orientation = LinearLayout.VERTICAL

                        setPadding(
                            dp(14),
                            dp(10),
                            dp(14),
                            dp(8)
                        )

                        background = roundedBackground(
                            if (isMine) {
                                Color.rgb(112, 58, 180)
                            } else {
                                Color.rgb(40, 40, 48)
                            },
                            16
                        )
                    }

                    // Текст сообщения.
                    val messageText = TextView(activity).apply {

                        this.text = text
                        textSize = 15f

                        setTextColor(Color.WHITE)
                    }

                    // Время и статус прочтения.
                    val metadata = TextView(activity).apply {

                        val status = if (isMine) {

                            if (isReadByRecipient) {
                                "✓✓"
                            } else {
                                "✓"
                            }

                        } else {
                            ""
                        }

                        this.text = listOf(
                            timeText,
                            status
                        )
                            .filter { it.isNotEmpty() }
                            .joinToString("  ")

                        textSize = 11f

                        setTextColor(
                            Color.rgb(210, 195, 230)
                        )

                        gravity = Gravity.END
                    }

                    bubble.addView(messageText)
                    bubble.addView(metadata)

                    val bubbleParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {

                        bottomMargin = dp(8)
                        marginStart = dp(36)
                        marginEnd = dp(36)
                    }

                    wrapper.addView(bubble, bubbleParams)

                    messagesContainer.addView(
                        wrapper,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }

                // После загрузки прокручиваем переписку вниз.
                messagesScroll.post {
                    messagesScroll.fullScroll(View.FOCUS_DOWN)
                }
            }
    }

    // ---------------------------------------------------------
    // Вспомогательные функции
    // ---------------------------------------------------------

    // Создаёт фон с закруглёнными углами.
    private fun roundedBackground(
        color: Int,
        radiusDp: Int
    ): GradientDrawable {

        return GradientDrawable().apply {

            setColor(color)

            cornerRadius =
                dp(radiusDp).toFloat()
        }
    }

    // Переводит dp в пиксели.
    private fun dp(value: Int): Int {

        return (
                value *
                        activity.resources.displayMetrics.density
                ).toInt()
    }

    // Форматирует время последнего сообщения.
    private fun formatTime(
        timestamp: Timestamp?
    ): String {

        if (timestamp == null) return ""

        val date = timestamp.toDate()

        val today = SimpleDateFormat(
            "yyyyMMdd",
            Locale.getDefault()
        ).format(Date())

        val messageDay = SimpleDateFormat(
            "yyyyMMdd",
            Locale.getDefault()
        ).format(date)

        val pattern =
            if (today == messageDay) {
                "HH:mm"
            } else {
                "dd.MM"
            }

        return SimpleDateFormat(
            pattern,
            Locale.getDefault()
        ).format(date)
    }
}
