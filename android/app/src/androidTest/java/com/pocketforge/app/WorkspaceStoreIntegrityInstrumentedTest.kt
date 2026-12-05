package com.pocketforge.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WorkspaceStoreIntegrityInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testId = UUID.randomUUID().toString()
    private val testRoot get() = File(context.cacheDir, "pocketforge-integrity-$testId")
    private val isolatedContext: Context by lazy {
        object : ContextWrapper(context) {
            override fun getFilesDir(): File = File(testRoot, "files").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                context.getSharedPreferences("pf-integrity-$testId-$name", mode)
        }
    }
    private val workspacePrefs get() = isolatedContext.getSharedPreferences("pocketforge.workspace.v1", 0)
    private val snapshotPrefs get() = isolatedContext.getSharedPreferences("pocketforge.snapshots.v1", 0)
    private val snapshotRoot get() = File(isolatedContext.filesDir, "build-workspaces")

    @Before
    fun clearStores() {
        workspacePrefs.edit().clear().commit()
        snapshotPrefs.edit().clear().commit()
    }

    @After
    fun cleanUp() {
        workspacePrefs.edit().clear().commit()
        snapshotPrefs.edit().clear().commit()
        testRoot.deleteRecursively()
    }

    @Test
    fun malformedProjectJsonFailsClosedAndIsNotOverwrittenByAdd() {
        val original = "{not valid json"
        workspacePrefs.edit().putString("projects", original).commit()
        val store = WorkspaceStore(isolatedContext)

        assertThrows<StorageIntegrityException> { store.projects() }
        assertThrows<StorageIntegrityException> { store.addProject("New", "Brief") }
        assertEquals(original, workspacePrefs.getString("projects", null))
    }

    @Test
    fun malformedMissionJsonFailsClosedAndIsNotOverwrittenByStateChange() {
        val original = "[broken"
        workspacePrefs.edit().putString("missions", original).commit()
        val store = WorkspaceStore(isolatedContext)

        assertThrows<StorageIntegrityException> { store.missions() }
        assertThrows<StorageIntegrityException> { store.setMissionState("missing", "Ready") }
        assertEquals(original, workspacePrefs.getString("missions", null))
    }

    @Test
    fun duplicateProjectIdsAreRejectedWithoutDiscardingEitherRecord() {
        val first = projectJson("same-id", "First")
        val second = projectJson("same-id", "Second")
        val original = JSONArray().put(first).put(second).toString()
        workspacePrefs.edit().putString("projects", original).commit()

        assertThrows<StorageIntegrityException> { WorkspaceStore(isolatedContext).projects() }
        assertEquals(original, workspacePrefs.getString("projects", null))
    }

    @Test
    fun unknownMissionStateIsRejectedAndPreserved() {
        val original = JSONArray().put(missionJson("mission-1", "Running")).toString()
        workspacePrefs.edit().putString("missions", original).commit()

        assertThrows<StorageIntegrityException> { WorkspaceStore(isolatedContext).missions() }
        assertEquals(original, workspacePrefs.getString("missions", null))
    }

    @Test
    fun unknownStateAndMissingMissionCannotMutateQueue() {
        val original = JSONArray().put(missionJson("mission-1", "Draft")).toString()
        workspacePrefs.edit().putString("missions", original).commit()
        val store = WorkspaceStore(isolatedContext)

        assertThrows<IllegalArgumentException> { store.setMissionState("mission-1", "Running") }
        assertThrows<IllegalStateException> { store.setMissionState("missing", "Ready") }
        assertEquals(original, workspacePrefs.getString("missions", null))
    }

    @Test
    fun validProjectAndMissionRoundTrip() {
        val store = WorkspaceStore(isolatedContext)
        val project = store.addProject("PocketForge", "Local factory")
        val mission = store.addMission("Protect data", "Never overwrite corrupt state", project.id)

        assertEquals(project.id, store.projects().single().id)
        assertEquals(mission.id, store.missions().single().id)
        store.setMissionState(mission.id, "Ready")
        assertEquals("Ready", store.missions().single().state)
    }

    @Test
    fun malformedSnapshotIndexFailsClosedAndPreservesOriginalBytes() {
        val original = "{broken snapshot index"
        snapshotPrefs.edit().putString("snapshots", original).commit()
        val store = ProjectSnapshotStore(isolatedContext)

        assertThrows<StorageIntegrityException> { store.all() }
        assertThrows<StorageIntegrityException> { store.remove("snapshot-1") }
        assertEquals(original, snapshotPrefs.getString("snapshots", null))
    }

    @Test
    fun duplicateSnapshotIdsAreRejected() {
        assertTrue(snapshotRoot.exists() || snapshotRoot.mkdirs())
        val directory = File(snapshotRoot, "duplicate")
        assertTrue(directory.mkdirs())
        val manifest = File(directory, "snapshot-manifest.json").apply { writeText("{}") }
        val first = snapshotJson("duplicate", directory, manifest)
        val second = snapshotJson("duplicate", directory, manifest)
        val original = JSONArray().put(first).put(second).toString()
        snapshotPrefs.edit().putString("snapshots", original).commit()

        assertThrows<StorageIntegrityException> { ProjectSnapshotStore(isolatedContext).all() }
        assertEquals(original, snapshotPrefs.getString("snapshots", null))
    }

    @Test
    fun invalidManifestPathFailsClosedAndPreservesOriginalBytes() {
        assertTrue(snapshotRoot.exists() || snapshotRoot.mkdirs())
        val id = "invalid-manifest-path"
        val directory = File(snapshotRoot, id)
        assertTrue(directory.mkdirs())
        val manifest = File(directory, "snapshot-manifest.json").apply { writeText("{}") }
        val record = snapshotJson(id, directory, manifest).put("manifestPath", "\u0000")
        val original = JSONArray().put(record).toString()
        snapshotPrefs.edit().putString("snapshots", original).commit()

        assertThrows<StorageIntegrityException> { ProjectSnapshotStore(isolatedContext).all() }
        assertEquals(original, snapshotPrefs.getString("snapshots", null))
    }

    @Test
    fun snapshotRemovalUpdatesIndexAndDeletesOnlyOwnedDirectory() {
        assertTrue(snapshotRoot.exists() || snapshotRoot.mkdirs())
        val id = UUID.randomUUID().toString()
        val directory = File(snapshotRoot, id)
        assertTrue(directory.mkdirs())
        val manifest = File(directory, "snapshot-manifest.json")
        manifest.writeText("{}")
        snapshotPrefs.edit().putString("snapshots", JSONArray().put(snapshotJson(id, directory, manifest)).toString()).commit()

        assertTrue(ProjectSnapshotStore(isolatedContext).remove(id))

        assertTrue(ProjectSnapshotStore(isolatedContext).all().isEmpty())
        assertFalse(directory.exists())
    }

    private fun projectJson(id: String, name: String) = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", "")
        put("folderUri", "")
        put("createdAt", 1L)
        put("sourceKind", "local")
        put("githubRepository", "")
        put("githubDefaultBranch", "")
        put("githubRevision", "")
    }

    private fun missionJson(id: String, state: String) = JSONObject().apply {
        put("id", id)
        put("title", "Mission")
        put("brief", "")
        put("projectId", "")
        put("state", state)
        put("createdAt", 1L)
    }

    private fun snapshotJson(id: String, directory: File? = null, manifest: File? = null) : JSONObject {
        val actualDirectory = directory ?: File(snapshotRoot, id)
        val actualManifest = manifest ?: File(actualDirectory, "snapshot-manifest.json")
        return JSONObject().apply {
            put("snapshotId", id)
            put("projectId", "project-1")
            put("projectName", "Project")
            put("directoryPath", actualDirectory.canonicalPath)
            put("manifestPath", actualManifest.canonicalPath)
            put("manifestSha256", "a".repeat(64))
            put("fileCount", 0)
            put("totalBytes", 0L)
            put("createdAt", 1L)
            put("sourceUriSha256", "b".repeat(64))
            put("sourceRootIdSha256", "c".repeat(64))
            put("sourceDisplayName", "Project")
            put("sourceLastModified", JSONObject.NULL)
        }
    }

    private inline fun <reified T : Throwable> assertThrows(noinline action: () -> Unit) {
        try {
            action()
            fail("Expected ${T::class.java.simpleName}")
        } catch (error: Throwable) {
            if (error !is T) throw error
        }
    }
}
