package io.github.mouse233.localsendkotlin.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Keeps system bars visually continuous with the app chrome on gesture and button navigation. */
object SystemBars {
    @Suppress("DEPRECATION")
    fun apply(activity: Activity) {
        val window = activity.window
        val primary = ThemeColors.primaryColor(activity)
        val dark = ThemeColors.isDark(activity)
        val background = ThemeColors.backgroundColor(activity)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyEdgeToEdge(activity, primary, background, dark)
            return
        }

        val navigationBackground = navigationBarColor(background, dark, Build.VERSION.SDK_INT)
        window.statusBarColor = primary
        window.navigationBarColor = navigationBackground
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.navigationBarDividerColor = navigationBackground
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        var flags = window.decorView.systemUiVisibility
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags = if (ThemeColors.foregroundColor(primary) == Color.BLACK) {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            } else {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = if (dark) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        window.decorView.systemUiVisibility = flags
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @Suppress("DEPRECATION")
    private fun applyEdgeToEdge(activity: Activity, primary: Int, background: Int, dark: Boolean) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.isNavigationBarContrastEnforced = false
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = ThemeColors.foregroundColor(primary) == Color.BLACK
        controller.isAppearanceLightNavigationBars = !dark

        val content = activity.findViewById<View>(android.R.id.content)
        val systemInsets = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        var statusBarHeight = -1
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val safeArea = insets.getInsets(systemInsets or WindowInsetsCompat.Type.ime())
            val topInset = insets.getInsets(systemInsets).top
            if (statusBarHeight != topInset) {
                statusBarHeight = topInset
                view.background = LayerDrawable(arrayOf(ColorDrawable(background), ColorDrawable(primary))).apply {
                    setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
                    setLayerHeight(1, topInset)
                }
            }
            view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(content)
    }

    /**
     * Android 7.1 and lower cannot request dark navigation-bar icons. Keep the
     * navigation background dark there so the system's white button icons stay
     * readable in the app's light theme.
     */
    internal fun navigationBarColor(background: Int, dark: Boolean, sdkInt: Int): Int =
        if (!dark && sdkInt < Build.VERSION_CODES.O) Color.BLACK else background
}
