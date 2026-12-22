package tavtav.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import tavtav.portes.Position
import tavtav.portes.Side
import kotlin.math.abs

private const val SIDE = 900f
private const val FRAME = 40f
private const val MID = SIDE / 2f
private const val BAR_WIDTH = 90f
private const val POINT_WIDTH = 365f / 6f
private const val POINT_HEIGHT = 328f
private const val CHECKER_RADIUS = POINT_WIDTH * 0.42f
private const val TRAY_X = SIDE - FRAME

private enum class SlotKind { Point, Bar, Tray }

private data class BoardSlot(val index: Int, val kind: SlotKind) {
    val top: Boolean
        get() = when (kind) {
            SlotKind.Point -> index >= 13
            SlotKind.Bar -> index == Side.BLACK.bar
            SlotKind.Tray -> index == Side.WHITE.tray
        }

    val centerX: Float
        get() = when (kind) {
            SlotKind.Bar -> MID
            SlotKind.Tray -> SIDE - CHECKER_RADIUS - 1f
            SlotKind.Point -> when (index) {
                in 1..6 -> TRAY_X - (index - 0.5f) * POINT_WIDTH
                in 7..12 -> MID - BAR_WIDTH / 2f - (index - 6.5f) * POINT_WIDTH
                in 13..18 -> FRAME + (index - 12.5f) * POINT_WIDTH
                else -> MID + BAR_WIDTH / 2f + (index - 18.5f) * POINT_WIDTH
            }
        }

    val lane: Rect
        get() = when (kind) {
            SlotKind.Tray -> Rect(TRAY_X, if (top) FRAME else MID, SIDE, if (top) MID else TRAY_X)
            SlotKind.Bar -> laneOfWidth(BAR_WIDTH)
            SlotKind.Point -> laneOfWidth(POINT_WIDTH)
        }

    private fun laneOfWidth(width: Float): Rect {
        val y = if (top) FRAME else TRAY_X - POINT_HEIGHT
        return Rect(Offset(centerX - width / 2f, y), Size(width, POINT_HEIGHT))
    }

    fun checkerCenter(slot: Int): Offset {
        val distance = CHECKER_RADIUS + 1f + slot * (2f * CHECKER_RADIUS + 0.5f)
        return Offset(centerX, if (top) FRAME + distance else TRAY_X - distance)
    }

    fun count(position: Position): Int = when (kind) {
        SlotKind.Tray -> position.off(if (top) Side.WHITE else Side.BLACK)
        else -> abs(position[index])
    }

    fun white(position: Position): Boolean =
        if (kind == SlotKind.Tray) top else position[index] > 0
}

private fun sourceSlot(index: Int) = BoardSlot(
    index, if (index in 1..24) SlotKind.Point else SlotKind.Bar,
)

private fun targetSlot(index: Int) = BoardSlot(
    index, if (index in 1..24) SlotKind.Point else SlotKind.Tray,
)

private val boardSlots = (1..24).map(::sourceSlot) +
    listOf(sourceSlot(0), sourceSlot(25), targetSlot(0), targetSlot(25))

private fun sourceHit(point: Offset, sources: Set<Int>): Int? =
    sources.firstOrNull { sourceSlot(it).lane.contains(point) }

private fun targetHit(point: Offset, targets: Set<Int>): Int? {
    targets.firstOrNull { targetSlot(it).lane.contains(point) }?.let { return it }
    // Both trays use the outside rail. Drops beyond the board can still bear off.
    val tray = if (point.y < MID) Side.WHITE.tray else Side.BLACK.tray
    return tray.takeIf { point.x >= TRAY_X && it in targets }
}

private data class CheckerDrag(val source: Int, val origin: Position, val point: Offset)

/** Swift BoardLayout display slot and optional White-oriented unit coordinates. */
data class BoardHand(val slot: Int, val x: Float? = null, val y: Float? = null, val dropped: Boolean = false)

