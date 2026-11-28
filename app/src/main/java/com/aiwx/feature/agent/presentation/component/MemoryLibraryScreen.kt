package com.aiwx.feature.agent.presentation.component

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiwx.core.theme.Radius
import com.aiwx.core.theme.Spacing
import com.aiwx.feature.agent.data.local.entity.MemoryExtractionSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemorySearchSettingsEntity
import com.aiwx.feature.agent.domain.memorygraph.Memory
import com.aiwx.feature.agent.domain.memorygraph.MemoryEdge
import com.aiwx.feature.agent.domain.memorygraph.MemoryScoreMode
import com.aiwx.feature.agent.presentation.MemoryGraphViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Download
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Link2
import compose.icons.feathericons.Maximize2
import compose.icons.feathericons.Menu
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val MEMORY_NODE_WIDTH = 132.dp
private val MEMORY_NODE_HEIGHT = 62.dp
/** 缩小时只画标题一行的紧凑高度。 */
private val MEMORY_NODE_COMPACT_HEIGHT = 22.dp
// 缩放范围对齐 Operit（0.2..5）：节点多时能缩到看清全图，放大时能看清单张卡片。
private const val MEMORY_MIN_SCALE = 0.2f
private const val MEMORY_MAX_SCALE = 5f
/** 单次最多绘制的边数：记忆多时边可能上万条，全画会拖慢 Canvas 且交叉成一片。 */
private const val MAX_RENDERED_EDGES = 400

/**
 * 记忆图谱页（Operit 式）：多记忆空间、文件夹、节点图、混合检索、抽取设置。
 *
 * 布局与交互沿用知识库页的力导向 + 双指缩放 + 碰撞分离，数据层换成
 * `MemoryGraphRepository`（节点/标签/边/重要度/可信度）。
 */
