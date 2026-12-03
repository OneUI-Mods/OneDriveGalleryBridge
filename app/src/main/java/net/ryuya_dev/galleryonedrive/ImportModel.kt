package net.ryuya_dev.galleryonedrive

import android.app.Application
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import java.io.IOException
import java.util.concurrent.Executors

internal data class Text(@param:StringRes val id: Int, val args: List<Any> = emptyList())
internal data class ImportState(val busy: Boolean = false, val message: Text? = null)

class ImportModel(app: Application) : AndroidViewModel(app) {
    private val source = OneDriveDocuments(app)
    private val worker = Executors.newSingleThreadExecutor()
    internal val state = MutableLiveData(ImportState())

    internal fun importFiles(files: List<Uri>, oneDriveOnly: Boolean) {
        if (files.isEmpty() || state.value?.busy == true) return
        state.value = ImportState(true, Text(R.string.busy))
        worker.execute {
            val message = try {
                copy(source.files(files, oneDriveOnly))
            } catch (_: DifferentProvider) {
                Text(R.string.wrong_provider)
            } catch (_: SelectionTooLarge) {
                Text(R.string.scan_limit)
            } catch (_: SecurityException) {
                Text(R.string.needs_access)
            } catch (_: Exception) {
                Text(R.string.unavailable)
            }
            state.postValue(ImportState(message = message))
        }
    }

    private fun copy(items: List<MediaSource>): Text {
        var imported = 0
        var already = 0
        var failed = 0
        MediaImporter(getApplication()).use { store ->
            for ((index, item) in items.withIndex()) {
                if (Thread.currentThread().isInterrupted) throw IOException("Import cancelled")
                val added = try {
                    store.add(item)
                } catch (_: Exception) {
                    null
                }
                when (added) {
                    true -> imported++
                    false -> already++
                    null -> failed++
                }
                if (index % 5 == 0 || index == items.lastIndex) {
                    state.postValue(ImportState(true, Text(R.string.progress, listOf(index + 1, items.size))))
                }
            }
        }
        return Text(R.string.results, listOf(imported, already, failed))
    }

    override fun onCleared() {
        worker.shutdownNow()
    }
}
