package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.ApiError

/** One plain sentence for a failed call: the server's own when it is a sentence, never a bare code word. */
internal fun plainError(code: Int, message: String?, detail: String = ""): String {
    val said = detail.trim().ifBlank { message.orEmpty().trim() }
    if (said.contains(' ') && !said.startsWith("Error ")) return said
    return when {
        code == 0 -> "The Pi is not reachable. Check home Wi-Fi or VPN."
        code == 401 -> "The login has expired. Log in again."
        code == 404 -> "The Pi does not offer this yet."
        code in 500..599 -> "The Pi or the PC had a problem (error $code)."
        else -> "That did not work (error $code)."
    }
}

internal fun plainError(e: ApiError): String = plainError(e.code, e.message, e.detail)

/** A failed load: what happened, and a button that asks again. */
@Composable
fun ErrorRetry(text: String, onRetry: () -> Unit) {
    McCard {
        Text(text, color = Mc.Bad, fontSize = 14.sp)
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp).mcTag("mc-retry")) { Text("Retry", color = Mc.Accent) }
    }
}
