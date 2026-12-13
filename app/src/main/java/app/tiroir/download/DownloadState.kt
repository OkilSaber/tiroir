package app.tiroir.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** État d'une tâche (un partage). */
enum class TaskStatus { QUEUED, RUNNING, PAUSED }

/** Progression d'une tâche (en cours, en pause ou en file), exposée à l'UI. */
data class ActiveDownload(
    /** Identifiant de la tâche (un tweet partagé), pour agir sur celle-ci précisément. */
    val taskId: String = "",
    val title: String,
    val doneBytes: Long = 0,
    /** -1 si inconnu. */
    val totalBytes: Long = -1,
    val speedBytesPerSec: Long = 0,
    /** Index (1-based) du média courant / nombre de médias du tweet. */
    val itemIndex: Int = 1,
    val itemCount: Int = 1,
    val status: TaskStatus = TaskStatus.RUNNING,
    /** Raison de l'interruption (erreur réseau…) si la tâche a été mise en pause automatiquement. */
    val error: String? = null,
) {
    val fraction: Float? get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
}

data class DownloadUiState(
    /** Toutes les tâches connues (en cours, en pause, en file), dans l'ordre d'arrivée. */
    val actives: List<ActiveDownload> = emptyList(),
    val queued: Int = 0,
    /** Dernier message d'erreur (effacé à la prochaine tâche). */
    val lastError: String? = null,
) {
    /** Compatibilité : le premier téléchargement en cours. */
    val active: ActiveDownload? get() = actives.firstOrNull { it.status == TaskStatus.RUNNING }
}

object DownloadState {
    private val _state = MutableStateFlow(DownloadUiState())
    val state: StateFlow<DownloadUiState> = _state.asStateFlow()

    /** Remplace la liste des tâches (source : [JobStore]). */
    internal fun setTasks(list: List<ActiveDownload>) = _state.update { st ->
        st.copy(actives = list, queued = list.count { it.status == TaskStatus.QUEUED })
    }

    internal fun setError(msg: String?) = _state.update { it.copy(lastError = msg) }

    private inline fun MutableStateFlow<DownloadUiState>.update(f: (DownloadUiState) -> DownloadUiState) {
        while (true) {
            val cur = value
            if (compareAndSet(cur, f(cur))) return
        }
    }
}
