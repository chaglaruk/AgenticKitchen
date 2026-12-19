package com.agentickitchen.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.agentickitchen.android.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** No file, saved state, or network operation before the user approves the preview. */
@Composable
internal fun ReceiptPhotoPicker(onSend: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val colors = LocalAppColors.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var camera by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        camera = it
        failed = !it
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            photo = withContext(Dispatchers.IO) { runCatching { readReceipt(context, uri) }.getOrNull() }
            failed = photo == null
            busy = false
        }
    }
    val preview = photo
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when {
            busy -> CircularProgressIndicator(color = colors.primary)
            camera -> ReceiptCamera { image ->
                photo = image
                camera = false
                failed = image == null
            }
            preview != null -> {
                Image(
                    preview.asImageBitmap(),
                    contentDescription = if (L.isTr) "Fiş önizlemesi" else "Receipt preview",
                    modifier = Modifier.fillMaxWidth().height(210.dp)
                )
                Text(
                    if (L.isTr) "Fotoğraf analiz için seçili yapay zekâ sağlayıcısına gönderilecek. Kişisel bilgilerin görünmediğinden emin ol. Ürünleri onaylamadan stok değişmez."
                    else "The photo will be sent to your selected AI provider for analysis. Check that no personal details are visible. Stock changes only after you approve the items.",
                    color = colors.onSurfaceSub
                )
                Button(
                    onClick = { onSend(preview) },
                    colors = ButtonDefaults.buttonColors(backgroundColor = colors.primary, contentColor = colors.onPrimary)
                ) { Text(if (L.isTr) "Gönder ve fişi incele" else "Send and review receipt") }
                TextButton(onClick = { photo = null }) {
                    Text(if (L.isTr) "Başka fotoğraf seç" else "Choose another photo", color = colors.primary)
                }
            }
            else -> {
                Text(if (L.isTr) "Market fişi" else "Grocery receipt", style = MaterialTheme.typography.h5, color = colors.onSurface)
                Text(
                    if (L.isTr) "Ürün adları ve miktarlar net görünsün. Kart ve üyelik bilgilerini kapat."
                    else "Keep names and amounts in focus. Cover card and loyalty details.",
                    color = colors.onSurfaceSub
                )
                if (failed) Text(
                    if (L.isTr) "Fotoğraf alınamadı. İzinleri kontrol et veya başka bir görsel seç."
                    else "Could not load a photo. Check permissions or choose another image.",
                    color = colors.onSurface
                )
                Button(
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            camera = true
                        } else permission.launch(Manifest.permission.CAMERA)
                    },
                    colors = ButtonDefaults.buttonColors(backgroundColor = colors.primary, contentColor = colors.onPrimary)
                ) { Text(if (L.isTr) "Fişi çek" else "Photograph receipt") }
                TextButton(onClick = { gallery.launch("image/*") }) {
                    Text(if (L.isTr) "Galeriden seç" else "Choose from gallery", color = colors.primary)
                }
            }
        }
    }
}

@Composable
private fun ReceiptCamera(onResult: (Bitmap?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val controller = remember(context) { LifecycleCameraController(context) }
    var capturing by remember { mutableStateOf(false) }
    DisposableEffect(owner, controller) {
        val executor = ContextCompat.getMainExecutor(context)
        val ready = controller.initializationFuture
        var active = true
        ready.addListener({
            if (active) runCatching {
                ready.get()
                controller.setEnabledUseCases(CameraController.IMAGE_CAPTURE)
                controller.bindToLifecycle(owner)
            }.onFailure { onResult(null) }
        }, executor)
        onDispose {
            active = false
            controller.unbind()
        }
    }
    AndroidView(
        factory = { PreviewView(it).also { view ->
            view.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            view.controller = controller
        } },
        modifier = Modifier.fillMaxWidth().height(300.dp)
    )
    Button(enabled = !capturing, onClick = {
        capturing = true
        runCatching {
            controller.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        val bitmap = try {
                            withContext(Dispatchers.Default) { runCatching { image.receiptBitmap() }.getOrNull() }
                        } finally {
                            image.close()
                        }
                        onResult(bitmap)
                    }
                }

                override fun onError(exception: ImageCaptureException) = onResult(null)
            })
        }.onFailure { onResult(null) }
    }) { Text(if (L.isTr) "Fotoğraf çek" else "Take photo") }
}

private const val MAX_SIDE = 1800

private fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > MAX_SIDE) sample *= 2
    return sample
}

private fun ImageProxy.receiptBitmap(): Bitmap {
    val buffer = planes.first().buffer
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(width, height) }
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    val rotation = imageInfo.rotationDegrees
    if (rotation == 0) return bitmap
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun readReceipt(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = MAX_SIDE.toDouble() / maxOf(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1)
            )
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    options.inSampleSize = sampleSize(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
}
