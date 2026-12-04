package com.pocketforge.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuildRunStoreInstrumentedTest {
    // Redirect BuildRunStore to a dedicated test-only preference file in the target app.
    // The production pocketforge.build-runs.v1 history is never read or modified.
    private val context by lazy {
        object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences("pocketforge.build-runs.instrumented-test", mode)
        }
    }
    private val prefs get() = context.getSharedPreferences("pocketforge.build-runs.v1", Context.MODE_PRIVATE)

    @Before
    fun clearTestHistory() {
        assertTrue("Could not clear isolated test history", prefs.edit().clear().commit())
    }

    @After
    fun removeTestHistory() {
        assertTrue("Could not clean isolated test history", prefs.edit().clear().commit())
    }

    @Test
    fun malformedJsonIsRejectedWithoutReplacingSavedHistory() {
        assertRejectedWithoutMutation("{") {
            BuildRunStore(context).create("project-1", "Project")
        }
    }

    @Test
    fun nonObjectHistoryEntryIsRejectedInsteadOfSkipped() {
        assertRejectedWithoutMutation("[null]") {
            BuildRunStore(context).all()
        }
    }

    @Test
    fun invalidArtifactListIsRejectedInsteadOfDropped() {
        val raw = """[{"id":"run-1","projectId":"project-1","outputArtifacts":"not-an-array"}]"""
        assertRejectedWithoutMutation(raw) {
            BuildRunStore(context).get("run-1")
        }
    }

    @Test
    fun unexpectedPreferenceTypeIsRejectedWithoutReplacingSavedHistory() {
        assertTrue(prefs.edit().putInt("buildRuns", 7).commit())

        val failure = runCatching { BuildRunStore(context).all() }.exceptionOrNull()

        assertTrue("Expected a visible persistence-integrity error, got $failure", failure is IllegalStateException)
        assertTrue(
            "Unexpected failure message: " + failure?.message,
            failure?.message.orEmpty().contains("unexpected stored type")
        )
        assertEquals(7, prefs.getInt("buildRuns", -1))
    }

    @Test
    fun validHistoryCanStillBeReadAndAppended() {
        val store = BuildRunStore(context)

        val first = store.create("project-1", "First project")
        val second = store.create("project-2", "Second project")

        assertEquals(first.id, store.get(first.id)?.id)
        val all = store.all()
        assertEquals(2, all.size)
        assertTrue(all.any { it.id == first.id })
        assertTrue(all.any { it.id == second.id })
    }

    @Test
    fun falseCommitResultReportsUnknownOutcomeWithoutBlindRetry() {
        val falseCommitContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val delegate = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by delegate {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = delegate.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                                editor.putString(key, value)
                                return this
                            }

                            override fun commit(): Boolean {
                                assertTrue("Underlying test write should succeed", editor.commit())
                                return false
                            }
                        }
                    }
                }
            }
        }

        val failure = runCatching {
            BuildRunStore(falseCommitContext).create("project-ambiguous", "Ambiguous outcome")
        }.exceptionOrNull()

        assertTrue("Expected an explicit unknown persistence outcome, got $failure", failure is IllegalStateException)
        assertTrue(
            "Unexpected failure message: " + failure?.message,
            failure?.message.orEmpty().contains("outcome is unknown")
        )

        // Simulate the documented false-negative: the write is present despite commit() returning false.
        // Do not retry create(); inspect the stored history to avoid duplicating a non-idempotent operation.
        val savedRuns = BuildRunStore(context).all()
        assertEquals(1, savedRuns.size)
        assertEquals("project-ambiguous", savedRuns.single().projectId)
    }

    @Test
    fun missingRunIdIsRejectedWithoutReplacingSavedHistory() {
        assertRejectedWithoutMutation("""[{"projectId":"project-1"}]""") {
            BuildRunStore(context).all()
        }
    }

    @Test
    fun duplicateRunIdsAreRejectedWithoutReplacingSavedHistory() {
        val raw = """[{"id":"run-1","projectId":"project-1"},{"id":"run-1","projectId":"project-2"}]"""
        assertRejectedWithoutMutation(raw) {
            BuildRunStore(context).all()
        }
    }

    @Test
    fun malformedOptionalTextFieldsAreRejectedWithoutReplacingSavedHistory() {
        val malformedRecords = listOf(
            """[{"id":"run-1","projectId":"project-1","projectName":7}]""",
            """[{"id":"run-1","projectId":"project-1","task":false}]""",
            """[{"id":"run-1","projectId":"project-1","state":true}]""",
            """[{"id":"run-1","projectId":"project-1","logReference":[]}]""",
            """[{"id":"run-1","projectId":"project-1","failureReason":{}}]""",
            """[{"id":"run-1","projectId":"project-1","snapshotId":true}]""",
            """[{"id":"run-1","projectId":"project-1","manifestSha256":12}]""",
            """[{"id":"run-1","projectId":"project-1","sourceUriSha256":12}]""",
            """[{"id":"run-1","projectId":"project-1","sourceRootIdSha256":12}]"""
        )
        malformedRecords.forEach { raw ->
            assertRejectedWithoutMutation(raw) {
                BuildRunStore(context).all()
            }
        }
    }

    @Test
    fun malformedNumericFieldsAreRejectedWithoutReplacingSavedHistory() {
        val malformedRecords = listOf(
            """[{"id":"run-1","projectId":"project-1","createdAt":"today"}]""",
            """[{"id":"run-1","projectId":"project-1","updatedAt":false}]""",
            """[{"id":"run-1","projectId":"project-1","startedAt":"soon"}]""",
            """[{"id":"run-1","projectId":"project-1","finishedAt":{}}]""",
            """[{"id":"run-1","projectId":"project-1","exitCode":1.5}]""",
            """[{"id":"run-1","projectId":"project-1","sourceLastModified":"unknown"}]""",
            """[{"id":"run-1","projectId":"project-1","sourceLastModified":-1}]"""
        )
        malformedRecords.forEach { raw ->
            assertRejectedWithoutMutation(raw) {
                BuildRunStore(context).all()
            }
        }
    }

    @Test
    fun unsupportedStateIsRejectedWithoutReplacingSavedHistory() {
        assertRejectedWithoutMutation("""[{"id":"run-1","projectId":"project-1","state":"future-state"}]""") {
            BuildRunStore(context).all()
        }
    }

    @Test
    fun incompleteSnapshotProvenanceIsRejectedWithoutReplacingSavedHistory() {
        val malformedRecords = listOf(
            """[{"id":"run-1","projectId":"project-1","snapshotId":"snapshot-1"}]""",
            """[{"id":"run-1","projectId":"project-1","manifestSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]"""
        )
        malformedRecords.forEach { raw ->
            assertRejectedWithoutMutation(raw) {
                BuildRunStore(context).all()
            }
        }
    }

    @Test
    fun legacyRecordsWithMissingOptionalFieldsRemainReadable() {
        assertTrue(
            prefs.edit()
                .putString("buildRuns", """[{"id":"legacy-run","projectId":"project-1"}]""")
                .commit()
        )

        val run = BuildRunStore(context).all().single()

        assertEquals("legacy-run", run.id)
        assertEquals("Unnamed project", run.projectName)
        assertEquals("assembleDebug", run.task)
        assertEquals("queued", run.state)
        assertEquals(0L, run.createdAt)
        assertTrue(run.outputArtifacts.isEmpty())
    }

    private fun assertRejectedWithoutMutation(raw: String, operation: () -> Unit) {
        assertTrue(prefs.edit().putString("buildRuns", raw).commit())

        val failure = runCatching(operation).exceptionOrNull()

        assertTrue("Expected a visible persistence-integrity error, got $failure", failure is IllegalStateException)
        assertTrue(
            "Unexpected failure message: " + failure?.message,
            failure?.message.orEmpty().contains("refusing to overwrite")
        )
        assertEquals("Corrupt history was modified", raw, prefs.getString("buildRuns", null))
    }
}
