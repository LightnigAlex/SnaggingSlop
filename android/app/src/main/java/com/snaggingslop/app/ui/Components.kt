package com.snaggingslop.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import com.snaggingslop.app.data.PhotoEntity
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.ui.theme.color
import java.io.File

/** One snackbar host for the whole app, so messages survive navigation. */
val LocalSnackbar = compositionLocalOf { SnackbarHostState() }

/** The base URL photos are served from; set from the server config at the root. */
val LocalServerUrl = compositionLocalOf { "" }

@Composable
fun StatusPill(status: Status, modifier: Modifier = Modifier) {
    Text(
        status.label.uppercase(),
        color = Color.White,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(status.color())
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

@Composable
fun PriorityDot(priority: Priority, size: Dp = 9.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(priority.color()))
}

@Composable
fun CountBadge(count: Int, color: Color) {
    Text(
        count.toString(),
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Where to load a photo from: the local file while it's waiting to upload, else the NAS. */
fun PhotoEntity.model(server: String, size: PhotoSize): Any? = when {
    localPath != null && File(localPath).exists() -> File(localPath)
    else -> when (size) {
        PhotoSize.THUMB -> thumbUrl
        PhotoSize.MEDIUM -> mediumUrl ?: url
        PhotoSize.FULL -> url
    }?.let { server + it }
}

enum class PhotoSize { THUMB, MEDIUM, FULL }

@Composable
fun Photo(
    photo: PhotoEntity?,
    size: PhotoSize,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val server = LocalServerUrl.current
    val placeholder = @Composable {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Icon(SnagIcons.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
        }
    }
    if (photo == null) {
        Box(modifier) { placeholder() }
        return
    }
    SubcomposeAsyncImage(
        model = photo.model(server, size),
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier,
        loading = { placeholder() },
        error = { placeholder() },
    )
}
