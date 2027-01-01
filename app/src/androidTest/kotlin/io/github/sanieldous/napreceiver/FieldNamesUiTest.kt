package io.github.sanieldous.napreceiver

import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.ui.Field
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The fields of the camera page, as TalkBack gets them (O11, PR 331). A label that does not fit
 * the border of its field stands above it and is hidden from accessibility services; the field
 * itself then carries its name. What every field must give an accessibility service, in both
 * forms: the class of an edit box, its name once, and its value as its text. Read from the
 * AccessibilityNodeInfo that Android hands to TalkBack, not from the merged semantics of Compose,
 * which has the name in either case. What TalkBack then says is on the device test list (13.5).
 */
@RunWith(AndroidJUnit4::class)
class FieldNamesUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aFieldWithItsLabelInTheBorderIsAnEditBoxWithItsName() =
        check(label = R.string.field_url, width = 400, above = false, value = "")

    @Test
    fun aFieldWithItsLabelInTheBorderAndAValueIsAnEditBoxWithItsName() =
        check(label = R.string.field_url, width = 400, above = false, value = VALUE)

    @Test
    fun aFieldWithItsLabelAboveIsAnEditBoxWithItsName() =
        check(label = R.string.field_background_url, width = NARROW, above = true, value = "")

    @Test
    fun aFieldWithItsLabelAboveAndAValueIsAnEditBoxWithItsName() =
        check(label = R.string.field_background_url, width = NARROW, above = true, value = VALUE)

    /** A tap on a label above the field gives the field the focus, as one on Material's label does. */
    @Test
    fun aTapOnTheLabelAboveFocusesTheField() {
        show(R.string.field_background_url, NARROW, "")
        compose.onNodeWithTag(TAG + "_label", useUnmergedTree = true).performTouchInput { click() }
        compose.onNodeWithTag(TAG).assertIsFocused()
    }

    private fun check(label: Int, width: Int, above: Boolean, value: String) {
        val name = context.getString(label)
        show(label, width, value)
        // The form this case is about.
        compose.onAllNodesWithTag(TAG + "_label", useUnmergedTree = true).fetchSemanticsNodes().size
            .let { assertEquals("label above the field: $name at $width dp", if (above) 1 else 0, it) }

        var field: AccessibilityNodeInfo? = null
        val said = mutableListOf<String>()
        compose.waitUntil(5_000) {
            said.clear()
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@waitUntil false
            field = find(root)
            field?.let { collect(root, said) }
            field != null
        }
        val node = field!!
        assertEquals("class of the field", "android.widget.EditText", node.className?.toString())
        assertEquals("value of the field as its text", value, node.text?.toString().orEmpty())
        assertEquals("the name once in what is read out: $said", 1, said.count { it == name })
    }

    private fun show(label: Int, width: Int, value: String) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(width.dp).semantics { testTagsAsResourceId = true }) {
                    Field(value = value, onChange = {}, label = label, tag = TAG)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.viewIdResourceName == TAG) return node
        for (index in 0 until node.childCount) node.getChild(index)?.let { child -> find(child)?.let { return it } }
        return null
    }

    /** Every text that an accessibility service reads out of [node] and its children it can see. */
    private fun collect(node: AccessibilityNodeInfo, into: MutableList<String>) {
        if (node.isVisibleToUser) {
            listOfNotNull(node.text, node.contentDescription, node.hintText).forEach { into += it.toString() }
        }
        for (index in 0 until node.childCount) node.getChild(index)?.let { collect(it, into) }
    }

    private companion object {
        const val TAG = "field_under_test"
        const val VALUE = "rtsp://192.0.2.10:554/stream2"

        /** Narrower than the label of the background stream at the default font, in every language. */
        const val NARROW = 160
    }
}
