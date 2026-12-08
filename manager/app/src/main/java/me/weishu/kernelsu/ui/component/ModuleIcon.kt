package me.weishu.kernelsu.ui.component

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.model.Module
import me.weishu.kernelsu.ui.util.AppIconCache
import me.weishu.kernelsu.ui.util.module.ModuleIconFiles
import me.weishu.kernelsu.ui.util.module.RegistryIconCache

/**
 * Icon in front of an installed module's name, from the first source that resolves:
 *
 * 1. an icon file the module ships -- `webuiIcon` / `actionIcon` from its `module.prop`, else a
 *    conventional `icon.png` / `webroot/icon.png` inside its directory ([ModuleIconFiles]);
 * 2. the icon of the module's verified companion app;
 * 3. the registry icon of the module;
 * 4. the project icon the manager bundles for it.
 *
 * Sources 1 and 3 cover every module -- an icon file the module ships, or its registry entry -- so a
 * module only needs an icon to be shown with one. Nothing is inferred from a module id: the companion
 * table lists only packages a project really declares, and it adds icons without gating the others.
 * Renders nothing when every source is missing, so the card keeps its layout. The companion app is
 * looked up off the main thread and resolved again whenever the manager resumes, so an app that was
 * updated or removed meanwhile is picked up. While the source that can win is still loading the slot
 * stays empty, so a lower-priority icon never flashes before it.
 */
@Composable
fun ModuleIcon(
    module: Module,
    repoIconUrl: String?,
    localIconPath: String?,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
) {
    when (val shipped = rememberShippedIcon(module, localIconPath, size)) {
        ShippedIcon.Loading -> Unit
        is ShippedIcon.Loaded -> ModuleImage(shipped.bitmap, module.name, modifier, size)
        ShippedIcon.None -> CompanionOrRegistryIcon(module, repoIconUrl, modifier, size)
    }
}

@Composable
private fun ModuleImage(bitmap: Bitmap, contentDescription: String?, modifier: Modifier, size: Dp) {
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = contentDescription,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp)),
    )
}

private sealed interface ShippedIcon {
    data object Loading : ShippedIcon
    data object None : ShippedIcon
    data class Loaded(val bitmap: Bitmap) : ShippedIcon
}

/**
 * The icon file the module itself ships: the path it declares in `module.prop`, or the one
 * [ModuleIconFiles] found in its directory.
 */
@Composable
private fun rememberShippedIcon(module: Module, localIconPath: String?, size: Dp): ShippedIcon {
    val path = module.webUiIconPath ?: module.actionIconPath ?: localIconPath ?: return ShippedIcon.None
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    // The module version is part of the key: an update bumps versionCode, which is what makes a
    // replaced icon file be read again instead of being served from the bitmap cache.
    val cacheKey = remember(module.id, module.versionCode, path, sizePx) {
        "${module.id}:${module.versionCode}:$sizePx:$path"
    }
    val resumeCount = rememberResumeCount()
    val state by produceState<ShippedIcon>(ShippedIcon.Loading, cacheKey, resumeCount) {
        value = withContext(Dispatchers.IO) { ModuleIconFiles.loadBitmap(context, path, cacheKey) }
            ?.let(ShippedIcon::Loaded) ?: ShippedIcon.None
    }
    return state
}

private sealed interface CompanionApp {
    data object Pending : CompanionApp
    data object Absent : CompanionApp
    data class Found(val info: ApplicationInfo) : CompanionApp
}

@Composable
private fun CompanionOrRegistryIcon(
    module: Module,
    repoIconUrl: String?,
    modifier: Modifier,
    size: Dp,
) {
    val bundledIcon = ModuleIconCatalog.bundledIcon(module.id)
    val fallback: (@Composable () -> Unit)? = bundledIcon?.let { res ->
        { BundledIcon(res, modifier, size) }
    }
    val companionPackage = remember(module.id) { ModuleIconCatalog.companionPackage(module.id) }

    when (val companion = rememberCompanionApp(companionPackage)) {
        CompanionApp.Pending -> Unit
        CompanionApp.Absent -> CachedRegistryIcon(
            url = repoIconUrl,
            modifier = modifier,
            size = size,
            fallback = fallback,
        )
        is CompanionApp.Found -> when (val state = rememberAppIcon(companion.info, size)) {
            is AppIconState.Loaded -> ModuleImage(state.bitmap, module.name, modifier, size)
            AppIconState.Loading -> Unit
            AppIconState.Missing -> CachedRegistryIcon(
                url = repoIconUrl,
                modifier = modifier,
                size = size,
                fallback = fallback,
            )
        }
    }
}

