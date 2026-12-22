
package com.example.gamerhub

// Цвета и оформление элементов интерфейса.
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

// Отслеживание изменений текста в строке поиска.
import android.text.Editable
import android.text.TextWatcher

// Инструменты для размещения элементов интерфейса.
import android.view.Gravity
import android.view.View
import android.view.ViewGroup

// Элементы интерфейса Android.
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// Позволяет запускать корутины, связанные с жизненным циклом Activity.
import androidx.lifecycle.lifecycleScope

// RecyclerView используется для отображения списка игр в две колонки.
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

// Glide загружает изображения аватарок из интернета.
import com.bumptech.glide.Glide

// Firebase: получение текущего пользователя и работа с базой данных.
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

// Корутины: отмена задач, работа в фоновом режиме и задержка поиска.
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Менеджер глобального поиска GamerHub.
 *
 * Отвечает за поиск сразу в трёх категориях:
 * 1. Игры.
 * 2. Публикации.
 * 3. Публичные профили игроков.
 *
 * Сам интерфейс поиска находится в screen_search.xml,
 * а этот класс подключает элементы разметки и управляет их работой.
 */
class GlobalSearchManager(

    // Главная Activity приложения. Через неё получаем ресурсы,
    // запускаем корутины и создаём элементы интерфейса.
    private val activity: MainActivity,

    // Репозиторий игр. Используется для загрузки игр из Firebase
    // или локальной базы Room.
    private val repository: GameRepository,

    // Функция, которая вызывается при нажатии на найденную игру.
    private val onGameClick: (Game) -> Unit,

    // Функция, которая вызывается при нажатии на публикацию.
    private val onPostClick: (Post) -> Unit,

    // Функция, которая вызывается при нажатии на профиль игрока.
    // В неё передаётся UID пользователя.
    private val onPlayerClick: (String) -> Unit

) {

    // Получаем экземпляр Firestore для загрузки публикаций и профилей.
    private val db = FirebaseFirestore.getInstance()

    // Кэш найденных игр.
    // После первой загрузки данные сохраняются здесь,
    // чтобы не обращаться к базе повторно при каждом поиске.
    private var games: List<Game> = emptyList()

    // Кэш публикаций.
    private var posts: List<Post> = emptyList()

    // Кэш публичных профилей игроков.
    private var players: List<Player> = emptyList()

    // Флаги показывают, были ли уже загружены соответствующие данные.
    // Это помогает избежать повторных запросов к Firebase.
    private var gamesLoaded = false
    private var postsLoaded = false
    private var playersLoaded = false

    // Ссылка на текущую задачу поиска.
    // Нужна для отмены предыдущего поиска, если пользователь продолжает вводить текст.
    private var searchJob: Job? = null

    // Номер версии текущего поиска.
    // Помогает не показывать результаты старого запроса,
    // если пользователь уже ввёл новый текст.
    private var version = 0

    // По умолчанию выбрана вкладка «Все».
    private var selectedTab = TAB_ALL

    // Поле ввода поискового запроса.
    private lateinit var input: EditText

    // Текстовое поле для сообщений:
    // «Ищем...», «Ничего не найдено» и количества результатов.
    private lateinit var status: TextView

    // Контейнеры отдельных разделов результатов.
    private lateinit var gamesSection: View
    private lateinit var postsSection: View
    private lateinit var playersSection: View

    // RecyclerView для отображения найденных игр.
    private lateinit var gamesList: RecyclerView

    // Контейнеры для найденных публикаций и игроков.
    private lateinit var postsList: LinearLayout
    private lateinit var playersList: LinearLayout

    // Кнопки переключения категорий поиска.
    private lateinit var tabAll: TextView
    private lateinit var tabGames: TextView
    private lateinit var tabPosts: TextView
    private lateinit var tabPlayers: TextView

    /**
     * Внутренняя модель игрока для отображения результатов поиска.
     *
     * Она содержит только те данные профиля,
     * которые необходимы для показа карточки игрока.
     */
    private data class Player(
        val uid: String,       // Уникальный идентификатор пользователя Firebase.
        val username: String,  // Отображаемое имя игрока.
        val tag: String,       // Тег игрока, например @player_one.
        val avatarUrl: String  // Ссылка на изображение аватарки.
    )

    /**
     * Настраивает страницу глобального поиска.
     *
     * Метод получает элементы из XML-разметки,
     * устанавливает обработчики нажатий и запускает загрузку игр.
     *
     * @param view Корневой View страницы поиска.
     */
    fun setup(view: View) {

        // Находим элементы интерфейса по их ID из screen_search.xml.
        input = view.findViewById(R.id.searchGlobalInput)
        status = view.findViewById(R.id.searchStatus)

        // Находим контейнеры трёх категорий результатов.
        gamesSection = view.findViewById(R.id.searchGamesSection)
        postsSection = view.findViewById(R.id.searchPostsSection)
        playersSection = view.findViewById(R.id.searchPlayersSection)

        // Получаем списки, в которые будут добавляться результаты.
        gamesList = view.findViewById(R.id.searchGamesRecyclerView)
        postsList = view.findViewById(R.id.searchPostsContainer)
        playersList = view.findViewById(R.id.searchPlayersContainer)

        // Получаем кнопки переключения вкладок.
        tabAll = view.findViewById(R.id.searchTabAll)
        tabGames = view.findViewById(R.id.searchTabGames)
        tabPosts = view.findViewById(R.id.searchTabPosts)
        tabPlayers = view.findViewById(R.id.searchTabPlayers)

        // Настраиваем отображение игр в две колонки.
        gamesList.layoutManager = GridLayoutManager(activity, 2)

        // Отключаем отдельную прокрутку RecyclerView,
        // чтобы список игр прокручивался вместе со всей страницей.
        gamesList.isNestedScrollingEnabled = false

        // Связываем каждую вкладку с соответствующим типом поиска.
        listOf(
            tabAll to TAB_ALL,
            tabGames to TAB_GAMES,
            tabPosts to TAB_POSTS,
            tabPlayers to TAB_PLAYERS
        ).forEach { (tab, type) ->

            // При нажатии запоминаем выбранную категорию.
            tab.setOnClickListener {
                selectedTab = type

                // Обновляем внешний вид вкладок.
                updateTabs()

                // Повторяем поиск с текущим текстом,
                // но уже с учётом выбранной категории.
                search(input.text.toString())
            }
        }

        // Сразу выделяем активную вкладку «Все».
        updateTabs()

        // Получаем кнопку очистки поисковой строки.
        val clear = view.findViewById<ImageView>(R.id.clearGlobalSearchButton)

        // Подписываемся на изменения текста в поисковом поле.
        input.addTextChangedListener(object : TextWatcher {

            // Этот метод вызывается перед изменением текста.
            // Дополнительные действия здесь не требуются.
            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) = Unit

            // Этот метод вызывается после изменения текста.
            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {

                // Показываем кнопку очистки, если строка не пустая.
                // Если текста нет, скрываем кнопку.
                clear.visibility = if (s.isNullOrBlank()) {
                    View.GONE
                } else {
                    View.VISIBLE
                }

                // Запускаем поиск с новым текстом.
                search(s?.toString().orEmpty())
            }

            // Вызывается после завершения изменения текста.
            // Здесь дополнительная обработка не нужна.
            override fun afterTextChanged(s: Editable?) = Unit
        })

        // При нажатии на крестик полностью очищаем строку поиска.
        // TextWatcher автоматически запустит поиск с пустым запросом.
        clear.setOnClickListener {
            input.text.clear()
        }

        // Показываем подсказку пользователю.
        status.text = "Введи название игры, статьи или игрока"
        status.visibility = View.VISIBLE

        // Пока поиск не выполняется, скрываем все разделы результатов.
        hideSections()

        // Загружаем игры в корутине, связанной с жизненным циклом Activity.
        activity.lifecycleScope.launch {

            // Загружаем список игр.
            loadGames()

            // Если пользователь ещё ничего не ввёл,
            // показываем популярные игры.
            if (input.text.isNullOrBlank()) {
                showPopularGames()
            }
        }
    }

    /**
     * Обновляет внешний вид вкладок поиска.
     *
     * Активная вкладка получает специальный фон и белый текст.
     * Неактивные вкладки отображаются с обычным фоном и серым текстом.
     */
    private fun updateTabs() {

        // Перебираем все вкладки и сравниваем их тип
        // с текущим значением selectedTab.
        listOf(
            tabAll to TAB_ALL,
            tabGames to TAB_GAMES,
            tabPosts to TAB_POSTS,
            tabPlayers to TAB_PLAYERS
        ).forEach { (tab, type) ->

            // Проверяем, является ли вкладка активной.
            val active = selectedTab == type

            // Устанавливаем фон в зависимости от состояния вкладки.
            tab.setBackgroundResource(
                if (active) {
                    R.drawable.bg_category_active
                } else {
                    R.drawable.bg_category
                }
            )

            // Активная вкладка получает белый текст,
            // остальные — светло-серый.
            tab.setTextColor(
                if (active) Color.WHITE else Color.LTGRAY
            )
        }
    }

    /**
     * Выполняет глобальный поиск по введённому тексту.
     *
     * Сначала отменяет предыдущий поиск, затем ждёт 300 миллисекунд.
     * Такая задержка называется debounce: она не позволяет запускать
     * полноценный поиск после каждого отдельного нажатия клавиши.
     *
     * @param raw Исходный текст из поисковой строки.
     */
    private fun search(raw: String) {

        // Убираем пробелы в начале и конце поискового запроса.
        val query = raw.trim()

        // Если предыдущий поиск ещё выполняется, отменяем его.
        searchJob?.cancel()

        // Увеличиваем номер версии поиска.
        version++

        // Запоминаем версию именно этого запроса.
        val currentVersion = version

        // Если строка пустая, искать ничего не нужно.
        if (query.isBlank()) {

            // Скрываем результаты предыдущего поиска.
            hideSections()

            // Возвращаем исходную подсказку.
            status.text = "Введи название игры, статьи или игрока"
            status.visibility = View.VISIBLE

            // На вкладках «Все» и «Игры» показываем популярные игры.
            if (selectedTab == TAB_ALL || selectedTab == TAB_GAMES) {

                // Если игры уже загружены, используем готовый кэш.
                if (gamesLoaded) {
                    showPopularGames()
                } else {

                    // Иначе сначала загружаем игры,
                    // а затем показываем популярные.
                    activity.lifecycleScope.launch {
                        loadGames()
                        showPopularGames()
                    }
                }
            }

            // Завершаем метод: пустой запрос дальше не обрабатываем.
            return
        }

        // Скрываем предыдущие результаты перед новым поиском.
        hideSections()

        // Показываем статус поиска.
        status.visibility = View.VISIBLE
        status.text = "Ищем..."

        // Запускаем поиск в корутине.
        searchJob = activity.lifecycleScope.launch {

            // Ждём 300 мс.
            // Если за это время появится новый ввод,
            // предыдущая корутина будет отменена.
            delay(300)

            try {

                // Загружаем данные всех трёх категорий.
                // Если они уже загружены, используются сохранённые списки.
                loadAll()

                // Ищем совпадения среди игр.
                // Dispatchers.Default предназначен для вычислений
                // и обработки коллекций, чтобы не нагружать главный поток.
                val gameMatches = withContext(Dispatchers.Default) {
                    games.filter { game ->

                        // Проверяем название, жанр и описание игры.
                        listOf(
                            game.title,
                            game.genre,
                            game.description
                        ).any { field ->

                            // Поиск не зависит от регистра букв.
                            field.contains(query, ignoreCase = true)
                        }
                    }.take(30) // Показываем не более 30 результатов.
                }

                // Ищем совпадения среди публикаций.
                val postMatches = withContext(Dispatchers.Default) {
                    posts.filter { post ->

                        // Собираем поля публикации,
                        // в которых пользователь может искать текст.
                        val fields = listOf(
                            post.title,
                            post.content,
                            post.game,
                            post.postType,
                            post.authorName
                        ) + post.gameTags + post.topicTags + post.tags

                        // Проверяем, есть ли запрос хотя бы в одном поле.
                        fields.any {
                            it.contains(query, ignoreCase = true)
                        }
                    }.take(30)
                }

                // Ищем игроков по имени или тегу.
                val playerMatches = withContext(Dispatchers.Default) {
                    players.filter { player ->

                        // Проверяем имя пользователя.
                        // Для тега предварительно удаляем символ @,
                        // чтобы можно было искать как с ним, так и без него.
                        player.username.contains(query, ignoreCase = true) ||
                                player.tag.removePrefix("@")
                                    .contains(query, ignoreCase = true)
                    }.take(30)
                }

                // Проверяем, не появился ли за время поиска новый запрос.
                // Если версия изменилась, результаты уже устарели.
                if (currentVersion != version) return@launch

                // Определяем, какие категории нужно показать.
                val showGames =
                    selectedTab == TAB_ALL || selectedTab == TAB_GAMES

                val showPosts =
                    selectedTab == TAB_ALL || selectedTab == TAB_POSTS

                val showPlayers =
                    selectedTab == TAB_ALL || selectedTab == TAB_PLAYERS

                // Показываем найденные игры, если эта категория выбрана
                // и в ней есть совпадения.
                if (showGames && gameMatches.isNotEmpty()) {
                    showGames(gameMatches)
                }

                // Показываем публикации при наличии совпадений.
                if (showPosts && postMatches.isNotEmpty()) {
                    showPosts(postMatches)
                }

                // Показываем игроков при наличии совпадений.
                if (showPlayers && playerMatches.isNotEmpty()) {
                    showPlayers(playerMatches)
                }

                // Подсчитываем общее количество результатов
                // только в выбранных категориях.
                val count =
                    (if (showGames) gameMatches.size else 0) +
                            (if (showPosts) postMatches.size else 0) +
                            (if (showPlayers) playerMatches.size else 0)

                // Обновляем текст статуса.
                status.text = if (count == 0) {

                    // Если совпадений нет, сообщаем об этом.
                    "По запросу «$query» ничего не найдено"
                } else {

                    // Если результаты есть, показываем их количество.
                    "Найдено результатов: $count"
                }

            } catch (e: CancellationException) {

                // Отмена корутины — нормальная ситуация при быстром вводе.
                // Передаём отмену дальше, чтобы корутина завершилась корректно.
                throw e

            } catch (e: Exception) {

                // Записываем подробную информацию об ошибке в Logcat.
                android.util.Log.e(
                    "GlobalSearchManager",
                    "Ошибка поиска",
                    e
                )

                // Показываем сообщение только для актуального запроса.
                if (currentVersion == version) {
                    status.text =
                        "Не удалось выполнить поиск. Проверь подключение."
                }
            }
        }
    }

    /**
     * Загружает игры из репозитория.
     *
     * Сначала пытается получить данные обычным способом.
     * Если это не удаётся, использует локальную базу Room.
     */
    private suspend fun loadGames() {

        // Если игры уже загружены, повторный запрос не нужен.
        if (gamesLoaded) return

        // Получаем список игр.
        games = try {

            // Переносим работу с данными в фоновый поток.
            withContext(Dispatchers.IO) {

                try {

                    // Сначала пробуем получить игры через основной репозиторий.
                    repository.getGames()

                } catch (e: Exception) {

                    // Если основной способ не сработал,
                    // пробуем загрузить сохранённые локально игры.
                    repository.getLocalGames()
                }
            }

        } catch (e: Exception) {

            // Если не удалось получить данные ни одним способом,
            // записываем ошибку и возвращаем пустой список.
            android.util.Log.e(
                "GlobalSearchManager",
                "Ошибка загрузки игр",
                e
            )

            emptyList()
        }

        // Отмечаем, что попытка загрузки игр уже выполнена.
        gamesLoaded = true
    }

    /**
     * Загружает все данные, необходимые для глобального поиска.
     *
     * Игры, публикации и профили загружаются только при первом обращении.
     * После этого используются сохранённые в памяти списки.
     */
    private suspend fun loadAll() {

        // Загружаем игры или используем уже загруженный кэш.
        loadGames()

        // Загружаем публикации только один раз.
        if (!postsLoaded) {

            posts = try {

                // Запрос к коллекции posts в Firestore.
                withContext(Dispatchers.IO) {
                    db.collection("posts")
                        .get()
                        .await()

                        // Преобразуем документы Firestore в объекты Post.
                        .documents.mapNotNull { doc ->

                            // Если документ удалось преобразовать,
                            // записываем его Firestore ID в поле id.
                            doc.toObject(Post::class.java)
                                ?.copy(id = doc.id)
                        }

                        // Разворачиваем список, чтобы новые публикации
                        // располагались перед старыми.
                        .reversed()
                }

            } catch (e: Exception) {

                // Обрабатываем ошибку загрузки публикаций.
                android.util.Log.e(
                    "GlobalSearchManager",
                    "Ошибка загрузки публикаций",
                    e
                )

                // При ошибке возвращаем пустой список.
                emptyList()
            }

            // Отмечаем, что загрузка публикаций выполнена.
            postsLoaded = true
        }

        // Загружаем публичные профили игроков только один раз.
        if (!playersLoaded) {

            // Получаем UID текущего пользователя.
            // Если пользователь не авторизован, строка будет пустой.
            val currentUid =
                FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

            players = try {

                // Выполняем запрос к коллекции публичных профилей.
                withContext(Dispatchers.IO) {
                    db.collection("publicProfiles")
                        .get()
                        .await()

                        // Преобразуем документы в объекты Player.
                        .documents.mapNotNull { doc ->

                            // UID берём из поля документа.
                            // Если его нет, используем ID самого документа.
                            val uid = doc.getString("uid") ?: doc.id

                            // Пропускаем пустые UID и профиль текущего пользователя.
                            if (uid.isBlank() || uid == currentUid) {
                                return@mapNotNull null
                            }

                            // Создаём объект игрока.
                            Player(
                                uid = uid,

                                // Получаем имя игрока.
                                username = doc.getString("username").orEmpty(),

                                // Получаем тег.
                                // Если поля tag нет, проверяем usernameTag.
                                tag = (
                                        doc.getString("tag")
                                            ?: doc.getString("usernameTag")
                                            ?: ""
                                        ).trim(),

                                // Получаем ссылку на аватар.
                                // Проверяем оба возможных названия поля.
                                avatarUrl = doc.getString("avatarUrl")
                                    ?: doc.getString("avatarUri")
                                    ?: ""
                            )
                        }
                }

            } catch (e: Exception) {

                // Записываем ошибку загрузки профилей.
                android.util.Log.e(
                    "GlobalSearchManager",
                    "Ошибка загрузки профилей",
                    e
                )

                emptyList()
            }

            // Отмечаем, что загрузка профилей выполнена.
            playersLoaded = true
        }
    }

    /**
     * Показывает популярные игры, когда поисковая строка пустая.
     *
     * Сортировка выполняется по количеству лайков.
     * На экран выводятся первые восемь игр.
     */
    private fun showPopularGames() {

        // Популярные игры показываем только на вкладках «Все» и «Игры».
        if (selectedTab != TAB_ALL && selectedTab != TAB_GAMES) return

        // Сортируем игры по количеству лайков в порядке убывания
        // и оставляем восемь первых элементов.
        showGames(
            games.sortedByDescending { it.likesCount }.take(8)
        )
    }

    /**
     * Скрывает все три раздела результатов поиска.
     *
     * Используется перед отображением новых результатов,
     * чтобы на экране не оставались старые данные.
     */
    private fun hideSections() {
        gamesSection.visibility = View.GONE
        postsSection.visibility = View.GONE
        playersSection.visibility = View.GONE
    }

    /**
     * Отображает найденные игры.
     *
     * Для отображения используется существующий GameAdapter.
     *
     * @param items Список игр, которые нужно показать.
     */
    private fun showGames(items: List<Game>) {

        // Делаем раздел игр видимым.
        gamesSection.visibility = View.VISIBLE

        // Создаём адаптер и передаём ему найденные игры.
        // При нажатии на игру вызывается onGameClick.
        gamesList.adapter = GameAdapter(
            items,
            repository,
            activity,
            onGameClick
        )
    }

    /**
     * Отображает найденные публикации.
     *
     * Для каждой публикации создаётся отдельная карточка.
     *
     * @param items Список найденных публикаций.
     */
    private fun showPosts(items: List<Post>) {

        // Показываем раздел публикаций.
        postsSection.visibility = View.VISIBLE

        // Удаляем старые карточки перед добавлением новых.
        postsList.removeAllViews()

        // Перебираем найденные публикации.
        items.forEach { post ->

            // Создаём карточку публикации.
            val card = resultCard(

                // Заголовок публикации.
                // Если он пустой, показываем стандартный текст.
                post.title.ifBlank {
                    "Публикация без названия"
                },

                // Формируем подзаголовок из названия игры,
                // типа публикации и имени автора.
                // Пустые значения не добавляем.
                listOf(
                    post.game,
                    post.postType,
                    post.authorName
                ).filter {
                    it.isNotBlank()
                }.joinToString(" • "),

                // Передаём текст публикации.
                post.content
            )

            // При нажатии открываем выбранную публикацию.
            card.setOnClickListener {
                onPostClick(post)
            }

            // Добавляем карточку в контейнер с небольшим отступом снизу.
            postsList.addView(card, itemParams())
        }
    }

    /**
     * Отображает найденных игроков.
     *
     * Каждая карточка содержит аватар, имя и тег пользователя.
     *
     * @param items Список найденных игроков.
     */
    private fun showPlayers(items: List<Player>) {

        // Показываем раздел игроков.
        playersSection.visibility = View.VISIBLE

        // Очищаем старые результаты.
        playersList.removeAllViews()

        // Создаём карточку для каждого найденного игрока.
        items.forEach { player ->

            // Создаём горизонтальный контейнер карточки.
            val card = LinearLayout(activity).apply {

                // Элементы будут расположены слева направо.
                orientation = LinearLayout.HORIZONTAL

                // Выравниваем элементы по вертикальному центру.
                gravity = Gravity.CENTER_VERTICAL

                // Устанавливаем внутренние отступы.
                setPadding(
                    dp(14),
                    dp(12),
                    dp(14),
                    dp(12)
                )

                // Устанавливаем тёмный фон с закруглёнными углами.
                background = roundedBackground(
                    Color.rgb(26, 26, 32)
                )

                // Разрешаем нажатия на карточку.
                isClickable = true
                isFocusable = true

                // При нажатии открываем профиль выбранного игрока.
                onPlayerClick(player.uid).also {
                    // Действие выполняется непосредственно в обработчике ниже.
                }
                setOnClickListener {
                    onPlayerClick(player.uid)
                }
            }

            // Создаём ImageView для аватарки.
            val avatar = ImageView(activity).apply {

                // Устанавливаем размер аватарки 46 на 46 dp.
                layoutParams = LinearLayout.LayoutParams(
                    dp(46),
                    dp(46)
                )

                // Изображение заполняет область ImageView.
                scaleType = ImageView.ScaleType.CENTER_CROP

                // Пока аватарка не загружена,
                // показываем стандартную иконку приложения.
                setImageResource(R.drawable.ic_launcher_foreground)
            }

            // Загружаем аватар только при наличии HTTPS-ссылки.
            if (player.avatarUrl.startsWith("https://")) {

                Glide.with(activity)
                    .load(player.avatarUrl)

                    // Показываем стандартную иконку во время загрузки.
                    .placeholder(R.drawable.ic_launcher_foreground)

                    // Если загрузка не удалась, оставляем стандартную иконку.
                    .error(R.drawable.ic_launcher_foreground)

                    // Устанавливаем загруженное изображение в ImageView.
                    .into(avatar)
            }

            // Создаём вертикальный контейнер для имени и тега.
            val labels = LinearLayout(activity).apply {

                // Имя и тег располагаются друг под другом.
                orientation = LinearLayout.VERTICAL

                // Добавляем отступ слева от аватарки.
                setPadding(dp(12), 0, 0, 0)

                // Контейнер занимает оставшееся свободное место по ширине.
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            // Добавляем имя пользователя.
            labels.addView(TextView(activity).apply {
                text = player.username.ifBlank { "Игрок" }
                textSize = 15f
                setTextColor(Color.WHITE)
            })

            // Добавляем тег пользователя.
            labels.addView(TextView(activity).apply {
                text = player.tag.ifBlank { "Профиль GamerHub" }
                textSize = 12f
                setTextColor(Color.rgb(155, 122, 255))

                // Небольшой отступ между именем и тегом.
                setPadding(0, dp(4), 0, 0)
            })

            // Добавляем аватарку и текстовый блок в карточку.
            card.addView(avatar)
            card.addView(labels)

            // Добавляем готовую карточку в общий список игроков.
            playersList.addView(card, itemParams())
        }
    }

    /**
     * Создаёт универсальную карточку результата поиска.
     *
     * Используется для публикаций и других текстовых результатов.
     *
     * @param title Заголовок карточки.
     * @param subtitle Дополнительная информация под заголовком.
     * @param description Краткое описание.
     *
     * @return Готовый LinearLayout с оформленной карточкой.
     */
    private fun resultCard(
        title: String,
        subtitle: String,
        description: String
    ): LinearLayout {

        // Создаём вертикальный контейнер карточки.
        return LinearLayout(activity).apply {

            // Элементы располагаются сверху вниз.
            orientation = LinearLayout.VERTICAL

            // Внутренние отступы карточки.
            setPadding(
                dp(14),
                dp(13),
                dp(14),
                dp(13)
            )

            // Тёмный фон с закруглёнными углами.
            background = roundedBackground(
                Color.rgb(26, 26, 32)
            )

            // Карточка должна реагировать на нажатие.
            isClickable = true
            isFocusable = true

            // Добавляем заголовок.
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                setTextColor(Color.WHITE)

                // Ограничиваем заголовок двумя строками.
                maxLines = 2
            })

            // Добавляем подзаголовок, только если он не пустой.
            if (subtitle.isNotBlank()) {
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(Color.rgb(155, 122, 255))

                    // Отступ сверху от заголовка.
                    setPadding(0, dp(5), 0, 0)

                    // Подзаголовок занимает максимум одну строку.
                    maxLines = 1
                })
            }

            // Добавляем описание, если оно присутствует.
            if (description.isNotBlank()) {
                addView(TextView(activity).apply {
                    text = description
                    textSize = 13f
                    setTextColor(Color.LTGRAY)

                    // Отступ сверху от подзаголовка.
                    setPadding(0, dp(7), 0, 0)

                    // Не показываем слишком длинный текст целиком.
                    maxLines = 2
                })
            }
        }
    }

    /**
     * Создаёт параметры размещения карточки в LinearLayout.
     *
     * Карточка занимает всю доступную ширину,
     * а её высота подстраивается под содержимое.
     *
     * @return Параметры размещения с нижним отступом 9 dp.
     */
    private fun itemParams() = LinearLayout.LayoutParams(

        // Ширина — на весь контейнер.
        ViewGroup.LayoutParams.MATCH_PARENT,

        // Высота зависит от содержимого.
        ViewGroup.LayoutParams.WRAP_CONTENT

    ).apply {

        // Расстояние между соседними карточками.
        bottomMargin = dp(9)
    }

    /**
     * Создаёт фон с закруглёнными углами.
     *
     * @param color Цвет фона карточки.
     * @return Готовый GradientDrawable.
     */
    private fun roundedBackground(color: Int) = GradientDrawable().apply {

        // Устанавливаем цвет фона.
        setColor(color)

        // Устанавливаем радиус закругления 14 dp.
        cornerRadius = dp(14).toFloat()
    }

    /**
     * Переводит значение из dp в пиксели.
     *
     * Размеры Android-интерфейса обычно задаются в dp,
     * но для программного создания элементов нужны пиксели.
     *
     * @param value Размер в dp.
     * @return Размер в пикселях с учётом плотности экрана.
     */
    private fun dp(value: Int) =
        (value * activity.resources.displayMetrics.density).toInt()

    /**
     * Константы типов вкладок.
     *
     * Используются вместо повторения обычных строк
     * в разных частях программы.
     */
    companion object {

        // Поиск одновременно по всем категориям.
        private const val TAB_ALL = "all"

        // Поиск только по играм.
        private const val TAB_GAMES = "games"

        // Поиск только по публикациям.
        private const val TAB_POSTS = "posts"

        // Поиск только по игрокам.
        private const val TAB_PLAYERS = "players"
    }
}
