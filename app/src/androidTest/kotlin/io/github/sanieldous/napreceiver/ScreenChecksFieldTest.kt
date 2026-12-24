package io.github.sanieldous.napreceiver

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.ui.Field
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screen checks on a field below the fold whose typed address is wider than the field (review
 * of PR 331, round 3). Such a field scrolls the address sideways and offers ScrollBy; the checks
 * took it for the container of its label and found the label cut (screens block of run
 * 51514408221). Both sides: the label that is whole gives no finding, and a label cut on purpose
 * by a parent that clips it is still found.
 */
@RunWith(AndroidJUnit4::class)
class ScreenChecksFieldTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aWholeLabelOfAFieldBelowTheFoldWithAWideAddressIsNoFinding() {
        show(clipped = false)
        assertTrue("the field scrolls its address sideways", SemanticsActions.ScrollBy in compose.onNodeWithTag(TAG).fetchSemanticsNode().config)
        val findings = ScreenChecks(compose).check("whole label")
        assertTrue("no finding: $findings", findings.isEmpty())
    }

    @Test
    fun aLabelCutByAParentIsStillFoundClipped() {
        show(clipped = true)
        val name = context.getString(R.string.field_url)
        val findings = ScreenChecks(compose).check("cut label")
        assertTrue("the cut label is found: $findings", findings.any { "clipped" in it && name in it })
    }

    private fun show(clipped: Boolean) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(WIDTH_DP.dp, HEIGHT_DP.dp).testTag(ScreenRules.FRAME_TAG)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        // Below the fold at rest.
                        Spacer(Modifier.height((HEIGHT_DP + 100).dp))
                        val field: @Composable () -> Unit = {
                            Field(value = WIDE, onChange = {}, label = R.string.field_url, tag = TAG)
                        }
                        // A parent lower than the half line above the border, which clips it: the
                        // field keeps its own height (CI run 51525367956: squeezed to the parent's
                        // height, it was only a small touch target), and the label is cut whatever
                        // is scrolled.
                        if (clipped) {
                            Box(Modifier.height(CLIPPED_DP.dp).clipToBounds()) {
                                Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) { field() }
                            }
                        } else {
                            field()
                        }
                        Spacer(Modifier.height(100.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val TAG = "field_under_check"
        const val WIDTH_DP = 320
        const val HEIGHT_DP = 400
        const val CLIPPED_DP = 6

        /** Wider than a field 320 dp wide at the default font. */
        const val WIDE = "rtsp://192.0.2.10:554/a/rather/long/path/to/the/main/stream/of/the/camera"
    }
}
