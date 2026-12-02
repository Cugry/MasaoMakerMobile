package jp.masaomaker

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Modal content occupies one clear region of a separating/occluding fold. Bounds are window-relative. */
@Composable internal fun Modifier.avoidDialogHinge(): Modifier {
    val hinge = currentWindowAdaptiveInfo().windowPosture.hingeList.firstOrNull { it.isSeparating || it.isOccluding } ?: return this
    val density = LocalDensity.current; val configuration = LocalConfiguration.current
    return with(density) {
        if(hinge.isVertical) {
            val left = hinge.bounds.left.toDp().coerceIn(0.dp, configuration.screenWidthDp.dp)
            val right = hinge.bounds.right.toDp().coerceIn(0.dp, configuration.screenWidthDp.dp)
            if(left > configuration.screenWidthDp.dp - right) padding(end = configuration.screenWidthDp.dp - left) else padding(start = right)
        } else {
            val top = hinge.bounds.top.toDp().coerceIn(0.dp, configuration.screenHeightDp.dp)
            val bottom = hinge.bounds.bottom.toDp().coerceIn(0.dp, configuration.screenHeightDp.dp)
            if(top > configuration.screenHeightDp.dp - bottom) padding(bottom = configuration.screenHeightDp.dp - top) else padding(top = bottom)
        }
    }
}