private fun BoardHand.boardPoint(): Offset? {
    val x = x?.takeIf { it.isFinite() } ?: return null
    val y = y?.takeIf { it.isFinite() } ?: return null
    return Offset(x.coerceIn(0f, 1f) * SIDE, y.coerceIn(0f, 1f) * SIDE)
}

private const val WHITE_BAR_SLOT = 26
private const val BLACK_BAR_SLOT = 27

/** Maps an engine move source to its Swift display slot. */
fun handSlot(source: Int, side: Side): Int =
    if (source != side.bar) source else if (side == Side.WHITE) WHITE_BAR_SLOT else BLACK_BAR_SLOT

private fun BoardHand.sourceFor(side: Side): BoardSlot? = when (slot) {
    in 1..24 -> sourceSlot(slot)
    handSlot(side.bar, side) -> sourceSlot(side.bar)
    else -> null
}

private fun dragHand(source: Int, side: Side, point: Offset, dropped: Boolean = false) =
    BoardHand(handSlot(source, side), (point.x / SIDE).coerceIn(0f, 1f), (point.y / SIDE).coerceIn(0f, 1f), dropped)

private class RemoteDragHistory {
    var position: Position? = null
    var source: BoardSlot? = null
    var center: State<Offset>? = null
}

private val GameUi.boardInteractive: Boolean
    get() = side == localSide && !busy && !finished && !tumbling

private val rollArea = Rect(MID - 72f, MID - 38f, MID + 72f, MID + 38f)
private val amber = Color(0xFFF4B400)

/**
 * [onHand] reports drag samples, a legal release before [onDragMove], and null
 * when a drag is canceled. Tap selection follows the existing [onPoint] path.
 */
