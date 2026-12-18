package com.tenshieditor.app.data

import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.VideoCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

interface ProjectRepository {
    suspend fun listProjects(): List<ProjectState>
    suspend fun getProject(id: String): ProjectState?
    suspend fun createProject(
        name: String,
        aspectRatio: AspectRatio,
        fps: Fps,
        codec: VideoCodec,
    ): ProjectState
    suspend fun saveProject(project: ProjectState): ProjectState
    suspend fun renameProject(id: String, newName: String): ProjectState?
    suspend fun duplicateProject(id: String): ProjectState?
    suspend fun deleteProject(id: String)
}

class FileProjectRepository(
    private val projectsDir: File,
    private val coreBridge: CoreBridge,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ProjectRepository {

    private val writeMutex = Mutex()

    init {
        projectsDir.mkdirs()
    }

    override suspend fun listProjects(): List<ProjectState> = withContext(ioDispatcher) {
        writeMutex.withLock { listProjectsLocked() }
    }

    override suspend fun getProject(id: String): ProjectState? = withContext(ioDispatcher) {
        writeMutex.withLock { getProjectLocked(id) }
    }

    override suspend fun createProject(
        name: String,
        aspectRatio: AspectRatio,
        fps: Fps,
        codec: VideoCodec,
    ): ProjectState = withContext(ioDispatcher) {
        writeMutex.withLock {
            val existingCount = listProjectsLocked().size
            val resolvedName = name.trim().ifEmpty { "Projeto ${existingCount + 1}" }
            val project = ProjectState(
                schemaVersion = 3u,
                id = UUID.randomUUID().toString(),
                name = resolvedName,
                aspectRatio = aspectRatio,
                fps = fps,
                codec = codec,
                audioUri = null,
                audioIsAacCompatible = false,
                audioVolume = 1.0f,
                audioMuted = false,
                audioDurationUs = 0L,
                audioSegments = emptyList(),
                updatedAtEpochMs = clockMs(),
                boxes = emptyList(),
                slots = emptyList(),
                importedClips = emptyList(),
                beatMarkerFrames = emptyList(),
                waveformPeaks = emptyList(),
                detectedBpm = 0f,
                beatSensitivity = 0.50f,
                cachedOnsets = emptyList(),
            )
            writeProjectAtomicLocked(project)
            project
        }
    }

    override suspend fun saveProject(project: ProjectState): ProjectState = withContext(ioDispatcher) {
        writeMutex.withLock {
            val updated = project.copy(updatedAtEpochMs = clockMs())
            writeProjectAtomicLocked(updated)
            updated
        }
    }

    override suspend fun renameProject(id: String, newName: String): ProjectState? = withContext(ioDispatcher) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext null
        writeMutex.withLock {
            val current = getProjectLocked(id) ?: return@withLock null
            val renamed = current.copy(name = trimmed, updatedAtEpochMs = clockMs())
            writeProjectAtomicLocked(renamed)
            renamed
        }
    }

    override suspend fun duplicateProject(id: String): ProjectState? = withContext(ioDispatcher) {
        writeMutex.withLock {
            val current = getProjectLocked(id) ?: return@withLock null
            val duplicated = current.copy(
                id = UUID.randomUUID().toString(),
                name = "${current.name} (cópia)",
                updatedAtEpochMs = clockMs(),
            )
            writeProjectAtomicLocked(duplicated)
            duplicated
        }
    }

    override suspend fun deleteProject(id: String) = withContext(ioDispatcher) {
        writeMutex.withLock {
            val file = projectFile(id)
            if (file.exists()) {
                file.delete()
            }
            val safeId = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val projectAssetsDir = File(projectsDir, safeId)
            if (projectAssetsDir.exists() && projectAssetsDir.isDirectory) {
                projectAssetsDir.deleteRecursively()
            }
        }
        Unit
    }

    private fun listProjectsLocked(): List<ProjectState> {
        val files = projectsDir.listFiles { file ->
            file.isFile && file.extension.equals("json", ignoreCase = true)
        } ?: return emptyList()

        return files.mapNotNull { file ->
            runCatching { coreBridge.deserializeProjectJson(file.readText()) }.getOrNull()
        }.sortedByDescending { it.updatedAtEpochMs }
    }

    private fun getProjectLocked(id: String): ProjectState? {
        val file = projectFile(id)
        if (!file.exists()) return null
        return runCatching { coreBridge.deserializeProjectJson(file.readText()) }.getOrNull()
    }

    private fun projectFile(id: String): File {
        val safeId = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(projectsDir, "$safeId.json")
    }

    private fun writeProjectAtomicLocked(project: ProjectState) {
        val json = coreBridge.serializeProjectJson(project)
        val target = projectFile(project.id)
        val temp = File(projectsDir, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            temp.writeText(json)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (err: Throwable) {
            temp.delete()
            throw err
        }
    }
}
