package com.amitbharat.phonedialer.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val avatarBrushes = listOf(
    Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF1D4ED8))),
    Brush.linearGradient(listOf(Color(0xFF10B981), Color(0xFF047857))),
    Brush.linearGradient(listOf(Color(0xFFF59E0B), Color(0xFFB45309))),
    Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF6D28D9))),
    Brush.linearGradient(listOf(Color(0xFFEC4899), Color(0xFFBE185D))),
    Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF0E7490)))
)

private val avatarBitmapCache = object : android.util.LruCache<String, ImageBitmap>(150) {}

private fun decodeSampledAvatar(context: android.content.Context, uri: Uri, targetPx: Int = 128): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    var sampleSize = 1
    if (bounds.outHeight > targetPx || bounds.outWidth > targetPx) {
        val halfH = bounds.outHeight / 2
        val halfW = bounds.outWidth / 2
        while ((halfH / sampleSize) >= targetPx && (halfW / sampleSize) >= targetPx) {
            sampleSize *= 2
        }
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, decodeOpts)?.asImageBitmap()
    }
}

@Composable
fun ContactAvatar(
    name: String,
    photoUri: String? = null,
    size: Dp = 48.dp,
    fontSize: TextUnit = 18.sp,
    shape: androidx.compose.ui.graphics.Shape = CircleShape,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cachedBitmap = if (!photoUri.isNullOrBlank()) avatarBitmapCache.get(photoUri) else null
    var imageBitmap by remember(photoUri) { mutableStateOf(cachedBitmap) }

    LaunchedEffect(photoUri) {
        if (!photoUri.isNullOrBlank() && imageBitmap == null) {
            val decoded = withContext(Dispatchers.IO) {
                try {
                    decodeSampledAvatar(context, Uri.parse(photoUri))
                } catch (e: Exception) {
                    null
                }
            }
            if (decoded != null) {
                avatarBitmapCache.put(photoUri, decoded)
            }
            imageBitmap = decoded
        } else if (photoUri.isNullOrBlank()) {
            imageBitmap = null
        }
    }

    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap!!,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(shape)
        )
    } else {
        val hash = kotlin.math.abs(name.hashCode())
        val gradientBrush = avatarBrushes[hash % avatarBrushes.size]
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(gradientBrush),
            contentAlignment = Alignment.Center
        ) {
            val initial = remember(name) { if (name.isNotBlank()) name.trim().take(1).uppercase() else "?" }
            Text(
                text = initial,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
    }
}
