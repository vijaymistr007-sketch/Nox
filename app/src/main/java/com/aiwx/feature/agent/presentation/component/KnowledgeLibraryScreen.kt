package com.aiwx.feature.agent.presentation.component

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiwx.R
import com.aiwx.core.theme.Radius
import com.aiwx.core.theme.Spacing
import com.aiwx.feature.agent.domain.knowledge.KnowledgeEntry
import com.aiwx.feature.agent.presentation.KnowledgeViewModel
import com.aiwx.feature.agent.presentation.ProjectFilter
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Download
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Link2
import compose.icons.feathericons.Maximize2
import compose.icons.feathericons.Menu
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Search
import compose.icons.feathericons.Settings
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 节点卡片尺寸（dp）：固定尺寸才能让力导向布局的坐标有意义。 */
private val NODE_WIDTH = 132.dp
private val NODE_HEIGHT = 62.dp

/** 缩放范围：太小看不清，太大失去全局视野。 */
private const val MIN_SCALE = 0.35f
private const val MAX_SCALE = 2.5f

/**
 * 限制平移范围：内容坐标下可见窗口是 [offset, offset + 画布/scale]，
 * 保证它与内容区域 [0, 画布] 始终有交集，否则整张图会被拖出屏幕再也找不回来。
 */
private fun clampOffset(offset: Offset, scale: Float, width: Float, height: Float): Offset {
    if (width <= 0f || height <= 0f) return offset
    return Offset(
        offset.x.coerceIn(-width / scale, width),
        offset.y.coerceIn(-height / scale, height)
    )
}

/**
 * 记忆库：把知识条目画成节点关系图。
 *
 * 布局是简化版力导向——节点间斥力、共享标签的节点间引力、整体向心。
 * 条目数量在几百以内时 O(n²) 迭代完全够用，不需要引入图布局库。
 */
