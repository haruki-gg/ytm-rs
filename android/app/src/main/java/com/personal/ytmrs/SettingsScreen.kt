package com.personal.ytmrs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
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
