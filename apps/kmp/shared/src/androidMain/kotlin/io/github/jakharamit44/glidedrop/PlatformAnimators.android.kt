package io.github.jakharamit44.glidedrop

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
actual fun rememberPlatformAnimatorsEnabled(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = ValueAnimator.areAnimatorsEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        val scaleListener = if (Build.VERSION.SDK_INT >= 33) {
            ValueAnimator.DurationScaleChangeListener { scale ->
                enabled = scale > 0f && ValueAnimator.areAnimatorsEnabled()
            }.also { ValueAnimator.registerDurationScaleChangeListener(it) }
        } else {
            null
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (Build.VERSION.SDK_INT >= 33 && scaleListener != null) {
                ValueAnimator.unregisterDurationScaleChangeListener(scaleListener)
            }
        }
    }
    return enabled
}
