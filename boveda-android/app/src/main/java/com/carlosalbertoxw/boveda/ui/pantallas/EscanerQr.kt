package com.carlosalbertoxw.boveda.ui.pantallas

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.Trazo
import com.carlosalbertoxw.boveda.sincronizacion.CodigoQr
import com.carlosalbertoxw.boveda.ui.tema.imagen
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * La camara, para leer el codigo que ensena la app principal.
 *
 * El permiso se pide aqui, al abrir el escaner, y no al arrancar la app: es cuando
 * se entiende para que es. La imagen se mira en memoria y se tira; no se guarda.
 *
 * [alLeer] se llama con cada codigo que se vea, tambien repetido.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EscanerQr(alLeer: (String) -> Unit, alSalirAlSistema: () -> Unit, alVolver: () -> Unit) {
    val contexto = LocalContext.current
    var permitida by remember { mutableStateOf(contexto.puedeUsarLaCamara()) }
    var negada by remember { mutableStateOf(false) }
    val pide = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permitida = it
        negada = !it
    }
    LaunchedEffect(Unit) { if (!permitida) pide.launch(Manifest.permission.CAMERA) }
    // Al volver de los ajustes del sistema, donde quiza ya lo concedio.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permitida = contexto.puedeUsarLaCamara() }
    BackHandler(onBack = alVolver)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.escaner_titulo)) },
                navigationIcon = {
                    IconButton(onClick = alVolver) {
                        Icon(
                            Trazo.VOLVER.imagen,
                            contentDescription = stringResource(R.string.volver)
                        )
                    }
                }
            )
        }
    ) { relleno ->
        Box(Modifier.fillMaxSize().padding(relleno), contentAlignment = Alignment.Center) {
            when {
                permitida -> CamaraEncendida(alLeer)
                negada -> SinPermiso {
                    alSalirAlSistema()
                    contexto.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", contexto.packageName, null)
                        )
                    )
                }
            }
        }
    }
}

private fun Context.puedeUsarLaCamara(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun SinPermiso(alAbrirPermisos: () -> Unit) {
    Column(
        Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.escaner_sin_permiso), textAlign = TextAlign.Center)
        Button(onClick = alAbrirPermisos) { Text(stringResource(R.string.escaner_abrir_permisos)) }
    }
}

@Composable
private fun CamaraEncendida(alLeer: (String) -> Unit) {
    val contexto = LocalContext.current
    val dueno = LocalLifecycleOwner.current
    val vigente by rememberUpdatedState(alLeer)
    val alcance = rememberCoroutineScope()
    val vista = remember { PreviewView(contexto) }
    val hilo = remember { Executors.newSingleThreadExecutor() }
    var fallo by remember { mutableStateOf(false) }

    LaunchedEffect(dueno) {
        val analisis = analizador()
        analisis.setAnalyzer(hilo) { cuadro ->
            cuadro.use { it.codigo() }?.let { codigo -> alcance.launch { vigente(codigo) } }
        }
        val imagen = Preview.Builder().build().apply { surfaceProvider = vista.surfaceProvider }
        fallo = runCatching {
            val proveedor = ProcessCameraProvider.awaitInstance(contexto)
            // La trasera; en una tableta que no tenga, la que haya.
            val camara = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                .first { proveedor.hasCamera(it) }
            proveedor.unbindAll()
            proveedor.bindToLifecycle(dueno, camara, imagen, analisis)
        }.isFailure
    }
    DisposableEffect(Unit) {
        onDispose {
            // La actividad sigue viva detras: sin apagarla aqui, la camara se
            // quedaria encendida despues de cerrar el escaner.
            val proveedor = ProcessCameraProvider.getInstance(contexto)
            proveedor.addListener(
                { runCatching { proveedor.get().unbindAll() } },
                ContextCompat.getMainExecutor(contexto)
            )
            hilo.shutdown()
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView({ vista }, Modifier.fillMaxSize())
        if (fallo) Text(stringResource(R.string.escaner_fallo))
    }
}

private fun analizador(): ImageAnalysis = ImageAnalysis.Builder()
    // Alcanza para un QR en una pantalla; mas resolucion solo hace mas lenta cada lectura.
    .setResolutionSelector(
        ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(
                Size(1280, 720),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
            )
        ).build()
    )
    // Si se atrasa, se salta cuadros: interesa lo que se ve ahora.
    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
    .build()

/** El primer plano de YUV es la imagen en grises, que es todo lo que hace falta. */
private fun ImageProxy.codigo(): String? {
    val plano = planes.firstOrNull() ?: return null
    val grises = ByteArray(plano.buffer.remaining()).also(plano.buffer::get)
    return CodigoQr.lee(grises, plano.rowStride, width, height)
}