@Composable
internal fun Board(
    state: GameUi,
    onPoint: (Int) -> Unit,
    onDragMove: (Int, Int) -> Unit,
    onRoll: () -> Unit,
    modifier: Modifier = Modifier,
    remoteHand: BoardHand? = null,
    onHand: (BoardHand?) -> Unit = {},
) {
    val latest by rememberUpdatedState(state)
    val pointAction by rememberUpdatedState(onPoint)
    val dragAction by rememberUpdatedState(onDragMove)
    val rollAction by rememberUpdatedState(onRoll)
    val handAction by rememberUpdatedState(onHand)
    val dark = isSystemInDarkTheme()
    var drag by remember { mutableStateOf<CheckerDrag?>(null) }
    var tumbleMillis by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.tumbling) {
        if (state.tumbling) {
            val start = withFrameNanos { it }
            while (isActive) tumbleMillis = withFrameNanos { (it - start) / 1_000_000f }
        } else {
            tumbleMillis = 0f
        }
    }
    val hop = state.lastHop
    val hopSide = hop?.let { if (it.to > it.from) Side.WHITE else Side.BLACK }
    val hopProgress = remember(hop, state.position) { Animatable(if (hop == null) 1f else 0f) }
    LaunchedEffect(hopProgress) {
        if (hop != null) hopProgress.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
    }
    val remoteSide = state.localSide.opponent
    // A hand sample belongs to the position it was received for. A new hop must
    // not lift another checker from the old source while the controller clears it.
    val handPosition = remember(remoteHand) { state.position }
    val remoteSource = remoteHand?.sourceFor(remoteSide)?.takeIf {
        state.side == remoteSide && !state.finished && !state.tumbling &&
            handPosition == state.position && it.count(state.position) > 0 &&
            it.white(state.position) == (remoteSide == Side.WHITE)
    }
    val remotePoint = remoteHand?.boardPoint()
    val remoteCenter = if (remoteSource == null) null else key(remoteSource, state.position) {
        animateOffsetAsState(
            targetValue = remotePoint ?: remoteSource.checkerCenter(
                (remoteSource.count(state.position) - 1).coerceIn(0, 4),
            ),
            animationSpec = tween(65),
            label = "Opponent checker",
        )
    }
    val history = remember { RemoteDragHistory() }
    val hopStart = remember(hop, state.position) {
        if (hop != null && hopSide == remoteSide && history.position != state.position &&
            history.source == sourceSlot(hop.from)
        ) history.center?.value else null
    }
    SideEffect {
        history.position = state.position
        history.source = remoteSource
        history.center = if (remotePoint == null) null else remoteCenter
    }

    BoxWithConstraints(modifier.aspectRatio(1f), contentAlignment = AbsoluteAlignment.TopLeft) {
        val unit = minOf(maxWidth, maxHeight) / SIDE
        Canvas(
            Modifier.matchParentSize().pointerInput(state.position, state.boardInteractive, state.localSide) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val boardScale = minOf(size.width, size.height) / SIDE
                    if (boardScale <= 0f) return@awaitEachGesture
                    val start = down.position / boardScale
                    val initial = latest
                    if (!initial.boardInteractive) return@awaitEachGesture
                    val source = if (initial.ambiguous.isEmpty()) {
                        sourceHit(start, initial.sources)
                    } else {
                        null
                    }
                    var moved = false
                    var clearHand = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val location = change.position / boardScale
                            val current = latest
                            if (!current.boardInteractive || current.position != initial.position ||
                                current.localSide != initial.localSide
                            ) break
                            moved = moved || (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                            if (!change.pressed) {
                                val held = drag
                                drag = null
                                if (held != null && held.source in current.sources && current.ambiguous.isEmpty()
                                ) {
                                    val destinations = current.routes[held.source]?.keys.orEmpty()
                                    targetHit(location, destinations)?.takeIf { it != held.source }?.let {
                                        clearHand = false
                                        handAction(dragHand(held.source, current.localSide, location, dropped = true))
                                        dragAction(held.source, it)
                                    }
                                    change.consume()
                                } else if (!moved) {
                                    val target = when {
                                        current.ambiguous.isNotEmpty() -> targetHit(location, current.ambiguous)
                                        else -> targetHit(location, current.targets) ?: sourceHit(location, current.sources)
                                    }
                                    if (target != null) {
                                        pointAction(target)
                                        change.consume()
                                    } else if (current.ambiguous.isEmpty() && current.canRoll &&
                                        rollArea.contains(start) && rollArea.contains(location)
                                    ) {
                                        rollAction()
                                        change.consume()
                                    }
                                }
                                break
                            }
                            if (moved && source != null &&
                                source in current.sources && current.ambiguous.isEmpty()
                            ) {
                                if (drag?.point != location) {
                                    clearHand = true
                                    handAction(dragHand(source, current.localSide, location))
                                }
                                drag = CheckerDrag(source, current.position, location)
                                change.consume()
                            } else if (drag != null) {
                                break
                            }
                        }
                    } finally {
                        drag = null
                        if (clearHand) handAction(null)
                    }
                }
            },
        ) {
            val boardScale = minOf(size.width, size.height) / SIDE
            if (boardScale <= 0f) return@Canvas
            scale(boardScale, pivot = Offset.Zero) {
                drawTable(dark)
                val held = drag?.takeIf {
                    state.boardInteractive && it.origin == state.position && it.source in state.sources
                }
                if (state.boardInteractive) {
                    drawTargetMarkers(state, held?.source, dark)
                } else if (remoteSource != null && !remoteHand.dropped) {
                    for (index in state.routes[remoteSource.index]?.keys.orEmpty()) {
                        drawTarget(targetSlot(index), amber, 0.13f)
                    }
                }
                val progress = hopProgress.value
                val arrival = hop?.let { targetSlot(it.to) }
                    ?.takeIf {
                        progress < 1f && it.count(state.position) > 0 &&
                            it.white(state.position) == (hopSide == Side.WHITE)
                    }
                val localLifted = held?.let { sourceSlot(it.source) }
                val remoteLifted = remoteSource?.takeIf { remotePoint != null }
                val lifted = localLifted ?: remoteLifted
                for (slot in boardSlots) {
                    val count = slot.count(state.position) -
                        (if (slot == lifted) 1 else 0) - (if (slot == arrival) 1 else 0)
                    repeat(count.coerceIn(0, 5)) { i ->
                        drawChecker(
                            slot.checkerCenter(i), slot.white(state.position), dark,
                            count = if (i == 0 && count > 5) count else 1,
                        )
                    }
                }
                if (state.boardInteractive) drawSourceMarkers(state, held?.source)
                if (remoteSource != null && remoteLifted == null) {
                    val top = remoteSource.checkerCenter((remoteSource.count(state.position) - 1).coerceIn(0, 4))
                    drawSourceRing(top, picked = true)
                }
                drawBoardDice(state, tumbleMillis)
                if (hop != null && arrival != null) {
                    val departure = sourceSlot(hop.from)
                    val from = hopStart ?: departure.checkerCenter(departure.count(state.position).coerceAtMost(4))
                    val to = arrival.checkerCenter((arrival.count(state.position) - 1).coerceAtMost(4))
                    val arc = if (hopStart == null) Offset(0f, -200f * progress * (1f - progress)) else Offset.Zero
                    drawChecker(from + (to - from) * progress + arc, hopSide == Side.WHITE, dark)
                }
                if (held != null && localLifted != null) {
                    drawChecker(held.point, localLifted.white(state.position), dark)
                }
                if (remoteLifted != null && remoteCenter != null) {
                    drawChecker(remoteCenter.value, remoteLifted.white(state.position), dark)
                }
            }
        }

        if (state.boardInteractive) {
            val targets = (state.ambiguous.ifEmpty { state.targets }).map(::targetSlot)
            val sources = if (state.ambiguous.isEmpty()) state.sources.map(::sourceSlot) else emptyList()
            val actions = (targets + sources).distinct().sortedWith(compareBy({ it.lane.top }, { it.lane.left }))
            for (slot in actions) key(slot) {
                val action = when {
                    state.ambiguous.isNotEmpty() -> R.string.game_term_choose_intermediate
                    slot.kind == SlotKind.Tray -> R.string.game_term_bear_off
                    slot in targets -> R.string.game_term_choose_destination
                    else -> R.string.game_term_pick_checker
                }
                val description = slotDescription(slot, state.position)
                val actionLabel = stringResource(action)
                val picked = slot in sources && state.selected == slot.index
                val lane = slot.lane
                var focused by remember { mutableStateOf(false) }
                Box(
                    Modifier.absoluteOffset(unit * lane.left, unit * lane.top)
                        .size(unit * lane.width, unit * lane.height)
                        .testTag("slot-${slot.index}")
                        // Keep physical keyboard activation independent of pointer hit testing.
                        // A clickable overlay would intercept drags intended for the canvas.
                        .onFocusChanged { focused = it.isFocused }
                        .onKeyEvent {
                            when (it.key) {
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                                    if (it.type == KeyEventType.KeyUp) onPoint(slot.index)
                                    true
                                }
                                else -> false
                            }
                        }
                        .focusable()
                        .then(if (focused) Modifier.border(2.dp, Color(0xFF0089FF)) else Modifier)
                        .semantics {
                            contentDescription = description
                            role = Role.Button
                            if (picked) selected = true
                            onClick(label = actionLabel) { onPoint(slot.index); true }
                        },
                )
            }
            if (state.canRoll && state.ambiguous.isEmpty()) {
                val label = stringResource(R.string.roll_dice)
                Box(
                    Modifier.absoluteOffset(unit * rollArea.left, unit * rollArea.top)
                        .size(unit * rollArea.width, unit * rollArea.height)
                        .semantics {
                            contentDescription = label
                            role = Role.Button
                            onClick { onRoll(); true }
                        },
                )
            }
        }
    }
}