@Composable
internal fun KnowledgeLibraryScreen(
    viewModel: KnowledgeViewModel,
    currentSessionId: String?,
    onNavigateBack: () -> Unit
) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var scale by remember { mutableStateOf(1f) }
    // 内容坐标偏移：屏幕位置 = (内容坐标 - offset) * scale。
    // 用内容坐标而不是屏幕像素，缩放时锚点才能固定，平移也不会随缩放变速。
    var offset by remember { mutableStateOf(Offset.Zero) }
    var layoutSeed by remember { mutableStateOf(0) }
    var editorTarget by remember { mutableStateOf<KnowledgeEntry?>(null) }
    var showNewEditor by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<KnowledgeEntry?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    // 兜底：库为空但当前会话有内容时，进页自动补抽一次（每会话只试一次）。
    var autoExtracted by remember(currentSessionId) { mutableStateOf(false) }
    LaunchedEffect(entries, currentSessionId) {
        if (!autoExtracted && entries.isEmpty() && !currentSessionId.isNullOrBlank()) {
            autoExtracted = true
            viewModel.extractFromSession(currentSessionId) {}
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    text = stringResource(R.string.knowledge_projects),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(Spacing.lg)
                )
                ProjectFilterRow(
                    label = stringResource(R.string.knowledge_filter_all),
                    selected = filter is ProjectFilter.All,
                    onClick = {
                        viewModel.setFilter(ProjectFilter.All)
                        scope.launch { drawerState.close() }
                    }
                )
                ProjectFilterRow(
                    label = stringResource(R.string.knowledge_filter_global),
                    selected = filter is ProjectFilter.Global,
                    onClick = {
                        viewModel.setFilter(ProjectFilter.Global)
                        scope.launch { drawerState.close() }
                    }
                )
                projects.forEach { path ->
                    ProjectFilterRow(
                        label = path.trimEnd('/').substringAfterLast('/').ifBlank { path },
                        subtitle = path,
                        selected = (filter as? ProjectFilter.Project)?.path == path,
                        onClick = {
                            viewModel.setFilter(ProjectFilter.Project(path))
                            scope.launch { drawerState.close() }
                        }
                    )
                }
            }
        }
    ) {
    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部标题栏：与参考稿一致的实色蓝底
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primary)
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    FeatherIcons.Menu,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary
                )
            }
            Text(
                text = stringResource(R.string.knowledge_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.knowledge_node_count, entries.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
            )
        }

        // 搜索行：文件夹图标 + 搜索框 + 设置
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                Icon(
                    FeatherIcons.Folder,
                    contentDescription = stringResource(R.string.knowledge_projects),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(Spacing.xs))
            OutlinedTextField(
                value = query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.knowledge_search_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(Radius.sm)
            )
            Spacer(Modifier.width(Spacing.sm))
            Box {
                var menuOpen by remember { mutableStateOf(false) }
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        FeatherIcons.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.knowledge_relayout)) },
                        onClick = {
                            menuOpen = false
                            layoutSeed++
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.knowledge_extract)) },
                        enabled = !busy && !currentSessionId.isNullOrBlank(),
                        onClick = {
                            menuOpen = false
                            currentSessionId?.let { viewModel.extractFromSession(it) {} }
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.knowledge_clear_all),
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        enabled = entries.isNotEmpty(),
                        onClick = {
                            menuOpen = false
                            showClearConfirm = true
                        }
                    )
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
        ) {
            val density = LocalDensity.current
            val canvasW = constraints.maxWidth.toFloat()
            val canvasH = constraints.maxHeight.toFloat()
            val nodeWpx = with(density) { NODE_WIDTH.toPx() }
            val nodeHpx = with(density) { NODE_HEIGHT.toPx() }

            val positions = remember(entries, canvasW, canvasH, layoutSeed, nodeWpx, nodeHpx) {
                computeLayout(entries, canvasW, canvasH, nodeWpx, nodeHpx)
            }
            val links = remember(entries) { computeLinks(entries) }

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(
                            if (query.isBlank()) R.string.knowledge_empty else R.string.knowledge_empty_search
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(canvasW, canvasH) {
                            detectTransformGestures { centroid, panChange, zoomChange, _ ->
                                val oldScale = scale
                                val newScale = (scale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
                                // 以双指中心为锚点：缩放前后该点下的内容保持不动。
                                // 之前以左上角为原点，双指放大时内容会往左上角跑，手感是「越缩越偏」。
                                val next = offset + centroid / oldScale - centroid / newScale -
                                    panChange / oldScale
                                offset = clampOffset(next, newScale, canvasW, canvasH)
                                scale = newScale
                            }
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = -offset.x * scale
                                translationY = -offset.y * scale
                                transformOrigin = TransformOrigin(0f, 0f)
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                            links.forEach { (a, b) ->
                                val pa = positions[a] ?: return@forEach
                                val pb = positions[b] ?: return@forEach
                                drawLine(
                                    color = Color(0xFFB0BEC5),
                                    start = pa,
                                    end = pb,
                                    strokeWidth = 1.2f,
                                    pathEffect = dash
                                )
                            }
                        }

                        entries.forEach { entry ->
                            val p = positions[entry.id] ?: return@forEach
                            KnowledgeNode(
                                entry = entry,
                                modifier = Modifier.offset {
                                    IntOffset(
                                        (p.x - nodeWpx / 2f).roundToInt(),
                                        (p.y - nodeHpx / 2f).roundToInt()
                                    )
                                },
                                onClick = { editorTarget = entry }
                            )
                        }
                    }

                    // 右下角悬浮操作组
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(Spacing.lg),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                        horizontalAlignment = Alignment.End
                    ) {
                        FabCircle(
                            icon = FeatherIcons.Maximize2,
                            description = stringResource(R.string.knowledge_zoom_reset),
                            onClick = {
                                scale = 1f
                                offset = Offset.Zero
                            }
                        )
                        FabCircle(
                            icon = FeatherIcons.Link2,
                            description = stringResource(R.string.knowledge_relayout),
                            onClick = { layoutSeed++ }
                        )
                        FabCircle(
                            icon = FeatherIcons.Download,
                            description = stringResource(R.string.knowledge_extract),
                            enabled = !busy && !currentSessionId.isNullOrBlank(),
                            onClick = { currentSessionId?.let { viewModel.extractFromSession(it) {} } }
                        )
                        FabCircle(
                            icon = FeatherIcons.Plus,
                            description = stringResource(R.string.knowledge_new),
                            onClick = { showNewEditor = true }
                        )
                    }
                }
            }
        }
    }
    }

    if (showNewEditor || editorTarget != null) {
        KnowledgeEditorDialog(
            entry = editorTarget,
            projects = projects,
            initialProject = (filter as? ProjectFilter.Project)?.path,
            onDismiss = {
                showNewEditor = false
                editorTarget = null
            },
            onDelete = editorTarget?.let { target ->
                {
                    editorTarget = null
                    deleteTarget = target
                }
            },
            onSave = { title, content, tags, projectRoot ->
                viewModel.save(editorTarget?.id, title, content, tags, projectRoot) { ok ->
                    Toast.makeText(
                        context,
                        context.getString(if (ok) R.string.knowledge_saved else R.string.knowledge_save_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                    if (ok) {
                        showNewEditor = false
                        editorTarget = null
                    }
                }
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.knowledge_clear_all)) },
            text = { Text(stringResource(R.string.knowledge_clear_all_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    viewModel.deleteAll()
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.knowledge_delete_confirm)) },
            text = { Text(entry.title) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(entry.id)
                    deleteTarget = null
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

/** 图上的单个记忆节点：白底细边框卡片，标题 + 两行摘要。 */
@Composable
private fun KnowledgeNode(
    entry: KnowledgeEntry,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .width(NODE_WIDTH)
            .height(NODE_HEIGHT)
            .clip(RoundedCornerShape(Radius.xs))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = if (entry.pinned) 1.5.dp else 0.8.dp,
                color = if (entry.pinned) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(Radius.xs)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 10.sp,
            lineHeight = 12.sp
        )
        Text(
            text = entry.content,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            fontSize = 8.sp,
            lineHeight = 10.sp,
            modifier = Modifier.padding(top = 1.dp)
        )
    }
}

/** 侧边栏里的项目区筛选项。 */
@Composable
private fun ProjectFilterRow(
    label: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                else Color.Transparent
            )
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (selected) {
            Icon(
                FeatherIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun FabCircle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 简化力导向布局：斥力 + 共享标签引力 + 向心，迭代 60 轮。
 * 返回每个条目 id 的中心坐标。
 */
private fun computeLayout(
    entries: List<KnowledgeEntry>,
    width: Float,
    height: Float,
    nodeW: Float,
    nodeH: Float
): Map<Long, Offset> {
    if (entries.isEmpty() || width <= 0f || height <= 0f) return emptyMap()
    val n = entries.size
    val cx = width / 2f
    val cy = height / 2f
    val radius = min(width, height) * 0.34f
    // 间隙按节点宽度取比例，不依赖 density（computeLayout 是纯函数，拿不到 LocalDensity）。
    val nodeGap = nodeW * 0.08f
    val ids = entries.map { it.id }
    val pos = HashMap<Long, Offset>(n)
    entries.forEachIndexed { i, entry ->
        val angle = (2.0 * PI * i / n).toFloat()
        pos[entry.id] = Offset(cx + radius * cos(angle), cy + radius * sin(angle))
    }

    val links = computeLinks(entries)
    repeat(60) {
        val disp = HashMap<Long, Offset>(n)
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val a = pos[ids[i]] ?: continue
                val b = pos[ids[j]] ?: continue
                var delta = a - b
                var dist = delta.getDistance()
                if (dist < 1f) {
                    delta = Offset(1f, 0f)
                    dist = 1f
                }
                val force = 9000f / (dist * dist)
                val f = delta / dist * force
                disp[ids[i]] = (disp[ids[i]] ?: Offset.Zero) + f
                disp[ids[j]] = (disp[ids[j]] ?: Offset.Zero) - f
            }
        }
        links.forEach { (a, b) ->
            val pa = pos[a] ?: return@forEach
            val pb = pos[b] ?: return@forEach
            val delta = pb - pa
            val dist = delta.getDistance().coerceAtLeast(1f)
            val force = (dist - 170f) * 0.03f
            val f = delta / dist * force
            disp[a] = (disp[a] ?: Offset.Zero) + f
            disp[b] = (disp[b] ?: Offset.Zero) - f
        }
        ids.forEach { id ->
            val p = pos[id] ?: return@forEach
            disp[id] = (disp[id] ?: Offset.Zero) + (Offset(cx, cy) - p) * 0.012f
        }
        ids.forEach { id ->
            val p = pos[id] ?: return@forEach
            val d = disp[id] ?: Offset.Zero
            val len = d.getDistance()
            val capped = if (len > 18f) d / len * 18f else d
            pos[id] = p + capped
        }
        // 矩形碰撞分离：力导向的平衡距离（约 90px）小于卡片尺寸（132dp），
        // 光靠斥力会让卡片叠在一起看不清，每轮硬推开一次。
        repeat(3) {
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val a = pos[ids[i]] ?: continue
                    val b = pos[ids[j]] ?: continue
                    val dx = a.x - b.x
                    val dy = a.y - b.y
                    val overlapX = nodeW + nodeGap - kotlin.math.abs(dx)
                    val overlapY = nodeH + nodeGap - kotlin.math.abs(dy)
                    if (overlapX <= 0f || overlapY <= 0f) continue
                    // 沿重叠较小的轴推开，位移更小、布局更稳。
                    if (overlapX < overlapY) {
                        val push = overlapX / 2f + 0.5f
                        val sx = if (dx >= 0f) 1f else -1f
                        pos[ids[i]] = a + Offset(sx * push, 0f)
                        pos[ids[j]] = b - Offset(sx * push, 0f)
                    } else {
                        val push = overlapY / 2f + 0.5f
                        val sy = if (dy >= 0f) 1f else -1f
                        pos[ids[i]] = a + Offset(0f, sy * push)
                        pos[ids[j]] = b - Offset(0f, sy * push)
                    }
                }
            }
        }
    }
    return pos
}

