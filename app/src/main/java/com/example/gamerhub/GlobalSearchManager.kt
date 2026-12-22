package com.example.gamerhub

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

// Единый поиск игр, публикаций и публичных профилей GamerHub.
class GlobalSearchManager(
    private val activity: MainActivity,
    private val repository: GameRepository,
    private val onGameClick: (Game) -> Unit,
    private val onPostClick: (Post) -> Unit,
    private val onPlayerClick: (String) -> Unit
) {
    private val db = FirebaseFirestore.getInstance()

    private var games: List<Game> = emptyList()
    private var posts: List<Post> = emptyList()
    private var players: List<Player> = emptyList()

    private var gamesLoaded = false
    private var postsLoaded = false
    private var playersLoaded = false

    private var searchJob: Job? = null
    private var version = 0
    private var selectedTab = TAB_ALL

    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var gamesSection: View
    private lateinit var postsSection: View
    private lateinit var playersSection: View
    private lateinit var gamesList: RecyclerView
    private lateinit var postsList: LinearLayout
    private lateinit var playersList: LinearLayout

    private lateinit var tabAll: TextView
    private lateinit var tabGames: TextView
    private lateinit var tabPosts: TextView
    private lateinit var tabPlayers: TextView

    private data class Player(
        val uid: String,
        val username: String,
        val tag: String,
        val avatarUrl: String
    )

    fun setup(view: View) {
        input = view.findViewById(R.id.searchGlobalInput)
        status = view.findViewById(R.id.searchStatus)
        gamesSection = view.findViewById(R.id.searchGamesSection)
        postsSection = view.findViewById(R.id.searchPostsSection)
        playersSection = view.findViewById(R.id.searchPlayersSection)
        gamesList = view.findViewById(R.id.searchGamesRecyclerView)
        postsList = view.findViewById(R.id.searchPostsContainer)
        playersList = view.findViewById(R.id.searchPlayersContainer)

        tabAll = view.findViewById(R.id.searchTabAll)
        tabGames = view.findViewById(R.id.searchTabGames)
        tabPosts = view.findViewById(R.id.searchTabPosts)
        tabPlayers = view.findViewById(R.id.searchTabPlayers)

        gamesList.layoutManager = GridLayoutManager(activity, 2)
        gamesList.isNestedScrollingEnabled = false

        listOf(
            tabAll to TAB_ALL,
            tabGames to TAB_GAMES,
            tabPosts to TAB_POSTS,
            tabPlayers to TAB_PLAYERS
        ).forEach { (tab, type) ->
            tab.setOnClickListener {
                selectedTab = type
                updateTabs()
                search(input.text.toString())
            }
        }
        updateTabs()

        val clear = view.findViewById<ImageView>(R.id.clearGlobalSearchButton)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clear.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
                search(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        clear.setOnClickListener { input.text.clear() }

        status.text = "Введи название игры, статьи или игрока"
        status.visibility = View.VISIBLE
        hideSections()

        activity.lifecycleScope.launch {
            loadGames()
            if (input.text.isNullOrBlank()) showPopularGames()
        }
    }

    private fun updateTabs() {
        listOf(
            tabAll to TAB_ALL,
            tabGames to TAB_GAMES,
            tabPosts to TAB_POSTS,
            tabPlayers to TAB_PLAYERS
        ).forEach { (tab, type) ->
            val active = selectedTab == type
            tab.setBackgroundResource(
                if (active) R.drawable.bg_category_active else R.drawable.bg_category
            )
            tab.setTextColor(if (active) Color.WHITE else Color.LTGRAY)
        }
    }

    private fun search(raw: String) {
        val query = raw.trim()
        searchJob?.cancel()
        version++
        val currentVersion = version

        if (query.isBlank()) {
            hideSections()
            status.text = "Введи название игры, статьи или игрока"
            status.visibility = View.VISIBLE
            if (selectedTab == TAB_ALL || selectedTab == TAB_GAMES) {
                if (gamesLoaded) showPopularGames()
                else activity.lifecycleScope.launch { loadGames(); showPopularGames() }
            }
            return
        }

        hideSections()
        status.visibility = View.VISIBLE
        status.text = "Ищем..."

        searchJob = activity.lifecycleScope.launch {
            delay(300)
            try {
                loadAll()

                val gameMatches = withContext(Dispatchers.Default) {
                    games.filter { game ->
                        listOf(game.title, game.genre, game.description)
                            .any { it.contains(query, ignoreCase = true) }
                    }.take(30)
                }
                val postMatches = withContext(Dispatchers.Default) {
                    posts.filter { post ->
                        val fields = listOf(
                            post.title, post.content, post.game,
                            post.postType, post.authorName
                        ) + post.gameTags + post.topicTags + post.tags
                        fields.any { it.contains(query, ignoreCase = true) }
                    }.take(30)
                }
                val playerMatches = withContext(Dispatchers.Default) {
                    players.filter { player ->
                        player.username.contains(query, ignoreCase = true) ||
                            player.tag.removePrefix("@").contains(query, ignoreCase = true)
                    }.take(30)
                }

                if (currentVersion != version) return@launch

                val showGames = selectedTab == TAB_ALL || selectedTab == TAB_GAMES
                val showPosts = selectedTab == TAB_ALL || selectedTab == TAB_POSTS
                val showPlayers = selectedTab == TAB_ALL || selectedTab == TAB_PLAYERS

                if (showGames && gameMatches.isNotEmpty()) showGames(gameMatches)
                if (showPosts && postMatches.isNotEmpty()) showPosts(postMatches)
                if (showPlayers && playerMatches.isNotEmpty()) showPlayers(playerMatches)

                val count = (if (showGames) gameMatches.size else 0) +
                    (if (showPosts) postMatches.size else 0) +
                    (if (showPlayers) playerMatches.size else 0)

                status.text = if (count == 0) {
                    "По запросу «$query» ничего не найдено"
                } else {
                    "Найдено результатов: $count"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("GlobalSearchManager", "Ошибка поиска", e)
                if (currentVersion == version) {
                    status.text = "Не удалось выполнить поиск. Проверь подключение."
                }
            }
        }
    }

    private suspend fun loadGames() {
        if (gamesLoaded) return
        games = try {
            withContext(Dispatchers.IO) {
                try {
                    repository.getGames()
                } catch (e: Exception) {
                    repository.getLocalGames()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("GlobalSearchManager", "Ошибка загрузки игр", e)
            emptyList()
        }
        gamesLoaded = true
    }

    private suspend fun loadAll() {
        loadGames()

        if (!postsLoaded) {
            posts = try {
                withContext(Dispatchers.IO) {
                    db.collection("posts").get().await().documents.mapNotNull { doc ->
                        doc.toObject(Post::class.java)?.copy(id = doc.id)
                    }.reversed()
                }
            } catch (e: Exception) {
                android.util.Log.e("GlobalSearchManager", "Ошибка загрузки публикаций", e)
                emptyList()
            }
            postsLoaded = true
        }

        if (!playersLoaded) {
            val currentUid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
            players = try {
                withContext(Dispatchers.IO) {
                    db.collection("publicProfiles").get().await().documents.mapNotNull { doc ->
                        val uid = doc.getString("uid") ?: doc.id
                        if (uid.isBlank() || uid == currentUid) return@mapNotNull null
                        Player(
                            uid = uid,
                            username = doc.getString("username").orEmpty(),
                            tag = (doc.getString("tag") ?: doc.getString("usernameTag") ?: "").trim(),
                            avatarUrl = doc.getString("avatarUrl")
                                ?: doc.getString("avatarUri") ?: ""
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("GlobalSearchManager", "Ошибка загрузки профилей", e)
                emptyList()
            }
            playersLoaded = true
        }
    }

    private fun showPopularGames() {
        if (selectedTab != TAB_ALL && selectedTab != TAB_GAMES) return
        showGames(games.sortedByDescending { it.likesCount }.take(8))
    }

    private fun hideSections() {
        gamesSection.visibility = View.GONE
        postsSection.visibility = View.GONE
        playersSection.visibility = View.GONE
    }

    private fun showGames(items: List<Game>) {
        gamesSection.visibility = View.VISIBLE
        gamesList.adapter = GameAdapter(items, repository, activity, onGameClick)
    }

    private fun showPosts(items: List<Post>) {
        postsSection.visibility = View.VISIBLE
        postsList.removeAllViews()
        items.forEach { post ->
            val card = resultCard(
                post.title.ifBlank { "Публикация без названия" },
                listOf(post.game, post.postType, post.authorName)
                    .filter { it.isNotBlank() }.joinToString(" • "),
                post.content
            )
            card.setOnClickListener { onPostClick(post) }
            postsList.addView(card, itemParams())
        }
    }

    private fun showPlayers(items: List<Player>) {
        playersSection.visibility = View.VISIBLE
        playersList.removeAllViews()
        items.forEach { player ->
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = roundedBackground(Color.rgb(26, 26, 32))
                isClickable = true
                isFocusable = true
                setOnClickListener { onPlayerClick(player.uid) }
            }
            val avatar = ImageView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.ic_launcher_foreground)
            }
            if (player.avatarUrl.startsWith("https://")) {
                Glide.with(activity).load(player.avatarUrl)
                    .placeholder(R.drawable.ic_launcher_foreground)
                    .error(R.drawable.ic_launcher_foreground).into(avatar)
            }
            val labels = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            labels.addView(TextView(activity).apply {
                text = player.username.ifBlank { "Игрок" }
                textSize = 15f
                setTextColor(Color.WHITE)
            })
            labels.addView(TextView(activity).apply {
                text = player.tag.ifBlank { "Профиль GamerHub" }
                textSize = 12f
                setTextColor(Color.rgb(155, 122, 255))
                setPadding(0, dp(4), 0, 0)
            })
            card.addView(avatar)
            card.addView(labels)
            playersList.addView(card, itemParams())
        }
    }

    private fun resultCard(title: String, subtitle: String, description: String): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = roundedBackground(Color.rgb(26, 26, 32))
            isClickable = true
            isFocusable = true
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                setTextColor(Color.WHITE)
                maxLines = 2
            })
            if (subtitle.isNotBlank()) addView(TextView(activity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Color.rgb(155, 122, 255))
                setPadding(0, dp(5), 0, 0)
                maxLines = 1
            })
            if (description.isNotBlank()) addView(TextView(activity).apply {
                text = description
                textSize = 13f
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(7), 0, 0)
                maxLines = 2
            })
        }
    }

    private fun itemParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(9) }

    private fun roundedBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(14).toFloat()
    }

    private fun dp(value: Int) =
        (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAB_ALL = "all"
        private const val TAB_GAMES = "games"
        private const val TAB_POSTS = "posts"
        private const val TAB_PLAYERS = "players"
    }
}
