
package com.example.gamerhub

import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Управляет экраном поиска игр GamerHub.
 *
 * Отвечает за:
 * - загрузку каталога игр;
 * - отображение популярных игр;
 * - поиск по названию, жанру и описанию;
 * - фильтрацию по категориям;
 * - отмену устаревших запросов;
 * - кэширование загруженного каталога.
 *
 * Внешний дизайн экрана находится в screen_search.xml
 * и этим классом не изменяется.
 */
class SearchManager(
    private val activity: MainActivity,
    private val repository: GameRepository,
    private val pageContainer: FrameLayout,
    private val onGameClick: (Game) -> Unit
) {

    // Весь каталог игр, полученный из репозитория.
    // null означает, что каталог ещё не загружен.
    private var cachedGames: List<Game>? = null

    // Текущая корутина поиска.
    // При новом вводе предыдущая задача отменяется.
    private var searchJob: Job? = null

    // Версия поискового запроса.
    // Не позволяет старым результатам перезаписывать новые.
    private var searchVersion = 0

    // Выбранная категория.
    private var selectedCategory = "Все"

    // Ссылки на элементы интерфейса.
    private lateinit var searchInput: EditText
    private lateinit var clearButton: ImageView
    private lateinit var resultsTitle: TextView
    private lateinit var recyclerView: RecyclerView

    // Кнопки категорий.
    private lateinit var categoryAll: TextView
    private lateinit var categoryAction: TextView
    private lateinit var categoryRpg: TextView
    private lateinit var categorySandbox: TextView
    private lateinit var categoryOnline: TextView

    // Настраивает экран поиска.
    fun setup(view: View) {

        // Получаем элементы из существующей XML-разметки.
        searchInput = view.findViewById(R.id.searchGamesInput)
        clearButton = view.findViewById(R.id.clearSearchButton)
        resultsTitle = view.findViewById(R.id.searchResultsTitle)
        recyclerView = view.findViewById(R.id.searchGamesRecyclerView)

        categoryAll = view.findViewById(R.id.categoryAll)
        categoryAction = view.findViewById(R.id.categoryAction)
        categoryRpg = view.findViewById(R.id.categoryRpg)
        categorySandbox = view.findViewById(R.id.categorySandbox)
        categoryOnline = view.findViewById(R.id.categoryOnline)

        // Размещаем карточки игр в две колонки.
        recyclerView.layoutManager = GridLayoutManager(activity, 2)

        // Прокрутка выполняется внешним NestedScrollView.
        recyclerView.isNestedScrollingEnabled = false

        // Настраиваем внешний вид категорий.
        updateCategoryButtons()

        // Подключаем обработчики категорий.
        setupCategories()

        // Подключаем поисковую строку.
        setupSearchInput()

        // Подключаем популярные запросы.
        setupPopularQueries(view)

        // Кнопка «Все» рядом с заголовком популярных игр.
        view.findViewById<TextView>(R.id.searchSeeAll)
            ?.setOnClickListener {

                selectedCategory = "Все"
                updateCategoryButtons()

                // Очищаем запрос и показываем весь каталог.
                searchInput.text.clear()
                renderCurrentResults()
            }

        // Загружаем каталог при открытии страницы.
        loadInitialGames()
    }

    // Настраивает переключение категорий.
    private fun setupCategories() {

        categoryAll.setOnClickListener {
            selectCategory("Все")
        }

        categoryAction.setOnClickListener {
            selectCategory("Action")
        }

        categoryRpg.setOnClickListener {
            selectCategory("RPG")
        }

        categorySandbox.setOnClickListener {
            selectCategory("Sandbox")
        }

        categoryOnline.setOnClickListener {
            selectCategory("Online")
        }
    }

    // Выбирает категорию и обновляет результаты.
    private fun selectCategory(category: String) {

        selectedCategory = category

        updateCategoryButtons()

        // Повторно фильтруем текущий запрос.
        renderCurrentResults()
    }

    // Обновляет внешний вид кнопок категорий.
    private fun updateCategoryButtons() {

        val buttons = mapOf(
            "Все" to categoryAll,
            "Action" to categoryAction,
            "RPG" to categoryRpg,
            "Sandbox" to categorySandbox,
            "Online" to categoryOnline
        )

        buttons.forEach { (category, button) ->

            val selected = category == selectedCategory

            button.setTextColor(
                if (selected) Color.WHITE else Color.LTGRAY
            )

            button.setBackgroundResource(
                if (selected) {
                    R.drawable.bg_category_active
                } else {
                    R.drawable.bg_category
                }
            )
        }
    }

    // Настраивает поисковую строку.
    private fun setupSearchInput() {

        searchInput.addTextChangedListener(object : TextWatcher {

            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) = Unit

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {

                val query = s?.toString()?.trim().orEmpty()

                // Показываем крестик только при наличии текста.
                clearButton.visibility =
                    if (query.isEmpty()) View.GONE else View.VISIBLE

                // Запускаем поиск с новым запросом.
                search(query)
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        // Очищаем поисковую строку.
        clearButton.setOnClickListener {
            searchInput.text.clear()
        }
    }

    // Настраивает популярные поисковые запросы.
    private fun setupPopularQueries(view: View) {

        view.findViewById<TextView>(R.id.trendingMinecraft)
            ?.setOnClickListener {
                setPopularQuery("Minecraft")
            }

        view.findViewById<TextView>(R.id.trendingGenshin)
            ?.setOnClickListener {
                setPopularQuery("Genshin Impact")
            }

        view.findViewById<TextView>(R.id.trendingGta)
            ?.setOnClickListener {
                setPopularQuery("GTA")
            }
    }

    // Подставляет популярный запрос в поисковую строку.
    private fun setPopularQuery(query: String) {

        selectedCategory = "Все"
        updateCategoryButtons()

        searchInput.setText(query)
        searchInput.setSelection(searchInput.text.length)
    }

    // Первоначально загружает игры и показывает популярные.
    private fun loadInitialGames() {

        activity.lifecycleScope.launch {

            try {

                val games = getGamesSafely()

                cachedGames = games

                // Если пользователь уже успел начать поиск,
                // не заменяем его результаты популярными играми.
                if (searchInput.text.isNullOrBlank()) {
                    showPopularGames()
                }

            } catch (e: CancellationException) {
                throw e

            } catch (e: Exception) {

                Log.e(
                    "GamerHubSearch",
                    "Ошибка первоначальной загрузки игр",
                    e
                )

                resultsTitle.visibility = View.VISIBLE
                resultsTitle.text = "Не удалось загрузить игры"
            }
        }
    }

    // Запускает поиск с задержкой.
    private fun search(rawQuery: String) {

        val query = rawQuery.trim()

        // Отменяем предыдущий поиск.
        searchJob?.cancel()

        // Создаём новую версию запроса.
        searchVersion++
        val currentVersion = searchVersion

        // Если запрос пустой, возвращаем популярные игры
        // или весь каталог, если выбрана другая категория.
        if (query.isBlank()) {

            resultsTitle.visibility = View.GONE

            renderCurrentResults()
            return
        }

        // Показываем пользователю состояние поиска.
        resultsTitle.visibility = View.VISIBLE
        resultsTitle.text = "Поиск..."

        searchJob = activity.lifecycleScope.launch {

            try {

                // Debounce: ждём 300 мс после последнего ввода.
                delay(300)

                // Получаем каталог из кэша или загружаем его.
                val games = cachedGames ?: getGamesSafely().also {
                    cachedGames = it
                }

                // Фильтруем игры в фоновом потоке.
                val filteredGames = withContext(Dispatchers.Default) {
                    filterGames(
                        games = games,
                        query = query,
                        category = selectedCategory
                    )
                }

                // Если появился новый запрос, игнорируем этот результат.
                if (currentVersion != searchVersion) return@launch

                displayGames(filteredGames)

                resultsTitle.text =
                    if (filteredGames.isEmpty()) {
                        "Ничего не найдено"
                    } else {
                        "Найдено: ${filteredGames.size}"
                    }

            } catch (e: CancellationException) {

                // Отмена предыдущего поиска является нормальной ситуацией.
                throw e

            } catch (e: Exception) {

                Log.e(
                    "GamerHubSearch",
                    "Ошибка выполнения поиска",
                    e
                )

                if (currentVersion == searchVersion) {
                    resultsTitle.text =
                        "Не удалось выполнить поиск"
                }
            }
        }
    }

    // Обновляет результаты при смене категории или очистке запроса.
    private fun renderCurrentResults() {

        val query = searchInput.text.toString().trim()

        // Если каталог ещё не загружен,
        // ждём его загрузки.
        val games = cachedGames

        if (games == null) {

            resultsTitle.visibility = View.VISIBLE
            resultsTitle.text = "Загружаем игры..."

            return
        }

        if (query.isBlank() && selectedCategory == "Все") {
            showPopularGames()
            return
        }

        // Отменяем старый поиск и делаем его результаты неактуальными.
        searchJob?.cancel()
        searchVersion++

        val filteredGames = filterGames(
            games,
            query,
            selectedCategory
        )

        displayGames(filteredGames)

        if (query.isBlank()) {

            resultsTitle.visibility = View.GONE

        } else {

            resultsTitle.visibility = View.VISIBLE

            resultsTitle.text =
                if (filteredGames.isEmpty()) {
                    "Ничего не найдено"
                } else {
                    "Найдено: ${filteredGames.size}"
                }
        }
    }

    // Показывает восемь наиболее популярных игр.
    private fun showPopularGames() {

        val games = cachedGames ?: return

        val popularGames = games
            .sortedWith(
                compareByDescending<Game> { it.likesCount }
                    .thenBy { it.title.lowercase() }
            )
            .take(8)

        displayGames(popularGames)

        resultsTitle.visibility = View.GONE
    }

    // Фильтрует игры по запросу и выбранной категории.
    private fun filterGames(
        games: List<Game>,
        query: String,
        category: String
    ): List<Game> {

        return games.filter { game ->

            // Проверяем название, жанр и описание.
            val matchesQuery =
                query.isBlank() ||
                        game.title.contains(query, ignoreCase = true) ||
                        game.genre.contains(query, ignoreCase = true) ||
                        game.description.contains(query, ignoreCase = true)

            // Проверяем выбранную категорию.
            val matchesCategory = when (category) {

                "Все" -> true

                "Action" ->
                    game.genre.contains("Action", true) ||
                            game.genre.contains("Экшен", true) ||
                            game.genre.contains("Action-adventure", true)

                "RPG" ->
                    game.genre.contains("RPG", true) ||
                            game.genre.contains("Role-playing", true)

                "Sandbox" ->
                    game.genre.contains("Sandbox", true) ||
                            game.genre.contains("Песочница", true)

                "Online" ->
                    game.genre.contains("Online", true) ||
                            game.genre.contains("Multiplayer", true) ||
                            game.genre.contains("Онлайн", true)

                else -> true
            }

            matchesQuery && matchesCategory
        }
    }

    // Отображает список игр.
    private fun displayGames(games: List<Game>) {

        recyclerView.adapter = GameAdapter(
            games,
            repository,
            activity
        ) { game ->

            // Открываем выбранную игру.
            onGameClick(game)
        }
    }

    // Безопасно получает игры из репозитория.
    //
    // Сначала используется Firestore.
    // Если облачная загрузка не удалась, пробуем Room.
    private suspend fun getGamesSafely(): List<Game> {

        return try {

            withContext(Dispatchers.IO) {
                repository.getGames()
            }

        } catch (e: CancellationException) {

            throw e

        } catch (e: Exception) {

            Log.e(
                "GamerHubSearch",
                "Ошибка загрузки игр из Firestore",
                e
            )

            try {

                withContext(Dispatchers.IO) {
                    repository.getLocalGames()
                }

            } catch (localException: CancellationException) {

                throw localException

            } catch (localException: Exception) {

                Log.e(
                    "GamerHubSearch",
                    "Ошибка загрузки игр из Room",
                    localException
                )

                throw localException
            }
        }
    }
}