/** 共享标签的节点之间连边；每对只连一次，总量封顶避免长会话卡顿。 */
private fun computeLinks(entries: List<KnowledgeEntry>): List<Pair<Long, Long>> {
    val byTag = HashMap<String, MutableList<Long>>()
    entries.forEach { entry ->
        entry.tags.forEach { tag ->
            byTag.getOrPut(tag) { mutableListOf() } += entry.id
        }
    }
    val links = LinkedHashSet<Pair<Long, Long>>()
    byTag.values.forEach { ids ->
        if (ids.size < 2) return@forEach
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val a = minOf(ids[i], ids[j])
                val b = maxOf(ids[i], ids[j])
                links += a to b
                if (links.size >= 400) return links.toList()
            }
        }
    }
    return links.toList()
}

@Composable
private fun KnowledgeEditorDialog(
    entry: KnowledgeEntry?,
    projects: List<String>,
    initialProject: String?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (title: String, content: String, tags: String, projectRoot: String?) -> Unit
) {
    var title by remember(entry) { mutableStateOf(entry?.title.orEmpty()) }
    var content by remember(entry) { mutableStateOf(entry?.content.orEmpty()) }
    var tags by remember(entry) { mutableStateOf(entry?.tags?.joinToString(",").orEmpty()) }
    var project by remember(entry) { mutableStateOf(entry?.projectRoot ?: initialProject) }
    var projectMenuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (entry == null) R.string.knowledge_new else R.string.knowledge_edit_title
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.knowledge_field_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text(stringResource(R.string.knowledge_field_content)) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text(stringResource(R.string.knowledge_field_tags)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Box {
                    OutlinedTextField(
                        value = project?.let { it.trimEnd('/').substringAfterLast('/') }
                            ?: stringResource(R.string.knowledge_project_global),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.knowledge_bind_project)) },
                        trailingIcon = {
                            Icon(
                                FeatherIcons.ChevronDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { projectMenuOpen = true }
                    )
                    DropdownMenu(
                        expanded = projectMenuOpen,
                        onDismissRequest = { projectMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.knowledge_project_global)) },
                            onClick = {
                                project = null
                                projectMenuOpen = false
                            }
                        )
                        projects.forEach { path ->
                            DropdownMenuItem(
                                text = { Text(path) },
                                onClick = {
                                    project = path
                                    projectMenuOpen = false
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title, content, tags, project) }) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text(
                            stringResource(R.string.common_delete),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    )
}
