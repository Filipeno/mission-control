package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Cards already decided on this phone, by [decidedKey] (D01): the same approval can be shown
 * in Needs and inside its session (or the plan bar); deciding one copy disables every copy at
 * once, so no second tap can send a second answer. A failed send unmarks its key so the card
 * can be answered again. Process-wide on purpose; the server state replaces it on refresh.
 */
object DecidedCards {
    /**
     * Where answers are sent from: not the screen's own scope. Leaving the tab or turning the phone would cancel the
     * code that hears a refusal, and the card would go on saying "Allowed".
     */
    val scope = kotlinx.coroutines.MainScope()

    private val labels = mutableStateMapOf<String, String>()

    fun mark(key: String, label: String) { labels[key] = label }
    fun unmark(key: String) { labels.remove(key) }

    /** The receipt label ("Allowed", "Denied", …) when this card was decided here, else null. */
    fun label(key: String): String? = labels[key]
}

/**
 * The one approval grammar everywhere (DESIGN-SPEC §4.1, D01): deny/reject/hide/skip on the
 * LEFT, outlined; allow/approve/start/send on the RIGHT, primary; equal size, 12dp apart,
 * at least 50dp tall. "Always" sits alone full-width below the pair; a secondary action
 * (Reply, "Deny and tell Claude why…") is a text link under that.
 *
 * Pending (D09): the buttons stay in place, both disabled, and the tapped side shows a
 * spinner plus its verb ("Allowing…") — never a bare "Sending…" text swap. Decided: the
 * footer collapses to a receipt line and nothing is tappable.
 */
@Composable
fun ApprovalFooter(
    denyLabel: String,
    allowLabel: String,
    onDeny: () -> Unit,
    onAllow: () -> Unit,
    pending: CardPending? = null,
    decidedLabel: String? = null,
    allowEnabled: Boolean = true,
    denyEnabled: Boolean = true,
    alwaysLabel: String? = null,
    onAlways: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    tagKey: String? = null,
    /** Set for a request of a chat or the hub: what is being answered. The buttons then wait out a move or change ([TapGuard]). */
    content: String? = null,
) {
    val guard = content?.let { rememberTapGuard("$tagKey|$it") }
    fun tap(act: () -> Unit): () -> Unit = { if (guard == null) act() else guard.tap(act) }
    // While the deciding tap is still in flight the pending spinner wins; the receipt
    // replaces the buttons only once it has landed.
    if (decidedLabel != null && pending == null) {
        Text("✓ $decidedLabel", color = Mc.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        return
    }
    Column((guard?.watch ?: Modifier).fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DarkBtn(
                text = denyLabel,
                modifier = Modifier.weight(1f).mcTag(approvalTag("deny", tagKey)),
                outlined = true,
                enabled = denyEnabled && pending == null,
                pendingVerb = pending?.takeIf { it.side == PendingSide.Deny }?.verb,
                onClick = tap(onDeny),
            )
            PrimaryButton(
                text = allowLabel,
                modifier = Modifier.weight(1f).mcTag(approvalTag("allow", tagKey)),
                enabled = allowEnabled && pending == null,
                pendingVerb = pending?.takeIf { it.side == PendingSide.Allow }?.verb,
                onClick = tap(onAllow),
            )
        }
        if (alwaysLabel != null && onAlways != null) {
            Spacer(Modifier.height(12.dp))
            DarkBtn(
                text = alwaysLabel,
                modifier = Modifier.fillMaxWidth().mcTag(approvalTag("always", tagKey)),
                enabled = pending == null,
                pendingVerb = pending?.takeIf { it.side == PendingSide.Always }?.verb,
                onClick = tap(onAlways),
            )
        }
        if (secondaryLabel != null && onSecondary != null) {
            TextButton(
                onClick = onSecondary,
                enabled = pending == null,
                modifier = Modifier.heightIn(min = 48.dp).mcTag(approvalTag("secondary", tagKey)),
            ) {
                Text(secondaryLabel, color = Mc.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Stable automation id for one approval action (D40). Keyed by the card's own id
 * where the caller has one, so several cards on screen never share an id;
 * unkeyed callers get the plain side id. Ids are sanitised to [a-z0-9-].
 */
internal fun approvalTag(side: String, key: String?): String {
    val clean = key?.lowercase()?.replace(Regex("[^a-z0-9]+"), "-")?.trim('-').orEmpty()
    return if (clean.isEmpty()) "mc-approval-$side" else "mc-approval-$side-$clean"
}
