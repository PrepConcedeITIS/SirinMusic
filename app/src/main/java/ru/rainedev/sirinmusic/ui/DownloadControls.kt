package ru.rainedev.sirinmusic.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.downloads.BatchProgress
import ru.rainedev.sirinmusic.downloads.DownloadState
import ru.rainedev.sirinmusic.downloads.TrackProgress
import ru.rainedev.sirinmusic.strings

/**
 * Пункт меню трека «скачать»: состояние меняется вместе с очередью загрузок
 * (в очереди / качается — отмена, скачан — гаснет, ошибка — повтор).
 */
@Composable
fun TrackDownloadMenuItem(
    downloadState: DownloadState?,
    ready: Boolean,
    onDownload: () -> Unit,
    onCancelDownload: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    when (downloadState) {
        DownloadState.DONE -> DropdownMenuItem(text = { Text(strings(R.string.downloads_done)) },
            leadingIcon = { Icon(Icons.Rounded.DownloadDone, null) }, enabled = false, onClick = {})
        DownloadState.QUEUED, DownloadState.DOWNLOADING -> DropdownMenuItem(
            text = { Text(strings(R.string.downloads_cancel)) },
            leadingIcon = { Icon(Icons.Rounded.Close, null) },
            onClick = { onDismiss(); onCancelDownload?.invoke() })
        else -> DropdownMenuItem(
            text = { Text(strings(if (downloadState == DownloadState.FAILED) R.string.downloads_retry else R.string.downloads_track)) },
            leadingIcon = { Icon(Icons.Rounded.Download, null) }, enabled = ready,
            onClick = { onDismiss(); onDownload() })
    }
}

/**
 * Кнопка пакетной загрузки (альбом, плейлист, избранное): пока идёт
 * загрузка показывает прогресс и отмену, после ошибки — повтор, после
 * успеха — «скачано», иначе — запуск.
 */
@Composable
fun DownloadBatchButton(
    batch: BatchProgress?,
    active: TrackProgress?,
    idleLabel: String,
    enabled: Boolean = true,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    when {
        batch != null && batch.active -> {
            val percent = active?.takeIf { batch.downloading && it.totalBytes > 0 }
                ?.let { ((it.bytesCached * 100) / it.totalBytes).toInt().coerceIn(0, 100) }
            OutlinedButton(onClick = onCancel) {
                Icon(Icons.Rounded.Close, null)
                Text(buildString {
                    append(strings(R.string.downloads_progress, batch.done, batch.total))
                    if (percent != null) append(" · $percent%")
                })
            }
        }
        batch != null && batch.failed > 0 -> OutlinedButton(onClick = onStart) {
            Icon(Icons.Rounded.Download, null); Text(strings(R.string.downloads_retry))
        }
        batch != null && batch.total > 0 && batch.done >= batch.total -> OutlinedButton(onClick = {}, enabled = false) {
            Icon(Icons.Rounded.DownloadDone, null); Text(strings(R.string.downloads_done))
        }
        else -> OutlinedButton(onClick = onStart, enabled = enabled) {
            Icon(Icons.Rounded.Download, null); Text(idleLabel)
        }
    }
}
