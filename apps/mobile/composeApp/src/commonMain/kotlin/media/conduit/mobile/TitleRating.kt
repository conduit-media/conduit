package media.conduit.mobile

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.ConduitApi
import media.conduit.mobile.account.ServerRequestException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The user's own rating of a title, the same on every connected tracker. */
@Serializable
internal data class SavedRating(
    /** 1-10. MDBList can have half points. */
    val rating: Double? = null,
    /** The names of the connected trackers. */
    val services: List<String> = emptyList(),
    /** What a tracker did not load or save. */
    val error: String? = null,
)

/**
 * The user's rating of one title. [saved] has no services until it is known, and without a connected tracker.
 * When a tracker is [expected], the button holds its place meanwhile.
 */
internal class TitleRating(
    private val scope: CoroutineScope,
    expected: Boolean,
    private val load: suspend () -> SavedRating,
    private val save: suspend (rating: Int?) -> SavedRating,
) {
    var saved by mutableStateOf(SavedRating())
        private set
    var offered by mutableStateOf(expected)
        private set
    var open by mutableStateOf(false)
        private set
    /** What the window's stars show. */
    var score by mutableStateOf<Double?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val label: String get() = saved.rating?.let { "${it.scoreText()}/10" } ?: "Rate"
    val description: String get() = if (saved.rating == null) label else "Your rating: $label"

    /** Trackers only take whole points. */
    val canSave: Boolean get() = !saving && score?.let { it % 1 == 0.0 } == true

    fun show() {
        score = saved.rating
        error = saved.error
        open = saved.services.isNotEmpty()
    }

    /** It stays open while saving, because it still has to say when that fails. */
    fun dismiss() { if (!saving) open = false }

    suspend fun refresh() {
        // Without an answer there is nothing to offer.
        saved = resultOf { load() }.getOrDefault(SavedRating())
        offered = saved.services.isNotEmpty()
    }

    fun choose(score: Int) { if (!saving) this.score = score.coerceIn(1, 10).toDouble() }

    /** One point up or down. Without a score, they start at either end. */
    fun step(up: Boolean) {
        val current = score
        choose(
            when {
                current == null -> if (up) 1 else 10
                up -> floor(current).toInt() + 1
                else -> ceil(current).toInt() - 1
            },
        )
    }

    fun save() { if (canSave) send(score?.toInt()) }

    fun remove() { if (!saving) send(null) }

    private fun send(rating: Int?) {
        saving = true
        error = null
        scope.launch {
            val result = resultOf { save(rating) }
            result.onSuccess { saved = it.copy(error = null) }
            error = result.fold(
                { it.error },
                { (it as? ServerRequestException)?.message ?: "The rating was not saved. Try again." },
            )
            saving = false
            if (error == null) open = false
        }
    }

    private suspend fun <T> resultOf(action: suspend () -> T): Result<T> = try {
        Result.success(action())
    } catch (cause: CancellationException) {
        throw cause
    } catch (cause: Exception) {
        Result.failure(cause)
    }
}

@Composable
internal fun rememberTitleRating(api: ConduitApi, baseUrl: String, token: String, profileId: String?, item: CatalogItem): TitleRating {
    val scope = rememberCoroutineScope()
    val rating = remember(api, baseUrl, token, profileId, item.type, item.id) {
        TitleRating(
            scope,
            expected = profileId != null && api.ratingProfileId == profileId && canRate(item),
            load = {
                if (profileId == null || !canRate(item)) SavedRating()
                else api.titleRating(baseUrl, token, profileId, item.type, item.id)
                    .also { api.ratingProfileId = profileId.takeIf { _ -> it.services.isNotEmpty() } }
            },
            save = { api.rateTitle(baseUrl, token, profileId.orEmpty(), item.type, item.id, it) },
        )
    }
    LaunchedEffect(rating) { rating.refresh() }
    if (rating.open) TitleRatingDialog(rating, item.name)
    return rating
}

