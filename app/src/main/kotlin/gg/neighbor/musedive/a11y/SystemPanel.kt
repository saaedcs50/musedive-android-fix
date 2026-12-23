package gg.neighbor.musedive.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.core.command.OwnerPolicy

/** The package a window counts as for the owner's blocked list: System UI panels get [OwnerPolicy.SYSTEM_PANEL]. */
internal fun policyPackage(window: AccessibilityWindowInfo, packageName: String?, display: DisplayInfo): String? {
    val bounds = Rect().also(window::getBoundsInScreen)
    val d = display.density().toDouble()
    val panel = OwnerPolicy.isSystemPanel(packageName, bounds.width() / d, bounds.height() / d, display.sizeDp().x)
    return if (panel) OwnerPolicy.SYSTEM_PANEL else packageName
}