@Composable
private fun slotDescription(slot: BoardSlot, position: Position): String {
    val name = when (slot.kind) {
        SlotKind.Point -> stringResource(R.string.point_n, slot.index)
        SlotKind.Bar -> stringResource(R.string.game_term_bar)
        SlotKind.Tray -> stringResource(R.string.game_term_bear_off)
    }
    val count = slot.count(position)
    if (slot.kind == SlotKind.Tray) return "$name, ${stringResource(R.string.off_count, count)}"
    if (count == 0) return stringResource(R.string.checker_info, name, count)
    val side = stringResource(if (slot.white(position)) R.string.game_term_white else R.string.game_term_red)
    return "$name, ${stringResource(R.string.checker_info, side, count)}"
}

private fun DrawScope.drawTargetMarkers(state: GameUi, lifted: Int?, dark: Boolean) {
    if (state.tumbling) return
    if (state.ambiguous.isNotEmpty()) {
        val blue = if (dark) Color(0xFF4A9BF0) else Color(0xFF2F7FD1)
        for (index in state.ambiguous) drawTarget(targetSlot(index), blue, 0.23f)
        return
    }
    val targets = if (lifted == null) state.targets else state.routes[lifted]?.keys.orEmpty()
    for (index in targets) drawTarget(targetSlot(index), amber, 0.13f)
}

