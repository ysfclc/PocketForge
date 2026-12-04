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

            fun invalidField(runId: String, field: String): Nothing =
                throw IllegalStateException(
                    "Saved build history record $runId has an invalid $field; refusing to overwrite it."
                )

            fun optionalString(
                item: JSONObject,
                field: String,
                runId: String,
                default: String? = null
            ): String? {
                if (!item.has(field)) return default
                val value = item.opt(field)
                if (value == null || value === JSONObject.NULL) return default
                return value as? String ?: invalidField(runId, field)
            }

            fun optionalLong(
                item: JSONObject,
                field: String,
                runId: String,
                default: Long? = null
            ): Long? {
                if (!item.has(field)) return default
                val value = item.opt(field)
                if (value == null || value === JSONObject.NULL) return default
                val number = value as? Number ?: invalidField(runId, field)
                val parsed = try {
                    java.math.BigDecimal(number.toString()).longValueExact()
                } catch (_: Exception) {
                    invalidField(runId, field)
                }
                if (field in setOf("createdAt", "updatedAt", "startedAt", "finishedAt", "sourceLastModified") && parsed < 0L) {
                    invalidField(runId, field)
                }
                return parsed
            }

            fun optionalInt(item: JSONObject, field: String, runId: String): Int? {
                val parsed = optionalLong(item, field, runId) ?: return null
                if (parsed < Int.MIN_VALUE.toLong() || parsed > Int.MAX_VALUE.toLong()) {
                    invalidField(runId, field)
                }
                return parsed.toInt()
            }

            val snapshotHashPattern = Regex("^[a-fA-F0-9]{64}$")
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
                    else -> invalidField(id, "artifact list")
                }
                val outputArtifacts = buildList {
                    for (i in 0 until artifacts.length()) {
                        val artifact = artifacts.opt(i) as? String
                            ?: invalidField(id, "artifact reference")
                        if (artifact.isBlank()) invalidField(id, "artifact reference")
                        add(artifact)
                    }
                }

                val projectName = optionalString(item, "projectName", id, "Unnamed project") ?: "Unnamed project"
                val task = optionalString(item, "task", id, "assembleDebug") ?: "assembleDebug"
                if (task.isBlank()) invalidField(id, "task")
                val state = optionalString(item, "state", id, State.QUEUED) ?: State.QUEUED
                if (state !in State.ALL) invalidField(id, "state")
                val createdAt = optionalLong(item, "createdAt", id, 0L) ?: 0L
                val updatedAt = optionalLong(item, "updatedAt", id, 0L) ?: 0L
                val startedAt = optionalLong(item, "startedAt", id, 0L)?.takeIf { it > 0L }
                val finishedAt = optionalLong(item, "finishedAt", id, 0L)?.takeIf { it > 0L }
                val exitCode = optionalInt(item, "exitCode", id)
                val logReference = optionalString(item, "logReference", id).takeUnless { it.isNullOrBlank() }
                val failureReason = optionalString(item, "failureReason", id).takeUnless { it.isNullOrBlank() }
                val snapshotId = optionalString(item, "snapshotId", id).takeUnless { it.isNullOrBlank() }
                val manifestSha256 = optionalString(item, "manifestSha256", id).takeUnless { it.isNullOrBlank() }
                val sourceUriSha256 = optionalString(item, "sourceUriSha256", id).takeUnless { it.isNullOrBlank() }
                val sourceRootIdSha256 = optionalString(item, "sourceRootIdSha256", id).takeUnless { it.isNullOrBlank() }
                val sourceLastModified = optionalLong(item, "sourceLastModified", id)?.takeIf { it > 0L }
                val hasSnapshotProvenance = snapshotId != null ||
                    manifestSha256 != null || sourceUriSha256 != null ||
                    sourceRootIdSha256 != null || sourceLastModified != null
                if (hasSnapshotProvenance && (
                    snapshotId == null ||
                        manifestSha256?.matches(snapshotHashPattern) != true ||
                        sourceUriSha256?.matches(snapshotHashPattern) != true ||
                        sourceRootIdSha256?.matches(snapshotHashPattern) != true
                    )
                ) {
                    invalidField(id, "snapshot provenance")
                }

                add(BuildRun(
                    id = id,
                    projectId = projectId,
                    projectName = projectName,
                    task = task,
                    state = state,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    exitCode = exitCode,
                    logReference = logReference,
                    outputArtifacts = outputArtifacts,
                    failureReason = failureReason,
                    snapshotId = snapshotId,
                    manifestSha256 = manifestSha256,
                    sourceUriSha256 = sourceUriSha256,
                    sourceRootIdSha256 = sourceRootIdSha256,
                    sourceLastModified = sourceLastModified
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
            "Build history persistence outcome is unknown; inspect saved history before retrying."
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
