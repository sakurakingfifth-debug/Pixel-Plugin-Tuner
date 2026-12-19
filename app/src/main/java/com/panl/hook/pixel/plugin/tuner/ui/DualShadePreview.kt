package com.panl.hook.pixel.plugin.tuner.ui

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.panl.hook.pixel.plugin.tuner.R

/**
 * The native Pixel Settings "Notifications & Quick Settings" illustration.
 *
 * The four Lottie files are copied verbatim from SettingsGoogle.apk
 * (res/raw/lottie_shade_panels_*). Settings exports them with the baseline
 * Material dark roles; [recolorLottie] substitutes the current dynamic
 * ColorScheme roles by their RGB values so the preview follows the app's
 * Material You light/dark palette.
 */
@Composable
internal fun DualShadePreview(enabled: Boolean) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rawRes = when {
        enabled && rtl -> R.raw.lottie_shade_panels_separate_rtl
        enabled -> R.raw.lottie_shade_panels_separate_ltr
        rtl -> R.raw.lottie_shade_panels_combined_rtl
        else -> R.raw.lottie_shade_panels_combined_ltr
    }

    val json = remember(
        rawRes,
        scheme.primary,
        scheme.onPrimary,
        scheme.onPrimaryContainer,
        scheme.secondaryContainer,
        scheme.surface,
        scheme.outline,
        scheme.tertiaryFixedDim,
        scheme.onTertiaryFixed,
    ) {
        val template = context.resources.openRawResource(rawRes)
            .bufferedReader()
            .use { it.readText() }
        recolorLottie(template, scheme)
    }

    val composition by rememberLottieComposition(
        LottieCompositionSpec.JsonString(json),
    )
    val progress by animateLottieCompositionAsState(
        composition = composition,
        iterations = LottieConstants.IterateForever,
    )
    LottieAnimation(
        composition = composition,
        progress = { progress },
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(412f / 300f),
        contentScale = ContentScale.Fit,
    )
}

private fun recolorLottie(json: String, scheme: ColorScheme): String {
    var result = json

    fun replace(oldRgb: String, newColor: androidx.compose.ui.graphics.Color) {
        val pattern = Regex("\\[\\s*$oldRgb\\s*,\\s*1(?:\\.0)?\\s*\\]")
        val replacement = "[${newColor.red},${newColor.green},${newColor.blue},1]"
        result = result.replace(pattern, replacement)
    }

    replace(
        "0\\.298039227724\\s*,\\s*0\\.121568627656\\s*,\\s*0\\.286274522543",
        scheme.onPrimary,
    )
    replace(
        "1\\s*,\\s*0\\.823529422283\\s*,\\s*0\\.964705884457",
        scheme.onPrimaryContainer,
    )
    replace(
        "0\\.196078449488\\s*,\\s*0\\.070588238537\\s*,\\s*0\\.031372550875",
        scheme.onTertiaryFixed,
    )
    replace(
        "0\\.603921592236\\s*,\\s*0\\.552941203117\\s*,\\s*0\\.584313750267",
        scheme.outline,
    )
    replace(
        "0\\.878431432387\\s*,\\s*0\\.701960784314\\s*,\\s*0\\.847058883368",
        scheme.primary,
    )
    replace(
        "0\\.396078461292\\s*,\\s*0\\.211764720842\\s*,\\s*0\\.380392186782",
        scheme.secondaryContainer,
    )
    replace(
        "0\\.396078437567\\s*,\\s*0\\.211764708161\\s*,\\s*0\\.380392163992",
        scheme.secondaryContainer,
    )
    replace(
        "0\\.090196080506\\s*,\\s*0\\.070588238537\\s*,\\s*0\\.086274512112",
        scheme.surface,
    )
    replace(
        "0\\.960784375668\\s*,\\s*0\\.721568644047\\s*,\\s*0\\.654901981354",
        scheme.tertiaryFixedDim,
    )
    return result
}