private fun DrawScope.drawSourceMarkers(state: GameUi, lifted: Int?) {
    if (state.tumbling || state.ambiguous.isNotEmpty()) return
    for (index in state.sources) {
        val slot = sourceSlot(index)
        val count = slot.count(state.position)
        val picked = index == (lifted ?: state.selected)
        val visible = count - if (index == lifted) 1 else 0
        val center = slot.checkerCenter((visible - 1).coerceIn(0, 4))
        drawSourceRing(center, picked)
    }
}

private fun DrawScope.drawSourceRing(center: Offset, picked: Boolean) {
    drawCircle(
        amber, CHECKER_RADIUS + if (picked) 2.5f else 1.5f, center,
        alpha = if (picked) 1f else 0.55f, style = Stroke(if (picked) 4f else 2f),
    )
}

private fun DrawScope.drawTarget(slot: BoardSlot, color: Color, alpha: Float) {
    val lane = slot.lane
    val inset = Offset(lane.left + 3f, lane.top + 3f)
    val bounds = Size(lane.width - 6f, lane.height - 6f)
    drawRoundRect(color, inset, bounds, CornerRadius(8f), alpha = alpha)
    drawRoundRect(color, inset, bounds, CornerRadius(8f), alpha = alpha + 0.32f, style = Stroke(2.5f))
}

private fun DrawScope.drawBoardDice(state: GameUi, tumbleMillis: Float) {
    if (state.finished) return
    val turn = state.turn
    val first = state.dice?.die1 ?: turn?.die1 ?: 0
    val second = state.dice?.die2 ?: turn?.die2 ?: 0
    val blank = state.canRoll || first == 0
    val count = if (!state.opening && !blank && !state.tumbling && first == second) 4 else 2
    val tick = (tumbleMillis / 62f).toInt()
    repeat(count) { i ->
        val value = when {
            state.tumbling -> (tick * (if (i == 0) 5 else 7) + i * 3) % 6 + 1
            blank -> 0
            i == 0 -> first
            else -> second
        }
        val available = turn?.remainingOptions?.maxOfOrNull { option -> option.count { it == value } } ?: 0
        val faded = turn != null && !blank && !state.tumbling &&
            (if (count == 4) i < count - available else available == 0)
        val center = Offset(MID + (i - (count - 1) / 2f) * 68f, MID)
        val rotation = if (state.tumbling) tumbleMillis * (if (i == 0) 1.15f else -1.05f) else 0f
        rotate(rotation, center) {
            drawDie(
                center, value, white = if (state.opening) i == 0 else state.side == Side.WHITE,
                faded = faded, glowing = !state.tumbling && blank && (state.canRoll || state.opening),
            )
        }
    }
}
