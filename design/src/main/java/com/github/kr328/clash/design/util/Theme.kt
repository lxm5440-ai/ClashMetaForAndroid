package com.github.kr328.clash.design.util

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import com.github.kr328.clash.common.compat.getDrawableCompat
import com.github.kr328.clash.design.R

interface ClickableScope {
    fun focusable(defaultValue: Boolean): Boolean
    fun clickable(defaultValue: Boolean): Boolean
    fun background(): Drawable?
    fun foreground(): Drawable?
}

val Context.selectableItemBackground: Drawable?
    get() {
        return getDrawableCompat(resolveThemedResourceId(android.R.attr.selectableItemBackground))
    }

fun Context.resolveClickableAttrs(
    attributeSet: AttributeSet?,
    @AttrRes defaultAttrRes: Int = 0,
    @StyleRes defaultStyleRes: Int = 0,
    block: ClickableScope.() -> Unit,
) {
    theme.obtainStyledAttributes(
        attributeSet,
        R.styleable.Clickable,
        defaultAttrRes,
        defaultStyleRes
    ).apply {
        val impl = object : ClickableScope {
            override fun focusable(defaultValue: Boolean): Boolean {
                return getBoolean(R.styleable.Clickable_android_focusable, defaultValue)
            }

            override fun clickable(defaultValue: Boolean): Boolean {
                return getBoolean(R.styleable.Clickable_android_clickable, defaultValue)
            }

            override fun background(): Drawable? {
                return getDrawable(R.styleable.Clickable_android_background)
            }

            override fun foreground(): Drawable? {
                return getDrawable(R.styleable.Clickable_android_focusable)
            }

        }

        impl.apply(block)

        recycle()
    }
}

fun Context.resolveThemedColor(@AttrRes resId: Int): Int {
    return TypedValue().apply {
        theme.resolveAttribute(resId, this, true)
    }.data
}

fun Context.resolveThemedBoolean(@AttrRes resId: Int): Boolean {
    return TypedValue().apply {
        theme.resolveAttribute(resId, this, true)
    }.data != 0
}

fun Context.resolveThemedResourceId(@AttrRes resId: Int): Int {
    return TypedValue().apply {
        theme.resolveAttribute(resId, this, true)
    }.resourceId
}

/**
 * Wrap a row icon in the light-purple chip used on the home page.
 * The icon keeps its own tint (e.g. red for delete), only the
 * background plate and inset are added.
 */
fun Context.orionIconChip(icon: Drawable?): Drawable? {
    if (icon == null) return null
    val chip = getDrawableCompat(resolveThemedResourceId(R.attr.orionIconChipBackground))
        ?: return icon
    val inset = (5 * resources.displayMetrics.density).toInt()
    return android.graphics.drawable.LayerDrawable(arrayOf(chip, icon)).apply {
        setLayerInset(1, inset, inset, inset, inset)
    }
}
