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
