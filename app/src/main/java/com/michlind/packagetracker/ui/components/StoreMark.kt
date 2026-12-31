package com.michlind.packagetracker.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.michlind.packagetracker.R
import com.michlind.packagetracker.domain.model.PackageMark
import com.michlind.packagetracker.domain.model.Store

@get:DrawableRes
private val Store.icon: Int
    get() = when (this) {
        Store.ALIEXPRESS -> R.drawable.ic_store_aliexpress
        Store.AMAZON -> R.drawable.ic_store_amazon
        Store.KSP -> R.drawable.ic_store_ksp
        Store.SUPER_PHARM -> R.drawable.ic_store_super_pharm
        Store.TEMU -> R.drawable.ic_store_temu
        Store.SHEIN -> R.drawable.ic_store_shein
        Store.TERMINAL_X -> R.drawable.ic_store_terminal_x
        Store.ACE -> R.drawable.ic_store_ace
        Store.MACHSANEI_HASHMAL -> R.drawable.ic_store_machsanei_hashmal
        Store.EBAY -> R.drawable.ic_store_ebay
        Store.IHERB -> R.drawable.ic_store_iherb
        Store.NEXT -> R.drawable.ic_store_next
        Store.IVORY -> R.drawable.ic_store_ivory
        Store.BUG -> R.drawable.ic_store_bug
        Store.ZARA -> R.drawable.ic_store_zara
        Store.ASOS -> R.drawable.ic_store_asos
        Store.FOX -> R.drawable.ic_store_fox
        Store.DECATHLON -> R.drawable.ic_store_decathlon
        Store.IKEA -> R.drawable.ic_store_ikea
        Store.SHUFERSAL -> R.drawable.ic_store_shufersal
        Store.BEZEQ -> R.drawable.ic_store_bezeq
    }

/**
 * Whether packages show their [PackageMark] at all, on the image or as a
 * [StoreLine]. Off while no
 * assistant is connected: then everything comes from AliExpress and the same
 * icon on every card says nothing. MainActivity provides the real value.
 */
val LocalShowPackageMarks = staticCompositionLocalOf { true }

/** The badge of [mark]: the shop's round icon, or the robot of [AssistantMark]. */
@Composable
fun PackageMarkBadge(mark: PackageMark, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    when (mark) {
        PackageMark.Assistant -> AssistantMark(modifier = modifier, size = size)
        is PackageMark.Shop -> StoreMark(store = mark.store, modifier = modifier, size = size)
    }
}

/**
 * The line under a card's title: the shop ([StoreLine]) while an assistant is
 * connected, else [status], the latest tracking message.
 */
@Composable
fun StoreOrStatusLine(mark: PackageMark?, status: String?) {
    if (LocalShowPackageMarks.current) {
        StoreLine(mark)
    } else if (status != null) {
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp
        )
    }
}

/**
 * The shop's icon and full name, on the line under a card's title. Shows
 * nothing when [mark] is not a shop, or while [LocalShowPackageMarks] is off.
 */
@Composable
fun StoreLine(mark: PackageMark?, modifier: Modifier = Modifier) {
    val store = (mark as? PackageMark.Shop)?.store ?: return
    if (!LocalShowPackageMarks.current) return
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        StoreIcon(store, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = store.displayName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The shop's round icon, for use right next to its name. */
@Composable
fun StoreIcon(store: Store, size: Dp) {
    Image(
        painter = painterResource(store.icon),
        contentDescription = null,
        modifier = Modifier.size(size).clip(CircleShape)
    )
}

/** The shop's round icon, ringed in the surface colour like [AssistantMark]. */
@Composable
private fun StoreMark(store: Store, modifier: Modifier, size: Dp) {
    Box(
        modifier = modifier
            .size(size)
            .background(MaterialTheme.colorScheme.surface, CircleShape)
            .padding(1.5.dp)
    ) {
        Image(
            painter = painterResource(store.icon),
            contentDescription = stringResource(R.string.store_mark_description, store.displayName),
            modifier = Modifier.fillMaxSize().clip(CircleShape)
        )
    }
}
