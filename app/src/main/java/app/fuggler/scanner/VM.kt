package app.fuggler.scanner

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class Msg(val res: Int, val arg: String? = null)

class AppVM(app: Application) : AndroidViewModel(app) {
    val repo = Repo(app, AppDb.get(app))
    private val prefs = app.getSharedPreferences("prefs", 0)

    val theme = MutableStateFlow(prefs.getInt("theme", 0))
    val syncUrl = MutableStateFlow(prefs.getString("syncUrl", "") ?: "")
    val busy = MutableStateFlow(false)
    val msg = MutableStateFlow<Msg?>(null)

    val series = repo.dao.series().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val toys = repo.dao.toys().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val scans = repo.dao.scans().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val packCount = repo.dao.packCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun setTheme(v: Int) { theme.value = v; prefs.edit().putInt("theme", v).apply() }
    fun setSyncUrl(v: String) { syncUrl.value = v; prefs.edit().putString("syncUrl", v).apply() }

    fun processUri(uri: Uri, done: (Long) -> Unit) = viewModelScope.launch {
        busy.value = true
        try {
            val f = if (uri.scheme == "file") File(uri.path!!) else repo.importUri(uri)
            val ex = Extractor.run(f)
            done(repo.createScan(f.path, ex.codes, ex.rawText))
        } catch (e: Exception) {
            msg.value = Msg(R.string.scan_fail, e.message ?: "")
        } finally { busy.value = false }
    }

    fun manual(text: String, done: (Long) -> Unit) = viewModelScope.launch {
        val codes = Extractor.parseManual(text)
        if (codes.isEmpty()) { msg.value = Msg(R.string.err_no_codes); return@launch }
        done(repo.createScan(null, codes, ""))
    }

    suspend fun loadResult(id: Long): Pair<ScanEntity, Analysis>? {
        val s = repo.dao.scan(id) ?: return null
        return s to repo.analyzeCodes(decodeCodes(s.codes))
    }

    fun toggleFavorite(s: ScanEntity) = viewModelScope.launch { repo.dao.updateScan(s.copy(favorite = !s.favorite)) }
    fun deleteScan(s: ScanEntity) = viewModelScope.launch { repo.dao.deleteScan(s.id) }
    fun toggleOwned(t: ToyEntity) = viewModelScope.launch { repo.dao.updateToy(t.copy(owned = !t.owned)) }

    fun addToy(name: String, seriesName: String) = viewModelScope.launch {
        if (name.isBlank()) return@launch
        val sid = seriesName.takeIf { it.isNotBlank() }?.let { repo.ensureSeries(it) }
        repo.ensureToy(name, sid, null)
    }

    fun learn(
        codes: List<Code>, toyId: Long?, newName: String, seriesId: Long?, newSeries: String,
        toyPhoto: String?, packPhoto: String?, onOk: () -> Unit
    ) = viewModelScope.launch {
        if (toyId == null && newName.isBlank()) { msg.value = Msg(R.string.err_no_toy); return@launch }
        val id = toyId ?: run {
            val sid = if (newSeries.isNotBlank()) repo.ensureSeries(newSeries) else seriesId
            repo.ensureToy(newName, sid, toyPhoto)
        }
        if (toyId != null && toyPhoto != null) {
            repo.dao.toysOnce().firstOrNull { it.id == toyId && it.photo == null }?.let { repo.dao.updateToy(it.copy(photo = toyPhoto)) }
        }
        when (repo.addPack(id, codes, packPhoto)) {
            AddResult.ADDED -> { msg.value = Msg(R.string.saved); onOk() }
            AddResult.DUPLICATE -> msg.value = Msg(R.string.duplicate)
            AddResult.NO_CODES -> msg.value = Msg(R.string.err_no_codes)
            AddResult.BAD_EAN -> msg.value = Msg(R.string.err_bad_ean)
        }
    }

    fun sync() = viewModelScope.launch {
        val url = syncUrl.value.trim()
        if (url.isEmpty()) { msg.value = Msg(R.string.sync_empty_url); return@launch }
        busy.value = true
        try { msg.value = Msg(R.string.sync_done, repo.sync(url).toString()) }
        catch (e: Exception) { msg.value = Msg(R.string.sync_fail, e.message ?: e.javaClass.simpleName) }
        finally { busy.value = false }
    }
}