@Composable
private fun rememberCompanionApp(packageName: String?): CompanionApp {
    if (packageName == null) return CompanionApp.Absent
    val context = LocalContext.current
    val state = remember(packageName) { mutableStateOf<CompanionApp>(CompanionApp.Pending) }
    val resumeCount = rememberResumeCount()

    // Nothing is kept across resumes: a companion app can only be installed, updated or removed while
    // the manager is in the background, so a resume is where the previous answer may be stale. The
    // last icon stays on screen until the fresh answer arrives.
    LaunchedEffect(packageName, resumeCount) {
        state.value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
        }?.let(CompanionApp::Found) ?: CompanionApp.Absent
    }
    return state.value
}

/** Increments every time the host lifecycle reaches resumed, i.e. when the user comes back. */
@Composable
private fun rememberResumeCount(): Int {
    val lifecycleOwner = LocalLifecycleOwner.current
    var count by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) count++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return count
}

private sealed interface AppIconState {
    data object Loading : AppIconState
    data object Missing : AppIconState
    data class Loaded(val bitmap: Bitmap) : AppIconState
}

@Composable
private fun rememberAppIcon(applicationInfo: ApplicationInfo, size: Dp): AppIconState {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    // Deliberately not keyed: the bitmap resolved for the previous key stays on screen until the
    // current one is resolved, so an updated app does not blank its icon while the new one loads.
    val state = remember {
        mutableStateOf<AppIconState>(
            AppIconCache.getCached(applicationInfo, sizePx)
                ?.let(AppIconState::Loaded) ?: AppIconState.Loading
        )
    }

    LaunchedEffect(applicationInfo, sizePx) {
        // Always resolve for the current key: a remembered Loaded bitmap may belong to an older
        // application info (updated app) or to another size.
        val cached = AppIconCache.getCached(applicationInfo, sizePx)
        state.value = if (cached != null) {
            AppIconState.Loaded(cached)
        } else {
            withContext(Dispatchers.IO) {
                runCatching { AppIconCache.loadIcon(context, applicationInfo, sizePx) }.getOrNull()
            }?.let(AppIconState::Loaded) ?: AppIconState.Missing
        }
    }
    return state.value
}

@Composable
private fun BundledIcon(@DrawableRes res: Int, modifier: Modifier, size: Dp) {
    Image(
        painter = painterResource(res),
        contentDescription = null,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp)),
    )
}

/**
 * Registry icon for the module list, rendered from [RegistryIconCache] only -- memory, then disk,
 * never the network. The list's explicit "refresh icons" action (ModuleViewModel.refreshRegistryIcons)
 * is the only thing that downloads icons.
 *
 * [RegistryIconCache.revision] is read here so a row that resolved to "no icon" before a refresh
 * resolves again afterwards: its URL does not change, so nothing else would re-run the effect.
 */
@Composable
private fun CachedRegistryIcon(
    url: String?,
    modifier: Modifier,
    size: Dp,
    fallback: (@Composable () -> Unit)?,
) {
    val revision = RegistryIconCache.revision
    val state by produceState<RegistryIconState>(
        initialValue = when {
            url == null -> RegistryIconState.Missing
            else -> RegistryIconCache.get(url)?.let(RegistryIconState::Loaded) ?: RegistryIconState.Loading
        },
        url,
        revision,
    ) {
        if (url != null && value !is RegistryIconState.Loaded) {
            value = RegistryIconCache.loadCached(url)?.let(RegistryIconState::Loaded)
                ?: RegistryIconState.Missing
        }
    }
    when (val icon = state) {
        is RegistryIconState.Loaded -> Image(
            bitmap = icon.bitmap,
            contentDescription = null,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(6.dp)),
        )
        RegistryIconState.Missing -> fallback?.invoke()
        RegistryIconState.Loading -> Unit
    }
}

private sealed interface RegistryIconState {
    data object Loading : RegistryIconState
    data object Missing : RegistryIconState
    data class Loaded(val bitmap: ImageBitmap) : RegistryIconState
}