package com.pocketforge.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class WorkspaceProject(
    val id: String,
    val name: String,
    val description: String,
    val folderUri: String?,
    val createdAt: Long,
    val sourceKind: String = SOURCE_LOCAL,
    val githubRepository: String? = null,
    val githubDefaultBranch: String? = null,
    val githubRevision: String? = null
) {
    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_GITHUB = "github"
    }
}

data class WorkspaceMission(
    val id: String,
    val title: String,
    val brief: String,
    val projectId: String?,
    val state: String,
    val createdAt: Long
)

/** Raised when persisted workspace data cannot be read without losing information. */
class StorageIntegrityException(
    val storageKey: String,
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * Local workspace persistence.
 *
 * Reads are deliberately strict: malformed, incomplete, duplicate or unknown records
 * are never converted into empty collections. Writes use commit() so callers know
 * whether the new value reached SharedPreferences before reporting success.
 */
class WorkspaceStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketforge.workspace.v1", Context.MODE_PRIVATE)

    @Synchronized
    fun projects(): List<WorkspaceProject> =
        readProjects().sortedByDescending { it.createdAt }

    @Synchronized
    fun missions(): List<WorkspaceMission> =
        readMissions().sortedByDescending { it.createdAt }

    /** Raw values are exposed only for a user-directed recovery/export flow. */
    @Synchronized
    fun recoveryData(): String = buildString {
        appendLine("PocketForge workspace recovery export")
        appendLine("projects:")
        appendLine(prefs.getString(KEY_PROJECTS, "[]") ?: "null")
        appendLine("missions:")
        appendLine(prefs.getString(KEY_MISSIONS, "[]") ?: "null")
    }

    @Synchronized
    fun addProject(name: String, description: String, folderUri: String? = null): WorkspaceProject {
        val records = readProjects().toMutableList()
        val existing = folderUri?.let { uri -> records.firstOrNull { it.folderUri == uri } }
        if (existing != null) return existing
        val project = WorkspaceProject(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "Untitled project" },
            description = description.trim(),
            folderUri = folderUri,
            createdAt = System.currentTimeMillis()
        )
        records += project
        writeProjects(records)
        return project
    }

    @Synchronized
    fun addGitHubProject(repository: GitHubRepository): WorkspaceProject {
        val records = readProjects().toMutableList()
        val index = records.indexOfFirst {
            it.sourceKind == WorkspaceProject.SOURCE_GITHUB &&
                it.githubRepository.equals(repository.fullName, ignoreCase = true)
        }
        if (index >= 0) {
            val refreshed = records[index].copy(
                name = repository.name,
                description = repository.description,
                githubDefaultBranch = repository.defaultBranch,
                githubRevision = repository.defaultBranchSha ?: records[index].githubRevision
            )
            records[index] = refreshed
            writeProjects(records)
            return refreshed
        }
        val project = WorkspaceProject(
            id = UUID.randomUUID().toString(),
            name = repository.name,
            description = repository.description,
            folderUri = null,
            createdAt = System.currentTimeMillis(),
            sourceKind = WorkspaceProject.SOURCE_GITHUB,
            githubRepository = repository.fullName,
            githubDefaultBranch = repository.defaultBranch,
            githubRevision = repository.defaultBranchSha
        )
        records += project
        writeProjects(records)
        return project
    }

    @Synchronized
    fun addMission(title: String, brief: String, projectId: String?): WorkspaceMission {
        val projects = readProjects()
        if (projectId != null && projects.none { it.id == projectId }) {
            throw IllegalArgumentException("The selected project no longer exists. Reload the workspace and try again.")
        }
        val records = readMissions().toMutableList()
        val mission = WorkspaceMission(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifBlank { "Untitled mission" },
            brief = brief.trim(),
            projectId = projectId,
            state = STATE_DRAFT,
            createdAt = System.currentTimeMillis()
        )
        records += mission
        writeMissions(records)
        return mission
    }

    @Synchronized
    fun setMissionState(id: String, state: String) {
        require(state in VALID_MISSION_STATES) { "Unsupported mission state: $state" }
        val records = readMissions().toMutableList()
        val index = records.indexOfFirst { it.id == id }
        check(index >= 0) { "Mission no longer exists. Reload the mission queue." }
        records[index] = records[index].copy(state = state)
        writeMissions(records)
    }

    private fun readProjects(): List<WorkspaceProject> {
        val array = readArray(KEY_PROJECTS)
        val seen = HashSet<String>()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i)
                    ?: throw corrupt(KEY_PROJECTS, "Project record at index $i is not an object.")
                val id = requiredString(item, "id", KEY_PROJECTS, i)
                if (!seen.add(id)) throw corrupt(KEY_PROJECTS, "Duplicate project ID at index $i.")
                val sourceKind = item.optString("sourceKind", WorkspaceProject.SOURCE_LOCAL)
                if (sourceKind !in setOf(WorkspaceProject.SOURCE_LOCAL, WorkspaceProject.SOURCE_GITHUB)) {
                    throw corrupt(KEY_PROJECTS, "Project $id has an unknown source kind.")
                }
                val name = item.optString("name", "Untitled project").takeIf { it.isNotBlank() }
                    ?: throw corrupt(KEY_PROJECTS, "Project $id has an empty name.")
                val createdAt = item.optLong("createdAt", -1L)
                if (createdAt <= 0L) throw corrupt(KEY_PROJECTS, "Project $id has an invalid creation time.")
                val githubRepository = item.optString("githubRepository").takeIf { it.isNotBlank() }
                if (sourceKind == WorkspaceProject.SOURCE_GITHUB && githubRepository == null) {
                    throw corrupt(KEY_PROJECTS, "GitHub project $id is missing its repository identity.")
                }
                add(WorkspaceProject(
                    id = id,
                    name = name,
                    description = item.optString("description"),
                    folderUri = item.optString("folderUri").takeIf { it.isNotBlank() },
                    createdAt = createdAt,
                    sourceKind = sourceKind,
                    githubRepository = githubRepository,
                    githubDefaultBranch = item.optString("githubDefaultBranch").takeIf { it.isNotBlank() },
                    githubRevision = item.optString("githubRevision").takeIf { it.isNotBlank() }
                ))
            }
        }
    }

    private fun readMissions(): List<WorkspaceMission> {
        val array = readArray(KEY_MISSIONS)
        val seen = HashSet<String>()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i)
                    ?: throw corrupt(KEY_MISSIONS, "Mission record at index $i is not an object.")
                val id = requiredString(item, "id", KEY_MISSIONS, i)
                if (!seen.add(id)) throw corrupt(KEY_MISSIONS, "Duplicate mission ID at index $i.")
                val title = item.optString("title", "Untitled mission").takeIf { it.isNotBlank() }
                    ?: throw corrupt(KEY_MISSIONS, "Mission $id has an empty title.")
                val state = item.optString("state", STATE_DRAFT)
                if (state !in VALID_MISSION_STATES) {
                    throw corrupt(KEY_MISSIONS, "Mission $id has an unknown state.")
                }
                val createdAt = item.optLong("createdAt", -1L)
                if (createdAt <= 0L) throw corrupt(KEY_MISSIONS, "Mission $id has an invalid creation time.")
                add(WorkspaceMission(
                    id = id,
                    title = title,
                    brief = item.optString("brief"),
                    projectId = item.optString("projectId").takeIf { it.isNotBlank() },
                    state = state,
                    createdAt = createdAt
                ))
            }
        }
    }

    private fun readArray(key: String): JSONArray {
        val raw = prefs.getString(key, "[]") ?: throw corrupt(key, "Stored workspace value is null.")
        return try {
            JSONArray(raw)
        } catch (error: Throwable) {
            throw corrupt(key, "Stored workspace data is malformed. Original data has been preserved.", error)
        }
    }

    private fun requiredString(item: JSONObject, field: String, key: String, index: Int): String {
        val value = item.optString(field).takeIf { it.isNotBlank() }
            ?: throw corrupt(key, "Record at index $index is missing $field.")
        return value
    }

    private fun writeProjects(records: List<WorkspaceProject>) {
        val array = JSONArray()
        records.forEach { array.put(it.toJson()) }
        persist(KEY_PROJECTS, array)
    }

    private fun writeMissions(records: List<WorkspaceMission>) {
        val array = JSONArray()
        records.forEach { array.put(it.toJson()) }
        persist(KEY_MISSIONS, array)
    }

    private fun persist(key: String, array: JSONArray) {
        check(prefs.edit().putString(key, array.toString()).commit()) {
            "Could not persist workspace data ($key). The previous value remains available."
        }
    }

    private fun WorkspaceProject.toJson() = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("folderUri", folderUri ?: "")
        put("createdAt", createdAt)
        put("sourceKind", sourceKind)
        put("githubRepository", githubRepository ?: "")
        put("githubDefaultBranch", githubDefaultBranch ?: "")
        put("githubRevision", githubRevision ?: "")
    }

    private fun WorkspaceMission.toJson() = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("brief", brief)
        put("projectId", projectId ?: "")
        put("state", state)
        put("createdAt", createdAt)
    }

    private fun corrupt(key: String, message: String, cause: Throwable? = null) =
        StorageIntegrityException(key, message, cause)

    private companion object {
        const val KEY_PROJECTS = "projects"
        const val KEY_MISSIONS = "missions"
        const val STATE_DRAFT = "Draft"
        const val STATE_READY = "Ready"
        val VALID_MISSION_STATES = setOf(STATE_DRAFT, STATE_READY)
    }
}
