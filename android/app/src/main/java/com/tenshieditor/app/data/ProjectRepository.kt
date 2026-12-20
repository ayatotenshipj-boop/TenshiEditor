package com.tenshieditor.app.data

import android.util.Log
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
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
                schemaVersion = 4u,
                id = UUID.randomUUID().toString(),
                name = resolvedName,
                aspectRatio = aspectRatio,
                fps = fps,
                codec = codec,
                audioUri = null,
                audioDisplayName = null,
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
                savedCombos = emptyList(),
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
            val newId = UUID.randomUUID().toString()
            val origSafeId = safeProjectDirName(current.id)
            val newSafeId = safeProjectDirName(newId)
            val origAssetsDir = File(projectsDir, origSafeId)
            val newAssetsDir = File(projectsDir, newSafeId)

            var rewrittenAudioUri = current.audioUri
            if (origAssetsDir.exists() && origAssetsDir.isDirectory) {
                runCatching {
                    origAssetsDir.copyRecursively(newAssetsDir, overwrite = true)
                }.onSuccess {
                    val origPath = origAssetsDir.absolutePath
                    val newPath = newAssetsDir.absolutePath
                    if (rewrittenAudioUri != null) {
                        rewrittenAudioUri = rewrittenAudioUri
                            ?.replace("file://$origPath", "file://$newPath")
                            ?.replace(origPath, newPath)
                    }
                }.onFailure { err ->
                    Log.w("ProjectRepository", "Falha ao copiar assets de '$id' para '$newId': ${err.message}")
                    newAssetsDir.deleteRecursively()
                }
            }

            val duplicated = current.copy(
                id = newId,
                name = "${current.name} (cópia)",
                audioUri = rewrittenAudioUri,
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
            readProjectOrQuarantineLocked(file)
        }.sortedByDescending { it.updatedAtEpochMs }
    }

    private fun getProjectLocked(id: String): ProjectState? {
        val file = projectFile(id)
        if (!file.exists()) return null
        return readProjectOrQuarantineLocked(file)
    }

    private fun readProjectOrQuarantineLocked(file: File): ProjectState? {
        return try {
            coreBridge.deserializeProjectJson(file.readText())
        } catch (err: Throwable) {
            Log.w("ProjectRepository", "Projeto corrompido ou incompatível (${file.name}): ${err.message}")
            runCatching {
                val corruptDir = File(projectsDir, "corrupt").apply { mkdirs() }
                val dest = File(corruptDir, "${file.name}.${clockMs()}.bak")
                file.renameTo(dest)
            }
            null
        }
    }

    private fun safeProjectDirName(id: String): String =
        id.replace(Regex("[^a-zA-Z0-9_-]"), "_")

    private fun projectFile(id: String): File {
        return File(projectsDir, "${safeProjectDirName(id)}.json")
    }

    private fun writeProjectAtomicLocked(project: ProjectState) {
        val json = coreBridge.serializeProjectJson(project)
        val bytes = json.toByteArray(Charsets.UTF_8)
        val target = projectFile(project.id)
        val temp = File(projectsDir, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (err: Throwable) {
            temp.delete()
            throw err
        }
    }
}
