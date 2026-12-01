package com.pocketforge.app

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Persisted, auditable build lifecycle. This store does not execute project code. */
data class BuildRun(
    val id: String,
    val projectId: String,
    val projectName: String,
    val task: String,
    val state: String,
    val createdAt: Long,
    val updatedAt: Long,
    val startedAt: Long?,
    val finishedAt: Long?,
    val exitCode: Int?,
    val logReference: String?,
    val outputArtifacts: List<String>,
    val failureReason: String?,
    val snapshotId: String?,
    val manifestSha256: String?,
    val sourceUriSha256: String?,
    val sourceRootIdSha256: String?,
    val sourceLastModified: Long?
)

class BuildRunStore(context: Context) {
    private val appFiles = context.filesDir.canonicalFile
    private val prefs = context.getSharedPreferences("pocketforge.build-runs.v1", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<BuildRun> = readRuns().sortedByDescending { it.createdAt }

    @Synchronized
    fun get(id: String): BuildRun? = readRuns().firstOrNull { it.id == id }

    @Synchronized
    fun create(
        projectId: String,
        projectName: String,
        task: String = "assembleDebug",
        snapshot: StoredProjectSnapshot? = null
    ): BuildRun {
        require(projectId.isNotBlank()) { "Build run requires a project ID." }
        require(task.isNotBlank()) { "Build run requires a task." }
        require(snapshot == null || snapshot.projectId == projectId) {
            "Build snapshot belongs to a different project."
        }
        if (snapshot != null) {
            val hashPattern = Regex("^[a-fA-F0-9]{64}$")
            require(
                snapshot.snapshotId.isNotBlank() &&
                    snapshot.manifestSha256.matches(hashPattern) &&
                    snapshot.sourceUriSha256.matches(hashPattern) &&
                    snapshot.sourceRootIdSha256.matches(hashPattern)
            ) {
                "Build snapshot identity or source provenance is incomplete."
            }
            val snapshotDirectory = File(snapshot.directoryPath).canonicalFile
            val snapshotRoot = File(appFiles, "build-workspaces").canonicalFile
            require(snapshotDirectory.parentFile == snapshotRoot) {
                "Build snapshot is outside PocketForge's private snapshot storage."
            }
            val verification = ProjectSnapshotVerifier(snapshotRoot).verify(
                directory = snapshotDirectory,
                expectedSnapshotId = snapshot.snapshotId,
                expectedManifestSha256 = snapshot.manifestSha256,
                expectedFileCount = snapshot.fileCount,
                expectedTotalBytes = snapshot.totalBytes,
                expectedSourceUriSha256 = snapshot.sourceUriSha256,
                expectedSourceRootIdSha256 = snapshot.sourceRootIdSha256
            )
            require(verification.valid) {
                verification.failure ?: "Build snapshot integrity verification failed."
            }
        }
        val now = System.currentTimeMillis()
        val run = BuildRun(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            projectName = projectName.ifBlank { "Unnamed project" },
            task = task.trim(),
            state = State.QUEUED,
            createdAt = now,
            updatedAt = now,
            startedAt = null,
            finishedAt = null,
            exitCode = null,
            logReference = null,
            outputArtifacts = emptyList(),
            failureReason = null,
            snapshotId = snapshot?.snapshotId,
            manifestSha256 = snapshot?.manifestSha256,
            sourceUriSha256 = snapshot?.sourceUriSha256,
            sourceRootIdSha256 = snapshot?.sourceRootIdSha256,
            sourceLastModified = snapshot?.sourceLastModified
        )
        write(readRuns() + run)
        return run
    }

    /** Enforces legal lifecycle edges; terminal runs cannot be restarted or rewritten. */
    @Synchronized
    fun transition(id: String, nextState: String, exitCode: Int? = null, logReference: String? = null,
                  artifacts: List<String>? = null, failureReason: String? = null): BuildRun {
        require(nextState in State.ALL) { "Unknown build state: $nextState" }
        val runs = readRuns()
        val current = runs.firstOrNull { it.id == id } ?: error("Build run not found: $id")
        require(nextState in State.transitions[current.state].orEmpty()) {
            "Illegal build transition: ${current.state} -> $nextState"
        }
        val now = System.currentTimeMillis()
        val updated = current.copy(
            state = nextState,
            updatedAt = now,
            startedAt = current.startedAt ?: if (nextState == State.RUNNING) now else null,
            finishedAt = if (nextState in State.TERMINAL) now else null,
            exitCode = exitCode ?: current.exitCode,
            logReference = logReference ?: current.logReference,
            outputArtifacts = artifacts ?: current.outputArtifacts,
            failureReason = failureReason ?: current.failureReason
        )
        write(runs.map { if (it.id == id) updated else it })
        return updated
    }

    private fun readRuns(): List<BuildRun> {
        val storedValue = try {
            prefs.getString(KEY_RUNS, "[]") ?: "[]"
        } catch (error: ClassCastException) {
            throw IllegalStateException(
                "Saved build history has an unexpected stored type; refusing to overwrite it.",
                error
            )
        }
        val array = try {
            JSONArray(storedValue)
        } catch (error: Exception) {
            throw IllegalStateException(
                "Saved build history is unreadable; refusing to overwrite it.",
                error
            )
        }
        return buildList {
            val seenIds = HashSet<String>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index)
                    ?: throw IllegalStateException(
                        "Saved build history contains an invalid record at index $index; refusing to overwrite it."
                    )
                val id = item.opt("id") as? String
                    ?: throw IllegalStateException(
                        "Saved build history record at index $index has no valid ID; refusing to overwrite it."
                    )
                if (id.isBlank()) {
                    throw IllegalStateException(
                        "Saved build history record at index $index has a blank ID; refusing to overwrite it."
                    )
                }
                val projectId = item.opt("projectId") as? String
                    ?: throw IllegalStateException(
                        "Saved build history record $id has no valid project ID; refusing to overwrite it."
                    )
                if (projectId.isBlank()) {
                    throw IllegalStateException(
                        "Saved build history record $id has a blank project ID; refusing to overwrite it."
                    )
                }
                if (!seenIds.add(id)) {
                    throw IllegalStateException(
                        "Saved build history contains duplicate run ID $id; refusing to overwrite it."
                    )
                }
                val artifactsValue = item.opt("outputArtifacts")
                val artifacts = when (artifactsValue) {
                    null, JSONObject.NULL -> JSONArray()
                    is JSONArray -> artifactsValue
                    else -> throw IllegalStateException(
                        "Saved build history record $id has an invalid artifact list; refusing to overwrite it."
                    )
                }
                val outputArtifacts = buildList {
                    for (i in 0 until artifacts.length()) {
                        val artifact = artifacts.opt(i) as? String
                            ?: throw IllegalStateException(
                                "Saved build history record $id contains a non-text artifact reference; refusing to overwrite it."
                            )
                        if (artifact.isBlank()) {
                            throw IllegalStateException(
                                "Saved build history record $id contains a blank artifact reference; refusing to overwrite it."
                            )
                        }
                        add(artifact)
                    }
                }
                add(BuildRun(
                    id = id,
                    projectId = projectId,
                    projectName = item.optString("projectName", "Unnamed project"),
                    task = item.optString("task", "assembleDebug"),
                    state = item.optString("state", State.QUEUED).takeIf { it in State.ALL } ?: State.INTERRUPTED,
                    createdAt = item.optLong("createdAt"),
                    updatedAt = item.optLong("updatedAt"),
                    startedAt = item.optLong("startedAt").takeIf { it > 0 },
                    finishedAt = item.optLong("finishedAt").takeIf { it > 0 },
                    exitCode = if (item.has("exitCode") && !item.isNull("exitCode")) item.optInt("exitCode") else null,
                    logReference = item.optString("logReference").takeIf { it.isNotBlank() },
                    outputArtifacts = outputArtifacts,
                    failureReason = item.optString("failureReason").takeIf { it.isNotBlank() },
                    snapshotId = item.optString("snapshotId").takeIf { it.isNotBlank() },
                    manifestSha256 = item.optString("manifestSha256").takeIf { it.isNotBlank() },
                    sourceUriSha256 = item.optString("sourceUriSha256").takeIf { it.isNotBlank() },
                    sourceRootIdSha256 = item.optString("sourceRootIdSha256").takeIf { it.isNotBlank() },
                    sourceLastModified = if (item.has("sourceLastModified") && !item.isNull("sourceLastModified")) item.optLong("sourceLastModified").takeIf { it > 0L } else null
                ))
            }
        }
    }

    private fun write(runs: List<BuildRun>) {
        val array = JSONArray()
        runs.forEach { run ->
            array.put(JSONObject().apply {
                put("id", run.id)
                put("projectId", run.projectId)
                put("projectName", run.projectName)
                put("task", run.task)
                put("state", run.state)
                put("createdAt", run.createdAt)
                put("updatedAt", run.updatedAt)
                put("startedAt", run.startedAt ?: 0)
                put("finishedAt", run.finishedAt ?: 0)
                if (run.exitCode == null) put("exitCode", JSONObject.NULL) else put("exitCode", run.exitCode)
                put("logReference", run.logReference ?: "")
                put("outputArtifacts", JSONArray(run.outputArtifacts))
                put("failureReason", run.failureReason ?: "")
                put("snapshotId", run.snapshotId ?: "")
                put("manifestSha256", run.manifestSha256 ?: "")
                put("sourceUriSha256", run.sourceUriSha256 ?: "")
                put("sourceRootIdSha256", run.sourceRootIdSha256 ?: "")
                if (run.sourceLastModified == null) put("sourceLastModified", JSONObject.NULL)
                else put("sourceLastModified", run.sourceLastModified)
            })
        }
        check(prefs.edit().putString(KEY_RUNS, array.toString()).commit()) {
            "Build history could not be persisted; refusing to report the operation as saved."
        }
    }

    private object State {
        const val QUEUED = "queued"
        const val PREPARING = "preparing"
        const val RUNNING = "running"
        const val CANCELLING = "cancelling"
        const val SUCCEEDED = "succeeded"
        const val FAILED = "failed"
        const val CANCELLED = "cancelled"
        const val INTERRUPTED = "interrupted"
        val ALL = setOf(QUEUED, PREPARING, RUNNING, CANCELLING, SUCCEEDED, FAILED, CANCELLED, INTERRUPTED)
        val TERMINAL = setOf(SUCCEEDED, FAILED, CANCELLED, INTERRUPTED)
        val transitions = mapOf(
            QUEUED to setOf(PREPARING, CANCELLED, INTERRUPTED),
            PREPARING to setOf(RUNNING, FAILED, CANCELLED, INTERRUPTED),
            RUNNING to setOf(CANCELLING, SUCCEEDED, FAILED, INTERRUPTED),
            CANCELLING to setOf(CANCELLED, FAILED, INTERRUPTED)
        )
    }

    private companion object { const val KEY_RUNS = "buildRuns" }
}