/** Trackers know movies and shows by their IMDb id. */
internal fun canRate(item: CatalogItem): Boolean =
    (item.type == "movie" || item.type == "series") && Regex("tt\\d+").matches(item.id)

private fun Double.scoreText(): String = if (this % 1 == 0.0) toInt().toString() else toString()

@Composable
private fun TitleRatingDialog(rating: TitleRating, title: String) {
    val tv = LocalTvPresentation.current != null
    val stars = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    DialogFrame("Rate $title", rating::dismiss) {
        LaunchedEffect(Unit) { if (tv) stars.requestFocusWhenReady() }
        // The pressed button is disabled while saving. The remote goes back to the stars.
        fun send(action: () -> Unit) {
            if (tv) stars.requestFocus()
            action()
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Rate $title", Modifier.semantics { heading() }, style = ShelfTitleStyle, textAlign = TextAlign.Center)
            Row(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                Text(rating.score?.scoreText() ?: "–", Modifier.alignByBaseline(), fontSize = 60.sp, lineHeight = 64.sp, fontWeight = FontWeight.SemiBold)
                Text("/10", Modifier.alignByBaseline().padding(start = 4.dp), color = colors.onSurfaceVariant, fontSize = 24.sp)
            }
            Stars(rating, Modifier.focusRequester(stars))
            Text(
                "Saves to ${rating.saved.services.joinToString()}",
                Modifier.padding(top = 12.dp),
                color = SoftText,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            rating.error?.let {
                Text(
                    it,
                    Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.error,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
            }
            DialogButtons(Modifier.padding(top = 20.dp)) { button ->
                if (rating.saved.rating != null) {
                    ConduitButton(DialogAction("Remove", enabled = !rating.saving) { send(rating::remove) }, button)
                }
                ConduitButton(DialogAction("Save", enabled = rating.canSave, busy = rating.saving) { send(rating::save) }, button, main = true)
            }
        }
    }
}

/** Five stars, each worth two points. A finger taps or slides; on a remote, left and right change the score and select saves it. */
@Composable
private fun Stars(rating: TitleRating, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val score = rating.score ?: 0.0
    Row(
        modifier
            .focusRing(RoundedCornerShape(12.dp))
            .onKeyEvent { event ->
                val action = when (event.key) {
                    Key.DirectionLeft -> ({ rating.step(up = false) })
                    Key.DirectionRight -> ({ rating.step(up = true) })
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> rating::save
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) action()
                true
            }
            .progressSemantics(score.toFloat(), 0f..10f, steps = 9)
            .semantics {
                contentDescription = "Your rating"
                stateDescription = rating.score?.let { "${it.scoreText()} of 10" } ?: "Not rated"
                setProgress { rating.choose(it.roundToInt()); true }
            }
            .focusable()
            .pointerInput(rating) {
                fun choose(x: Float) = rating.choose(ceil(x / size.width * 10).toInt())
                awaitEachGesture {
                    val down = awaitFirstDown()
                    choose(down.position.x)
                    horizontalDrag(down.id) {
                        choose(it.position.x)
                        it.consume()
                    }
                }
            }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        for (below in 0..8 step 2) {
            val filled = ((score - below) / 2).coerceIn(0.0, 1.0).toFloat()
            // They get smaller together on a narrow phone.
            Box(Modifier.weight(1f, fill = false).widthIn(max = 56.dp).aspectRatio(1f).padding(2.dp)) {
                Icon(Icons.Rounded.StarBorder, null, Modifier.fillMaxSize(), tint = colors.onSurfaceVariant.copy(alpha = .6f))
                Icon(
                    Icons.Rounded.Star,
                    null,
                    Modifier.fillMaxSize().drawWithContent { clipRect(right = size.width * filled) { this@drawWithContent.drawContent() } },
                    tint = colors.primary,
                )
            }
        }
    }
}
