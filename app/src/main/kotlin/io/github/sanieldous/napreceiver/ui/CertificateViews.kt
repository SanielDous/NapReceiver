package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.stream.CertificateFingerprint

/**
 * F4b: a check or test of an `rtsps://` camera met a certificate the app may not accept by itself.
 * [shown] is the certificate shown, with the place (host and port) it was tested at; [remembered]
 * the one the test used for that place, which the camera no longer showed ([changed]). Both come
 * from the test itself, never from what the screen holds, so that a changed certificate is always
 * asked as one (review of PR #276, S4).
 */
internal data class CertificateQuestion(val shown: AcceptedCertificate, val changed: Boolean, val remembered: String) {

    companion object {
        /** The question a test of [url] raises with [result], or null if it raises none. */
        fun of(url: String, result: ConnectionTestResult): CertificateQuestion? {
            val failed = result as? ConnectionTestResult.Failed ?: return null
            if (failed.reason != ConnectionFailure.CERTIFICATE_NOT_CONFIRMED && failed.reason != ConnectionFailure.CERTIFICATE_CHANGED) return null
            val shown = AcceptedCertificate.at(url, failed.certificate) ?: return null
            val changed = failed.reason == ConnectionFailure.CERTIFICATE_CHANGED
            return CertificateQuestion(shown, changed, if (changed) failed.rememberedCertificate else "")
        }
    }
}

/**
 * F4b: whether to remember the certificate a camera showed (trust on first use, decision of
 * 22.12.2026), or, when it changed, whether to accept the new one. Accepting is a deliberate act,
 * never the default button, and only while monitoring is off: the tests that raise the question do
 * not run beside monitoring (F15). The texts promise nothing about safety.
 */
@Composable
internal fun CertificateQuestionDialog(question: CertificateQuestion, onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(if (question.changed) "camera_certificate_changed" else "camera_certificate_question"),
        title = {
            Text(stringResource(if (question.changed) R.string.certificate_changed_title else R.string.certificate_question_title))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(stringResource(if (question.changed) R.string.certificate_changed_text else R.string.certificate_question_text))
                Text(
                    stringResource(R.string.certificate_place, question.shown.endpoint),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("camera_certificate_place"),
                )
                if (question.changed && question.remembered.isNotEmpty()) {
                    Text(stringResource(R.string.certificate_remembered_label), style = MaterialTheme.typography.titleSmall)
                    Fingerprint(question.remembered, tag = "camera_certificate_remembered")
                    Text(stringResource(R.string.certificate_now_label), style = MaterialTheme.typography.titleSmall)
                }
                Fingerprint(question.shown.fingerprint, tag = "camera_certificate_shown")
                Text(stringResource(R.string.certificate_compare_hint), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept, modifier = Modifier.testTag("camera_certificate_accept")) {
                Text(stringResource(if (question.changed) R.string.action_certificate_accept_new else R.string.action_certificate_remember))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("camera_certificate_dismiss")) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** A fingerprint as browsers show it, in two lines of a fixed-width font. */
@Composable
internal fun Fingerprint(fingerprint: String, tag: String) {
    Text(
        CertificateFingerprint.display(fingerprint),
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag(tag),
    )
}

/**
 * F4b: on the page of a camera addressed with `rtsps://`: for each place (host and port) of its
 * encrypted addresses the certificate remembered there, or that none is yet, and what the
 * encryption does and does not do.
 */
@Composable
internal fun CertificateSection(mainUrl: String, backgroundUrl: String, certificates: RememberedCertificates) {
    val places = listOf(mainUrl to "", backgroundUrl to "_background")
        .mapNotNull { (url, suffix) -> RememberedCertificates.endpointOf(url)?.let { Triple(url, it, suffix) } }
        .distinctBy { it.second }
    if (places.isEmpty()) return
    Heading(R.string.camera_certificate_heading)
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("camera_certificate"),
    ) {
        places.forEach { (url, place, suffix) ->
            if (places.size > 1) Text(stringResource(R.string.certificate_place, place), style = MaterialTheme.typography.bodySmall)
            val remembered = certificates.pinFor(url)
            if (remembered.isNotEmpty()) {
                Text(stringResource(R.string.camera_certificate_remembered), style = MaterialTheme.typography.titleSmall)
                Fingerprint(remembered, tag = "camera_certificate_fingerprint$suffix")
            } else {
                Text(stringResource(R.string.camera_certificate_none), modifier = Modifier.testTag("camera_certificate_none$suffix"))
            }
        }
        Text(stringResource(R.string.camera_certificate_note), style = MaterialTheme.typography.bodySmall)
    }
}