@Composable
internal fun MemoryLibraryScreen(
    viewModel: MemoryGraphViewModel,
    onNavigateBack: () -> Unit
) {
    val spaces by viewModel.spaces.collectAsStateWithLifecycle()
    val spaceId by viewModel.spaceId.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val folder by viewModel.folder.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val edges by viewModel.edges.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val searchHits by viewModel.searchHits.collectAsStateWithLifecycle()
    val searchSettings by viewModel.searchSettings.collectAsStateWithLifecycle()
    val extractionSettings by viewModel.extractionSettings.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var layoutSeed by remember { mutableStateOf(0) }
    var editorTarget by remember { mutableStateOf<Memory?>(null) }
    var showNewEditor by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showNewSpace by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Memory?>(null) }

    val display = if (query.isBlank()) memories else searchHits.map { it.memory }

    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    text = "记忆空间",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(Spacing.lg)
                )
                spaces.forEach { space ->
                    DrawerRow(
                        label = space.name,
                        selected = space.id == spaceId,
                        onClick = {
                            viewModel.setSpace(space.id)
                            scope.launch { drawerState.close() }
                        }
                    )
                }
                DrawerRow(
                    label = "新建记忆空间",
                    selected = false,
                    onClick = {
                        showNewSpace = true
                        scope.launch { drawerState.close() }
                    }
                )
                Spacer(Modifier.height(Spacing.md))
                Text(
                    text = "文件夹",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(Spacing.lg)
                )
                DrawerRow(
                    label = "全部",
                    selected = folder == null,
                    onClick = {
                        viewModel.setFolder(null)
                        scope.launch { drawerState.close() }
                    }
                )
                folders.forEach { path ->
                    DrawerRow(
                        label = path,
                        selected = folder == path,
                        onClick = {
                            viewModel.setFolder(path)
                            scope.launch { drawerState.close() }
                        }
                    )
                }
            }
        }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onNavigateBack) {
                    Icon(FeatherIcons.Menu, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                }
                Text(
                    text = "记忆库",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(Spacing.sm))
                var spaceMenu by remember { mutableStateOf(false) }
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(Radius.sm))
                            .clickable { spaceMenu = true }
                            .padding(horizontal = Spacing.sm, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = spaces.firstOrNull { it.id == spaceId }?.name ?: "默认",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                        )
                        Icon(
                            FeatherIcons.ChevronDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    DropdownMenu(expanded = spaceMenu, onDismissRequest = { spaceMenu = false }) {
                        spaces.forEach { space ->
                            DropdownMenuItem(
                                text = { Text(space.name) },
                                onClick = {
                                    spaceMenu = false
                                    viewModel.setSpace(space.id)
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${display.size} 条",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                    Icon(
                        FeatherIcons.Folder,
                        contentDescription = "空间与文件夹",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(Spacing.xs))
                OutlinedTextField(
                    value = query,
                    onValueChange = viewModel::setQuery,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("搜索记忆...") },
                    singleLine = true,
                    shape = RoundedCornerShape(Radius.sm)
                )
                Spacer(Modifier.width(Spacing.sm))
                IconButton(onClick = { showSettings = true }) {
                    Icon(
                        FeatherIcons.Settings,
                        contentDescription = "记忆设置",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                val nodeWpx = with(density) { MEMORY_NODE_WIDTH.toPx() }
                val nodeHpx = with(density) { MEMORY_NODE_HEIGHT.toPx() }

                // 布局缓存：同一批节点 + 同一画布 + 同一 seed 直接复用上次结果，
                // 进页面立即稳定落图（不再「环形 → 力导向」跳两下，也不重复算几秒）。
                val layoutKey = remember(display, canvasW, canvasH, layoutSeed) {
                    "$spaceId/${display.size}/${display.hashCode()}/${canvasW.toInt()}x${canvasH.toInt()}/$layoutSeed"
                }
                val positions by produceState(
                    initialValue = viewModel.cachedLayout(layoutKey)
                        ?: ringMemoryLayout(display, canvasW, canvasH),
                    keys = *arrayOf(display, canvasW, canvasH, layoutSeed, nodeWpx, nodeHpx)
                ) {
                    viewModel.cachedLayout(layoutKey)?.let {
                        value = it
                        return@produceState
                    }
                    // 未命中缓存才走：先环形（O(n)）保证立即有图，力导向在 Default 线程算。
                    value = ringMemoryLayout(display, canvasW, canvasH)
                    if (display.size > 1) {
                        val settled = withContext(Dispatchers.Default) {
                            computeMemoryLayout(display, canvasW, canvasH, nodeWpx, nodeHpx)
                        }
                        value = settled
                        viewModel.storeLayout(layoutKey, settled)
                    }
                }
                val visibleEdges = remember(edges, display) {
                    val ids = display.map { it.id }.toSet()
                    // 按权重降序取前 N 条：边太多时图上全是交叉线，优先保留强关联。
                    edges.asSequence()
                        .filter { it.sourceId in ids && it.targetId in ids }
                        .sortedByDescending { it.weight }
                        .take(MAX_RENDERED_EDGES)
                        .toList()
                }

                if (display.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (query.isBlank()) "还没有记忆，聊几轮后会自动沉淀" else "没有匹配的记忆",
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
                                    val newScale = (scale * zoomChange).coerceIn(MEMORY_MIN_SCALE, MEMORY_MAX_SCALE)
                                    val next = offset + centroid / oldScale - centroid / newScale -
                                        panChange / oldScale
                                    // 缩放锚定双指中心（公式保证指下内容不跑），clamp 只保证内容仍与视口
                                    // 有交集；固定 ±2 屏的老 clamp 在小 scale 下会把内容拉离手指，表现为
                                    // 「一捏就飞、松手位置乱跳」。
                                    offset = clampMemoryOffset(
                                        next, newScale, canvasW, canvasH,
                                        contentBounds(positions, nodeWpx, nodeHpx)
                                    )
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
                            // 连线随权重定透明度：强关联实、弱关联淡，减少「看不清重点」的交叉线噪声。
                            val maxEdgeWeight = visibleEdges.maxOfOrNull { it.weight }?.coerceAtLeast(0.001f) ?: 1f
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                                visibleEdges.forEach { edge ->
                                    val pa = positions[edge.sourceId] ?: return@forEach
                                    val pb = positions[edge.targetId] ?: return@forEach
                                    val t = (edge.weight / maxEdgeWeight).coerceIn(0f, 1f)
                                    drawLine(
                                        color = Color(0xFF90A4AE).copy(alpha = 0.18f + 0.5f * t),
                                        start = pa,
                                        end = pb,
                                        strokeWidth = 0.8f + 0.8f * t,
                                        pathEffect = if (t >= 0.6f) null else dash
                                    )
                                }
                            }
                            // 视口裁剪：世界坐标 w 落在 [offset, offset+canvas/scale] 内才渲染。
                            // 节点几百上千个时全部挂着 Composable 是卡顿主源，裁剪后绘制量只随可见数量走。
                            val visibleNodes by remember(positions, display) {
                                derivedStateOf {
                                    val left = offset.x - nodeWpx
                                    val right = offset.x + canvasW / scale + nodeWpx
                                    val top = offset.y - nodeHpx
                                    val bottom = offset.y + canvasH / scale + nodeHpx
                                    display.filter { m ->
                                        val p = positions[m.id] ?: return@filter false
                                        p.x >= left && p.x <= right && p.y >= top && p.y <= bottom
                                    }
                                }
                            }
                            // 缩得小时只画标题，卡片变薄、文字渲染量骤减；放大回完整卡片。
                            // 滞回（0.50 进 / 0.62 出）：阈值附近反复横跳会让整屏节点来回重组。
                            var simplified by remember { mutableStateOf(false) }
                            if (!simplified && scale < 0.50f) simplified = true
                            else if (simplified && scale > 0.62f) simplified = false
                            visibleNodes.forEach { memory ->
                                val p = positions[memory.id] ?: return@forEach
                                // 按 id 做 key：记忆增删时只重组变化的节点，避免整张图按位置重建。
                                key(memory.id) {
                                    MemoryNodeCard(
                                        memory = memory,
                                        simplified = simplified,
                                        modifier = Modifier.offset {
                                            IntOffset(
                                                (p.x - nodeWpx / 2f).roundToInt(),
                                                (p.y - nodeHpx / 2f).roundToInt()
                                            )
                                        },
                                        onClick = { editorTarget = memory }
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(Spacing.lg),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                            horizontalAlignment = Alignment.End
                        ) {
                            MemoryFab(
                                icon = FeatherIcons.Maximize2,
                                description = "重置缩放",
                                onClick = {
                                    scale = 1f
                                    offset = Offset.Zero
                                }
                            )
                            MemoryFab(
                                icon = FeatherIcons.Link2,
                                description = "重新布局",
                                onClick = {
                                    layoutSeed++
                                    scale = 1f
                                    offset = Offset.Zero
                                }
                            )
                            MemoryFab(
                                icon = FeatherIcons.Download,
                                description = "立即抽取",
                                enabled = !busy,
                                onClick = viewModel::extractNow
                            )
                            MemoryFab(
                                icon = FeatherIcons.Plus,
                                description = "新建记忆",
                                onClick = { showNewEditor = true }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNewEditor || editorTarget != null) {
        MemoryEditorDialog(
            memory = editorTarget,
            folders = folders,
            initialFolder = folder,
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
            onSave = { title, content, tags, folderPath ->
                viewModel.save(editorTarget?.id, title, content, tags, folderPath) { ok ->
                    Toast.makeText(
                        context,
                        if (ok) "已保存" else "保存失败",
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

    if (showSettings) {
        MemorySettingsDialog(
            settings = searchSettings ?: MemorySearchSettingsEntity(spaceId = spaceId),
            extraction = extractionSettings ?: MemoryExtractionSettingsEntity(),
            onDismiss = { showSettings = false },
            onSave = { settings, extraction ->
                viewModel.saveSearchSettings(settings)
                viewModel.saveExtractionSettings(extraction)
                showSettings = false
            },
            onPrune = viewModel::pruneLowValue
        )
    }

    if (showNewSpace) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewSpace = false },
            title = { Text("新建记忆空间") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.createSpace(name)
                    showNewSpace = false
                }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewSpace = false }) { Text("取消") }
            }
        )
    }

    deleteTarget?.let { memory ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除记忆") },
            text = { Text(memory.title) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(memory.id)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun MemoryNodeCard(
    memory: Memory,
    modifier: Modifier = Modifier,
    simplified: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .width(MEMORY_NODE_WIDTH)
            .height(if (simplified) MEMORY_NODE_COMPACT_HEIGHT else MEMORY_NODE_HEIGHT)
            .clip(RoundedCornerShape(Radius.xs))
            .background(
                if (memory.importance >= 0.7f) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface
            )
            .border(
                width = if (memory.importance >= 0.7f) 1.2.dp else 0.6.dp,
                color = if (memory.importance >= 0.7f) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(Radius.xs)
            )
            // 用 detectTapGestures 而不是 clickable：clickable 会消费 down 事件，
            // 双指缩放时第一根手指按在卡片上就收不到完整手势，表现为「手指收缩放不了」。
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }
            .padding(horizontal = 6.dp, vertical = if (simplified) 2.dp else 4.dp)
    ) {
        Text(
            text = memory.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 10.sp,
            lineHeight = 12.sp
        )
        if (!simplified) {
            Text(
                text = memory.content,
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
}

@Composable
private fun DrawerRow(label: String, selected: Boolean, onClick: () -> Unit) {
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
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
private fun MemoryFab(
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

@Composable
private fun MemoryEditorDialog(
    memory: Memory?,
    folders: List<String>,
    initialFolder: String?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (title: String, content: String, tags: List<String>, folderPath: String?) -> Unit
) {
    var title by remember(memory) { mutableStateOf(memory?.title.orEmpty()) }
    var content by remember(memory) { mutableStateOf(memory?.content.orEmpty()) }
    var tags by remember(memory) { mutableStateOf("") }
    var folder by remember(memory) { mutableStateOf(memory?.folderPath ?: initialFolder.orEmpty()) }
    var folderMenu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (memory == null) "新建记忆" else "编辑记忆") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("内容") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("标签（逗号分隔）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Box {
                    OutlinedTextField(
                        value = folder.ifBlank { "未分类" },
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("文件夹") },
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
                            .clickable { folderMenu = true }
                    )
                    DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("未分类") },
                            onClick = {
                                folder = ""
                                folderMenu = false
                            }
                        )
                        folders.forEach { path ->
                            DropdownMenuItem(
                                text = { Text(path) },
                                onClick = {
                                    folder = path
                                    folderMenu = false
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    title,
                    content,
                    tags.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    folder.takeIf { it.isNotBlank() }
                )
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun MemorySettingsDialog(
    settings: MemorySearchSettingsEntity,
    extraction: MemoryExtractionSettingsEntity,
    onDismiss: () -> Unit,
    onSave: (MemorySearchSettingsEntity, MemoryExtractionSettingsEntity) -> Unit,
    onPrune: () -> Unit
) {
    var keywordWeight by remember(settings) { mutableStateOf(settings.keywordWeight) }
    var tagWeight by remember(settings) { mutableStateOf(settings.tagWeight) }
    var vectorWeight by remember(settings) { mutableStateOf(settings.vectorWeight) }
    var edgeWeight by remember(settings) { mutableStateOf(settings.edgeWeight) }
    var interval by remember(settings) { mutableStateOf(settings.autoSaveIntervalMinutes.toFloat()) }
    var customRules by remember(settings) { mutableStateOf(settings.customRules) }
    var cloudEnabled by remember(settings) { mutableStateOf(settings.cloudEmbeddingEnabled) }
    var cloudEndpoint by remember(settings) { mutableStateOf(settings.cloudEmbeddingEndpoint) }
    var cloudApiKey by remember(settings) { mutableStateOf(settings.cloudEmbeddingApiKey) }
    var cloudModel by remember(settings) { mutableStateOf(settings.cloudEmbeddingModel) }
    var followChat by remember(extraction) { mutableStateOf(extraction.followChatModel) }
    var providerId by remember(extraction) { mutableStateOf(extraction.providerId) }
    var model by remember(extraction) { mutableStateOf(extraction.model) }
    var scoreMode by remember(settings) { mutableStateOf(settings.scoreMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记忆设置") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text("检索权重", fontWeight = FontWeight.SemiBold)
                WeightSlider("关键词", keywordWeight) { keywordWeight = it }
                WeightSlider("标签", tagWeight) { tagWeight = it }
                WeightSlider("语义", vectorWeight) { vectorWeight = it }
                WeightSlider("图传播", edgeWeight) { edgeWeight = it }

                Text("打分模式", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    listOf(
                        MemoryScoreMode.BALANCED to "均衡",
                        MemoryScoreMode.KEYWORD_FIRST to "关键词",
                        MemoryScoreMode.SEMANTIC_FIRST to "语义"
                    ).forEach { (mode, label) ->
                        TextButton(onClick = { scoreMode = mode.name }) {
                            Text(
                                label,
                                color = if (scoreMode == mode.name) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text("自动保存间隔：${interval.toInt()} 分钟", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = interval,
                    onValueChange = { interval = it },
                    valueRange = 1f..30f,
                    steps = 28
                )

                TextButton(onClick = onPrune) {
                    Text("清理低价值记忆（低重要度 + 90 天未访问）")
                }

                OutlinedTextField(
                    value = customRules,
                    onValueChange = { customRules = it },
                    label = { Text("自定义提取规则") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("云 Embedding（语义检索）", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = cloudEnabled, onCheckedChange = { cloudEnabled = it })
                    Spacer(Modifier.width(Spacing.sm))
                    Text("启用", style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(
                    value = cloudEndpoint,
                    onValueChange = { cloudEndpoint = it },
                    label = { Text("Endpoint") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cloudApiKey,
                    onValueChange = { cloudApiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cloudModel,
                    onValueChange = { cloudModel = it },
                    label = { Text("模型名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("抽取模型", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = followChat, onCheckedChange = { followChat = it })
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        if (followChat) "跟随当前默认模型" else "指定模型",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (!followChat) {
                    OutlinedTextField(
                        value = providerId,
                        onValueChange = { providerId = it },
                        label = { Text("Provider ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("模型名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    settings.copy(
                        scoreMode = scoreMode,
                        keywordWeight = keywordWeight,
                        tagWeight = tagWeight,
                        vectorWeight = vectorWeight,
                        edgeWeight = edgeWeight,
                        autoSaveIntervalMinutes = interval.toInt().coerceIn(1, 30),
                        customRules = customRules,
                        cloudEmbeddingEnabled = cloudEnabled,
                        cloudEmbeddingEndpoint = cloudEndpoint,
                        cloudEmbeddingApiKey = cloudApiKey,
                        cloudEmbeddingModel = cloudModel
                    ),
                    extraction.copy(
                        followChatModel = followChat,
                        providerId = providerId,
                        model = model
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun WeightSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    Column {
        Text("$label：${"%.1f".format(value)}", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = 0f..20f
        )
    }
}

/**
 * 把 offset 限制在「内容与视口至少相交 80 物理 px」的范围内：内容可以大幅滑出屏幕，
 * 但永远拖不丢——随便往哪个方向拖，总能拖回来。旧版固定 ±2 屏的边界与 scale 无关，
 * 缩小后世界坐标变宽，同样的手势会被 clamp 卡住，缩放锚点随之漂移。
 */
private fun clampMemoryOffset(
    offset: Offset,
    scale: Float,
    width: Float,
    height: Float,
    bounds: Rect?
): Offset {
    if (width <= 0f || height <= 0f || scale <= 0f) return offset
    if (bounds == null || bounds.isEmpty) return offset
    val minVisible = 80f / scale
    val minX = bounds.left - (width / scale - minVisible)
    val maxX = bounds.right - minVisible
    val minY = bounds.top - (height / scale - minVisible)
    val maxY = bounds.bottom - minVisible
    return Offset(
        if (minX <= maxX) offset.x.coerceIn(minX, maxX) else offset.x,
        if (minY <= maxY) offset.y.coerceIn(minY, maxY) else offset.y
    )
}

/** 当前布局的内容包围盒（世界坐标）；无节点返回 null。 */
private fun contentBounds(
    positions: Map<Long, Offset>,
    nodeWpx: Float,
    nodeHpx: Float
): Rect? {
    if (positions.isEmpty()) return null
    var left = Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    positions.values.forEach { p ->
        if (p.x - nodeWpx / 2f < left) left = p.x - nodeWpx / 2f
        if (p.y - nodeHpx / 2f < top) top = p.y - nodeHpx / 2f
        if (p.x + nodeWpx / 2f > right) right = p.x + nodeWpx / 2f
        if (p.y + nodeHpx / 2f > bottom) bottom = p.y + nodeHpx / 2f
    }
    return Rect(left, top, right, bottom)
}

/** 环形初始布局：O(n)，用于进入页面立即出图，也作为力导向的起点。 */
private fun ringMemoryLayout(
    entries: List<Memory>,
    width: Float,
    height: Float
): Map<Long, Offset> {
    if (entries.isEmpty() || width <= 0f || height <= 0f) return emptyMap()
    val n = entries.size
    val cx = width / 2f
    val cy = height / 2f
    val radius = min(width, height) * 0.34f
    val pos = HashMap<Long, Offset>(n)
    entries.forEachIndexed { i, entry ->
        val angle = (2.0 * PI * i / n).toFloat()
        pos[entry.id] = Offset(cx + radius * cos(angle), cy + radius * sin(angle))
    }
    return pos
}

/** 力导向 + 矩形碰撞分离，与知识库页同一套参数。 */
private fun computeMemoryLayout(
    entries: List<Memory>,
    width: Float,
    height: Float,
    nodeW: Float,
    nodeH: Float
): Map<Long, Offset> {
    if (entries.isEmpty() || width <= 0f || height <= 0f) return emptyMap()
    val n = entries.size
    val cx = width / 2f
    val cy = height / 2f
    val nodeGap = nodeW * 0.08f
    val ids = entries.map { it.id }
    val pos = HashMap(ringMemoryLayout(entries, width, height))

    // 迭代与碰撞轮次：布局在后台线程算，不必为性能牺牲分离度。
    // 上一版把 n>400 降到 15 轮/1 轮碰撞，结果卡片大面积重叠；这里恢复足够轮次。
    // 斥力/碰撞都走空间网格（只看 3×3 邻域），O(n²) 降到 O(n×k)，n=1000 也秒级出图。
    val iterations = when {
        n <= 800 -> 100
        n <= 1500 -> 60
        else -> 40
    }
    val collisionPasses = when {
        n <= 500 -> 3
        n <= 1500 -> 1
        else -> 1
    }

    // 参数对齐 Operit 的 GraphVisualizer：斥力 380000（原来 9000 太弱，节点挤成一团后
    // 靠碰撞分离硬推开，所以铺满屏幕）、向心力 0.005、单轮位移上限 50。
    // 网格边长取 2.4×节点宽：超过这个距离的斥力（380000/dist²）已小于位移噪声，可忽略。
    val repulsionCell = nodeW * 2.4f
    repeat(iterations) {
        val grid = buildSpatialIndex(pos, ids, repulsionCell)
        val disp = HashMap<Long, Offset>(n)
        for (i in 0 until n) {
            val a = pos[ids[i]] ?: continue
            val gcx = floor(a.x / repulsionCell).toInt()
            val gcy = floor(a.y / repulsionCell).toInt()
            var fx = 0f
            var fy = 0f
            for (dx in -1..1) for (dy in -1..1) {
                val bucket = grid[spatialKey(gcx + dx, gcy + dy)] ?: continue
                for (j in bucket) {
                    val b = pos[ids[j]] ?: continue
                    var delta = a - b
                    var dist = delta.getDistance()
                    if (dist < 1f) {
                        delta = Offset(1f, 0f)
                        dist = 1f
                    }
                    val force = 380000f / (dist * dist)
                    val f = delta / dist * force
                    // 只累加到自身：i 与 j 互为邻居时各算一次，总量等价于原来每对双向各一次。
                    disp[ids[i]] = (disp[ids[i]] ?: Offset.Zero) + f
                }
            }
        }
        ids.forEach { id ->
            val p = pos[id] ?: return@forEach
            disp[id] = (disp[id] ?: Offset.Zero) + (Offset(cx, cy) - p) * 0.005f
        }
        ids.forEach { id ->
            val p = pos[id] ?: return@forEach
            val d = disp[id] ?: Offset.Zero
            val len = d.getDistance()
            val capped = if (len > 50f) d / len * 50f else d
            pos[id] = p + capped
        }
        repeat(collisionPasses) {
            separateOverlaps(pos, ids, nodeW, nodeH, nodeGap, maxPasses = 1)
        }
    }
    // 力导向结束后再单独收敛碰撞：斥力会把节点推回重叠区，只靠每轮 3 次不够。
    separateOverlaps(pos, ids, nodeW, nodeH, nodeGap, maxPasses = 30)
    return pos
}

/** 网格 cell 键：把 (col,row) 折成一个 Long 键，负坐标也唯一。 */
private fun spatialKey(col: Int, row: Int): Long =
    (col.toLong() shl 32) or (row.toLong() and 0xFFFFFFFFL)

/** 空间网格索引：节点按 cell 分桶，供斥力/碰撞只遍历邻域。 */
private fun buildSpatialIndex(
    pos: HashMap<Long, Offset>,
    ids: List<Long>,
    cell: Float
): HashMap<Long, MutableList<Int>> {
    val grid = HashMap<Long, MutableList<Int>>()
    if (cell <= 0f) {
        grid[0L] = (ids.indices).toMutableList()
        return grid
    }
    for (i in ids.indices) {
        val p = pos[ids[i]] ?: continue
        val key = spatialKey(floor(p.x / cell).toInt(), floor(p.y / cell).toInt())
        grid.getOrPut(key) { mutableListOf() }.add(i)
    }
    return grid
}

/**
 * 矩形碰撞分离：把重叠的卡片沿重叠较小的轴推开，直到不再重叠或达到轮次上限。
 *
 * 返回前会一直跑到某一轮没有任何重叠为止，避免卡片叠在一起。
 */
private fun separateOverlaps(
    pos: HashMap<Long, Offset>,
    ids: List<Long>,
    nodeW: Float,
    nodeH: Float,
    nodeGap: Float,
    maxPasses: Int
) {
    val n = ids.size
    if (n < 2) return
    // 重叠只可能发生在 ±(nodeW/nodeH) 距离内，网格 cell 取 nodeW+gap，查 3×3 邻域。
    val cell = (nodeW + nodeGap).coerceAtLeast(nodeH + nodeGap).coerceAtLeast(1f)
    repeat(maxPasses) {
        val grid = buildSpatialIndex(pos, ids, cell)
        var moved = false
        for (i in 0 until n) {
            val a = pos[ids[i]] ?: continue
            val gcx = floor(a.x / cell).toInt()
            val gcy = floor(a.y / cell).toInt()
            for (dx in -1..1) for (dy in -1..1) {
                val bucket = grid[spatialKey(gcx + dx, gcy + dy)] ?: continue
                for (j in bucket) {
                    if (j <= i) continue
                    val b = pos[ids[j]] ?: continue
                    val ddx = a.x - b.x
                    val ddy = a.y - b.y
                    val overlapX = nodeW + nodeGap - abs(ddx)
                    val overlapY = nodeH + nodeGap - abs(ddy)
                    if (overlapX <= 0f || overlapY <= 0f) continue
                    moved = true
                    if (overlapX < overlapY) {
                        val push = overlapX / 2f + 0.5f
                        val sx = if (ddx >= 0f) 1f else -1f
                        pos[ids[i]] = pos[ids[i]]!! + Offset(sx * push, 0f)
                        pos[ids[j]] = pos[ids[j]]!! - Offset(sx * push, 0f)
                    } else {
                        val push = overlapY / 2f + 0.5f
                        val sy = if (ddy >= 0f) 1f else -1f
                        pos[ids[i]] = pos[ids[i]]!! + Offset(0f, sy * push)
                        pos[ids[j]] = pos[ids[j]]!! - Offset(0f, sy * push)
                    }
                }
            }
        }
        if (!moved) return
    }
}
