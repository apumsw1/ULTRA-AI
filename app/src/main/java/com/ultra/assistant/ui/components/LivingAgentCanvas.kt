package com.ultra.assistant.ui.components

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ultra.assistant.evolution.LivingAgentState
import com.ultra.assistant.ui.theme.AmberWarning
import com.ultra.assistant.ui.theme.ArcCyan
import com.ultra.assistant.ui.theme.CrimsonAlert
import com.ultra.assistant.ui.theme.EmeraldVerified
import com.ultra.assistant.ui.theme.NeuralViolet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lifecycle-aware, state-reactive neural core visualization for ULTRA AI.
 * Animates only while Lifecycle is STARTED and adapts geometry, wave frequency,
 * and M3-harmonized neural colors to the active [LivingAgentState] and [voiceLevel].
 */
@Composable
fun LivingAgentCanvas(
    livingState: LivingAgentState,
    voiceLevel: Float = 0f,
    contentDesc: String = "ULTRA living neural core",
    modifier: Modifier = Modifier.size(148.dp)
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val cycleDurationMs = when (livingState) {
        LivingAgentState.IDLE -> 11_000
        LivingAgentState.LISTENING -> 4_200
        LivingAgentState.THINKING -> 3_000
        LivingAgentState.RESEARCHING -> 3_400
        LivingAgentState.CODING -> 2_700
        LivingAgentState.EXECUTING -> 2_300
        LivingAgentState.SPEAKING -> 2_600
        LivingAgentState.ERROR -> 5_500
    }
    val twoPi = (2.0 * PI).toFloat()
    val headlessPreview = LocalInspectionMode.current ||
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
    val phaseRad: Float = if (isStarted && !headlessPreview) {
        val transition = rememberInfiniteTransition(label = "livingNeuralCore")
        val animatedPhase by transition.animateFloat(
            initialValue = 0f,
            targetValue = twoPi,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleDurationMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "livingPhase"
        )
        animatedPhase
    } else {
        0.65f
    }

    val colorPrimary = MaterialTheme.colorScheme.primary
    val colorOnPrimary = MaterialTheme.colorScheme.onPrimary
    val (corePrimary, coreSecondary) = when (livingState) {
        LivingAgentState.IDLE -> ArcCyan to NeuralViolet.copy(alpha = 0.72f)
        LivingAgentState.LISTENING -> ArcCyan to colorPrimary
        LivingAgentState.THINKING -> NeuralViolet to ArcCyan
        LivingAgentState.RESEARCHING -> ArcCyan to EmeraldVerified
        LivingAgentState.CODING -> EmeraldVerified to NeuralViolet
        LivingAgentState.EXECUTING -> EmeraldVerified to ArcCyan
        LivingAgentState.SPEAKING -> EmeraldVerified to colorPrimary
        LivingAgentState.ERROR -> CrimsonAlert to AmberWarning
    }

    val normalizedLevel = (voiceLevel.coerceIn(0f, 12f) / 12f)
    val breath = 0.94f + 0.06f * sin(phaseRad * 2f)
    val voiceBoost = if (livingState == LivingAgentState.LISTENING || livingState == LivingAgentState.SPEAKING) {
        1f + normalizedLevel * 0.22f
    } else {
        1f
    }

    Canvas(
        modifier = modifier.semantics { contentDescription = contentDesc }
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val minDim = minOf(size.width, size.height)
        val coreRadius = minDim * 0.20f * breath * voiceBoost

        // Soft outer neural halo
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    corePrimary.copy(alpha = 0.30f),
                    coreSecondary.copy(alpha = 0.12f),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = minDim * 0.49f
            ),
            radius = minDim * 0.49f,
            center = Offset(cx, cy)
        )

        // Concentric living energy & sonar rings
        val ringCount = if (livingState == LivingAgentState.SPEAKING || livingState == LivingAgentState.LISTENING) 3 else 2
        for (r in 0 until ringCount) {
            val waveOffset = ((phaseRad / (2f * PI.toFloat())) + r * 0.33f) % 1f
            val ringRadius = coreRadius * (1.35f + waveOffset * 0.95f)
            val alpha = (1f - waveOffset) * 0.55f
            drawCircle(
                color = (if (r % 2 == 0) corePrimary else coreSecondary).copy(alpha = alpha),
                radius = ringRadius,
                center = Offset(cx, cy),
                style = Stroke(width = if (r == 0) 2.5f else 1.5f)
            )
        }

        // Synaptic orbital pathways & nodes
        val nodeCount = when (livingState) {
            LivingAgentState.CODING, LivingAgentState.RESEARCHING -> 10
            LivingAgentState.IDLE -> 6
            else -> 8
        }
        val orbitRadiusA = minDim * 0.33f
        val orbitRadiusB = minDim * 0.40f
        val nodePositions = ArrayList<Offset>(nodeCount)
        for (i in 0 until nodeCount) {
            val theta = phaseRad * (if (i % 2 == 0) 1f else -0.8f) + (i * (2f * PI.toFloat() / nodeCount))
            val radius = if (i % 2 == 0) orbitRadiusA else orbitRadiusB
            val px = cx + cos(theta) * radius
            val py = cy + sin(theta) * radius
            nodePositions += Offset(px, py)
        }

        // Synaptic links between adjacent & opposite nodes
        for (i in nodePositions.indices) {
            val a = nodePositions[i]
            val b = nodePositions[(i + 1) % nodePositions.size]
            drawLine(
                color = corePrimary.copy(alpha = 0.24f),
                start = a,
                end = b,
                strokeWidth = 1.4f
            )
            if (livingState in setOf(LivingAgentState.THINKING, LivingAgentState.CODING, LivingAgentState.RESEARCHING)) {
                drawLine(
                    color = coreSecondary.copy(alpha = 0.18f),
                    start = Offset(cx, cy),
                    end = a,
                    strokeWidth = 1.1f
                )
            }
        }

        // Glowing synaptic nodes
        nodePositions.forEachIndexed { idx, pos ->
            val nodeRadius = (minDim * 0.018f) * (1f + 0.35f * sin(phaseRad * 2f + idx))
            drawCircle(
                color = if (idx % 2 == 0) corePrimary else coreSecondary,
                radius = nodeRadius.coerceAtLeast(2.5f),
                center = pos
            )
        }

        // Core luminous sphere
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(colorOnPrimary.copy(alpha = 0.96f), corePrimary, coreSecondary),
                center = Offset(cx - coreRadius * 0.22f, cy - coreRadius * 0.22f),
                radius = coreRadius * 1.2f
            ),
            radius = coreRadius,
            center = Offset(cx, cy)
        )
    }
}
