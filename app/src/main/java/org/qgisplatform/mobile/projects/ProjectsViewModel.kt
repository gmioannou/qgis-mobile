package org.qgisplatform.mobile.projects

import android.graphics.Bitmap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.qgisplatform.mobile.connection.PlatformOrigin

data class ProjectsState(
    val platform: String = "",
    val publicAccess: Boolean = false,
    val branding: PlatformBranding = PlatformBranding(""),
    val projects: List<Project> = emptyList(),
    val loading: Boolean = true,
    val error: ProjectsError? = null,
    val query: String = "",
    val thumbnails: Map<String, Bitmap> = emptyMap(),
    val thumbnailRevision: Int = 0,
) {
    val visibleProjects: List<Project> get() = projects.filter {
        it.name.contains(query.trim(), ignoreCase = true) || it.description.contains(query.trim(), ignoreCase = true)
    }
}

class ProjectsViewModel(private val catalog: ProjectCatalog = ProjectsRepository()) : ViewModel() {
    private val mutableState = MutableStateFlow(ProjectsState())
    val state = mutableState.asStateFlow()
    private var request: Job? = null
    private var generation = 0
    private val thumbnailJobs = mutableMapOf<String, Job>()
    private val attempted = mutableSetOf<String>()
    private val thumbnailSlots = Semaphore(2)

    fun search(query: String) { mutableState.value = state.value.copy(query = query) }

    fun load(platform: String, token: suspend () -> String?, onUnauthorized: () -> Unit, publicAccess: Boolean = false) {
        request?.cancel()
        clearThumbnailJobs()
        val current = ++generation
        val previous = state.value
        mutableState.value = if (previous.platform == platform && previous.publicAccess == publicAccess) previous.copy(loading = true, error = null, thumbnails = emptyMap(), thumbnailRevision = previous.thumbnailRevision + 1)
        else ProjectsState(platform = platform, publicAccess = publicAccess, branding = PlatformBranding(PlatformOrigin.parse(platform).url.host))
        request = viewModelScope.launch {
            supervisorScope {
                launch {
                    try {
                        val branding = catalog.branding(platform)
                        if (current == generation) mutableState.value = state.value.copy(branding = branding)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Branding is optional; the hostname remains visible. */ }
                }
                try {
                    val projects = catalog.projects(platform, token())
                    if (current == generation) mutableState.value = state.value.copy(projects = projects, loading = false)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if (current == generation) {
                        val rejected = failure is AuthFailure && failure.reason == AuthError.SESSION_EXPIRED
                        mutableState.value = state.value.copy(loading = false,
                            projects = if (rejected) emptyList() else state.value.projects,
                            error = if (rejected) ProjectsError.SIGN_IN_REQUIRED
                                else (failure as? ProjectsFailure)?.reason ?: ProjectsError.NETWORK)
                        if (rejected) {
                            generation++
                            clearThumbnailJobs()
                            mutableState.value = state.value.copy(thumbnails = emptyMap())
                            onUnauthorized()
                        }
                    }
                }
            }
        }
    }

    fun loadThumbnail(project: Project, token: suspend () -> String?, onUnauthorized: () -> Unit) {
        if (!project.available || project !in state.value.projects || !attempted.add(project.projectName)) return
        val current = generation
        val platform = state.value.platform
        thumbnailJobs[project.projectName] = viewModelScope.launch {
            try {
                val bitmap = thumbnailSlots.withPermit { catalog.thumbnail(platform, project.projectName, token) } ?: return@launch
                if (current == generation) {
                    val images = LinkedHashMap(state.value.thumbnails)
                    images[project.projectName] = bitmap
                    while (images.size > 24) {
                        val evicted = images.keys.first()
                        images.remove(evicted)
                        attempted.remove(evicted)
                    }
                    mutableState.value = state.value.copy(thumbnails = images)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (current == generation && e is AuthFailure && e.reason == AuthError.SESSION_EXPIRED) {
                    generation++
                    clearThumbnailJobs()
                    mutableState.value = state.value.copy(projects = emptyList(), thumbnails = emptyMap(), error = ProjectsError.SIGN_IN_REQUIRED)
                    onUnauthorized()
                }
            }
        }
    }

    private fun clearThumbnailJobs() {
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
        attempted.clear()
    }

    /** Called when leaving the signed-in route, including account changes on the same platform. */
    fun clear() {
        generation++
        request?.cancel()
        clearThumbnailJobs()
        mutableState.value = ProjectsState()
    }
}
