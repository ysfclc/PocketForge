package com.pocketforge.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StoredProjectSnapshot(
    val snapshotId: String,
    val projectId: String,
    val projectName: String,
    val directoryPath: String,
    val manifestPath: String,
    val manifestSha256: String,
    val fileCount: Int,
    val totalBytes: Long,
    val createdAt: Long,
    val sourceUriSha256: String,
    val sourceRootIdSha256: String,
    val sourceDisplayName: String,
    val sourceLastModified: Long?
)

/**
 * Persists completed snapshots as project-linked records.
 *
 * Index reads fail closed. Removal commits the index change before deleting snapshot files,
 * so an interrupted cleanup can leave only an unindexed orphan, never a record pointing at deleted data.
 */
class ProjectSnapshotStore(context: Context) {
    private val appFiles = context.filesDir.canonicalFile
    private val snapshotRoot = File(appFiles, SNAPSHOT_DIRECTORY).canonicalFile
    private val prefs = context.getSharedPreferences("pocketforge.snapshots.v1", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<StoredProjectSnapshot> = read().sortedByDescending { it.createdAt }

    @Synchronized
    fun forProject(projectId: String): List<StoredProjectSnapshot> =
        all().filter { it.projectId == projectId }

    @Synchronized
    fun recoveryData(): String =
        "PocketForge snapshot index recovery export\n" + (prefs.getString(KEY_SNAPSHOTS, "[]") ?: "null")

    @Synchronized
    fun add(snapshot: ProjectSnapshot, projectId: String, projectName: String): StoredProjectSnapshot {
        require(projectId.isNotBlank()) { "Snapshot requires a project ID." }
        require(snapshot.directory.isDirectory && snapshot.manifestFile.isFile) { "Snapshot files are missing." }
        val directory = snapshot.directory.canonicalFile
        require(directory.parentFile == snapshotRoot && directory.name == snapshot.id &&
            snapshot.id.matches(Regex("[A-Za-z0-9-]{1,80}"))) {
            "Snapshot directory identity is invalid or outside PocketForge-owned storage."
        }
        require(snapshot.manifestSha256.matches(Regex("[0-9a-f]{64}")) &&
            snapshot.sourceUriSha256.matches(Regex("[0-9a-f]{64}")) &&
            snapshot.sourceRootIdSha256.matches(Regex("[0-9a-f]{64}")) &&
            snapshot.fileCount >= 0 && snapshot.totalBytes >= 0L && snapshot.createdAt > 0L) {
            "Snapshot metadata failed validation."
        }
        require(snapshot.manifestFile.canonicalFile == File(directory, MANIFEST_NAME).canonicalFile) {
            "Snapshot manifest is outside its snapshot directory."
        }
        val records = read()
        require(records.none { it.snapshotId == snapshot.id }) { "Snapshot ID already exists in the index." }
        val stored = StoredProjectSnapshot(
            snapshotId = snapshot.id,
            projectId = projectId,
            projectName = projectName,
            directoryPath = directory.path,
            manifestPath = snapshot.manifestFile.canonicalPath,
            manifestSha256 = snapshot.manifestSha256,
            fileCount = snapshot.fileCount,
            totalBytes = snapshot.totalBytes,
            createdAt = snapshot.createdAt,
            sourceUriSha256 = snapshot.sourceUriSha256,
            sourceRootIdSha256 = snapshot.sourceRootIdSha256,
            sourceDisplayName = snapshot.sourceDisplayName,
            sourceLastModified = snapshot.sourceLastModified
        )
        write(records + stored)
        return stored
    }

    @Synchronized
    fun remove(snapshotId: String): Boolean {
        require(snapshotId.isNotBlank()) { "Snapshot ID is required." }
        val records = read()
        val target = records.firstOrNull { it.snapshotId == snapshotId } ?: return false
        val directory = File(target.directoryPath).canonicalFile
        require(directory.parentFile == snapshotRoot) {
            "Refusing to delete a directory outside snapshot storage."
        }

        // Persist the index first. If this commit fails, the directory remains untouched.
        write(records.filterNot { it.snapshotId == snapshotId })

        // A crash or deletion failure after the commit can leave an orphan directory,
        // but the index can never point at data that was already deleted.
        if (directory.exists() && !directory.deleteRecursively()) {
            throw IllegalStateException(
                "Snapshot was removed from the index, but its private data remains at ${directory.path} for recovery."
            )
        }
        return true
    }

    private fun read(): List<StoredProjectSnapshot> {
        val raw = prefs.getString(KEY_SNAPSHOTS, "[]")
            ?: throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot index is null. Original data has been preserved.")
        val array = try {
            JSONArray(raw)
        } catch (error: Throwable) {
            throw StorageIntegrityException(
                KEY_SNAPSHOTS,
                "Snapshot index is malformed. Original data has been preserved.",
                error
            )
        }
        val seen = HashSet<String>()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i)
                    ?: throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot record at index $i is not an object.")
                fun required(field: String): String =
                    item.optString(field).takeIf { it.isNotBlank() }
                        ?: throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot record at index $i is missing $field.")

                val id = required("snapshotId")
                if (!id.matches(Regex("[A-Za-z0-9-]{1,80}"))) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot ID at index $i is not a safe path component.")
                }
                if (!seen.add(id)) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Duplicate snapshot ID at index $i.")
                }
                val projectId = required("projectId")
                val directoryPath = required("directoryPath")
                val manifestPath = required("manifestPath")
                val directory = try { File(directoryPath).canonicalFile } catch (error: Throwable) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id has an invalid directory path.", error)
                }
                if (directory.parentFile != snapshotRoot) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id points outside PocketForge snapshot storage.")
                }
                val expectedManifest = File(directory, MANIFEST_NAME).canonicalFile
                val recordedManifest = try {
                    File(manifestPath).canonicalFile
                } catch (error: Exception) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id has an invalid manifest path.", error)
                }
                if (directory.name != id || recordedManifest != expectedManifest) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id has an invalid directory or manifest path.")
                }
                if (!directory.isDirectory || !expectedManifest.isFile) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id is missing its directory or manifest.")
                }
                val manifestSha256 = required("manifestSha256")
                val sourceUriSha256 = required("sourceUriSha256")
                val sourceRootIdSha256 = required("sourceRootIdSha256")
                val createdAt = item.optLong("createdAt", -1L)
                val fileCount = item.optInt("fileCount", -1)
                val totalBytes = item.optLong("totalBytes", -1L)
                val validHash = Regex("[0-9a-f]{64}")
                if (createdAt <= 0L || fileCount < 0 || totalBytes < 0L ||
                    !validHash.matches(manifestSha256) ||
                    !validHash.matches(sourceUriSha256) ||
                    !validHash.matches(sourceRootIdSha256)) {
                    throw StorageIntegrityException(KEY_SNAPSHOTS, "Snapshot $id has invalid hashes, counts or timestamps.")
                }
                add(StoredProjectSnapshot(
                    snapshotId = id,
                    projectId = projectId,
                    projectName = item.optString("projectName", "Project"),
                    directoryPath = directory.path,
                    manifestPath = expectedManifest.path,
                    manifestSha256 = manifestSha256,
                    fileCount = fileCount,
                    totalBytes = totalBytes,
                    createdAt = createdAt,
                    sourceUriSha256 = sourceUriSha256,
                    sourceRootIdSha256 = sourceRootIdSha256,
                    sourceDisplayName = item.optString("sourceDisplayName", "Linked project folder"),
                    sourceLastModified = if (item.has("sourceLastModified") && !item.isNull("sourceLastModified")) {
                        item.optLong("sourceLastModified").takeIf { it > 0L }
                    } else null
                ))
            }
        }
    }

    private fun write(records: List<StoredProjectSnapshot>) {
        val array = JSONArray()
        records.forEach { item ->
            array.put(JSONObject().apply {
                put("snapshotId", item.snapshotId)
                put("projectId", item.projectId)
                put("projectName", item.projectName)
                put("directoryPath", item.directoryPath)
                put("manifestPath", item.manifestPath)
                put("manifestSha256", item.manifestSha256)
                put("fileCount", item.fileCount)
                put("totalBytes", item.totalBytes)
                put("createdAt", item.createdAt)
                put("sourceUriSha256", item.sourceUriSha256)
                put("sourceRootIdSha256", item.sourceRootIdSha256)
                put("sourceDisplayName", item.sourceDisplayName)
                if (item.sourceLastModified == null) put("sourceLastModified", JSONObject.NULL)
                else put("sourceLastModified", item.sourceLastModified)
            })
        }
        check(prefs.edit().putString(KEY_SNAPSHOTS, array.toString()).commit()) {
            "Could not persist snapshot index. The previous index remains available."
        }
    }

    companion object {
        private const val KEY_SNAPSHOTS = "snapshots"
        private const val SNAPSHOT_DIRECTORY = "build-workspaces"
        private const val MANIFEST_NAME = "snapshot-manifest.json"
    }
}
