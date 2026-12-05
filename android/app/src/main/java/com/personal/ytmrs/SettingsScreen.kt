package com.personal.ytmrs

import android.content.Intent
import android.media.audiofx.AudioEffect
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
private fun Choice(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = { Switch(checked = on, onCheckedChange = change) },
        modifier = Modifier.clickable { change(!on) },
    )
}

/** The phone's own equalizer, working on this app's sound. */
@Composable
private fun Equalizer() {
    val context = LocalContext.current
    val open = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    ListItem(
        headlineContent = { Text("Ecualizador") },
        supportingContent = { Text("Abre el del teléfono. Reproduce algo primero.") },
        modifier = Modifier.clickable {
            val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, PlaybackService.audioSession)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            runCatching { open.launch(intent) }.onFailure {
                Toast.makeText(context.applicationContext, "Este teléfono no trae ecualizador", Toast.LENGTH_LONG).show()
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text("Ajustes", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Choice("Pausar para llamadas y otras apps", "Si lo apagas, la música sigue sonando encima.", Settings.pauseForOthers) { Settings.choosePause(it) }
        Choice("Ahorro de datos", "Audio de menor calidad al reproducir. Vale para las canciones que aún no han sonado. Las descargas siguen en calidad alta.", Settings.dataSaver) { Settings.chooseDataSaver(it) }
        Choice("Descargar solo con Wi-Fi", "No descarga con datos móviles.", Settings.wifiOnly) { Settings.chooseWifiOnly(it) }
        Choice(
            "Enviar lo escuchado a mi historial de YouTube",
            "Así tus recomendaciones aprenden de lo que oyes aquí. Usa una vía no oficial y queda registrado en tu cuenta.",
            Settings.reportHistory,
        ) { Settings.chooseReportHistory(it) }
        Choice(
            "Descargar mis “Me gusta”",
            "Guarda las 200 más recientes, solo con Wi-Fi. Se revisa al abrir la app.",
            Settings.autoLiked,
        ) { on ->
            Settings.chooseAutoLiked(on)
            if (on && Account.signedIn()) {
                scope.launch {
                    try {
                        Downloads.syncLiked(withContext(Dispatchers.IO) { Core.account("LM") })
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The next start of the app tries again.
                    }
                }
            }
        }
        Choice("Igualar el volumen", "Baja las canciones que suenan más fuerte. Vale para las que se cargan desde ahora.", Settings.normalize) { Settings.chooseNormalize(it) }
        Text("Fundido entre canciones", Modifier.padding(start = 16.dp, top = 16.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 3, 6, 9).forEach { seconds ->
                FilterChip(selected = Settings.crossfade == seconds, onClick = { Settings.chooseCrossfade(seconds) }, label = { Text(if (seconds == 0) "No" else "$seconds s") })
            }
        }
        Text("Velocidad de reproducción", Modifier.padding(start = 16.dp, top = 16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { value ->
                FilterChip(selected = Settings.speed == value, onClick = { Settings.chooseSpeed(value) }, label = { Text("${value}x") })
            }
        }
        Equalizer()
        Text("Tamaño de la caché de audio", Modifier.padding(start = 16.dp, top = 16.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(100 to "100 MB", 300 to "300 MB", 1000 to "1 GB").forEach { (mb, label) ->
                FilterChip(selected = Settings.cacheMb == mb, onClick = { Settings.chooseCache(mb) }, label = { Text(label) })
            }
        }
        Text(
            "El tamaño nuevo se aplica al cerrar la app por completo y volver a abrirla.",
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
