package app.conduit.android.proto

import app.conduit.android.data.AttachmentText
import app.conduit.android.data.ChatReducer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Why a turn ended on an error (iOS `TurnFailure.swift`), read from Hermes' `error_surface`.
 * The raw error stays out of it on purpose: it can name a server address or a key.
 */
data class TurnFailure(val kind: Kind, val retryable: Boolean = true) {
    enum class Kind { Limit, Busy, Budget, Outage, Rejected, TooLong, NoModel, Auth, Generic }

    /** Not for a budget, a refusal, a chat too long or a failed sign-in, whatever Hermes' flag says. */
    val offersRetry: Boolean
        get() = retryable && kind !in setOf(Kind.Budget, Kind.Rejected, Kind.TooLong, Kind.Auth)

    val offersSwitchModel: Boolean
        get() = kind !in setOf(Kind.Budget, Kind.TooLong, Kind.Auth)

    companion object {
        /** The failure in a `message.complete` payload or a resume's `inflight`; null for a turn that didn't fail. */
        fun parse(payload: JsonObject): TurnFailure? {
            if (payload.text("status") != "error") return null
            val surface = payload["error_surface"] as? JsonObject
            return TurnFailure(
                kind = fromNotice((payload["notice"] as? JsonObject)?.text("kind"))
                    ?: kind(surface?.text("layer"), surface?.text("code")),
                retryable = (surface?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: true,
            )
        }

        /**
         * [messages] with the failed turn that a resume keeps in [inflight] until the next one starts: why it
         * failed, and the part of its answer that was never saved. A turn that was undone since is left out.
         */
        fun shownIn(messages: List<ChatMessage>, inflight: JsonObject): List<ChatMessage> {
            val failure = parse(inflight) ?: return messages
            val prompt = messages.indexOfLast { it.role == Role.User && it.displayKind != "steer" }
            if (prompt < 0 || messages[prompt].text.trim() != AttachmentText.visibleUserText(inflight.text("user").orEmpty()).trim()) return messages
            val reply = messages.indexOfLast { it.role == Role.Assistant }
            // The replies above it have their own words in there too.
            val saved = messages.drop(prompt + 1).filter { it.role == Role.Assistant && it.text.isNotBlank() }.map { it.text }
            val written = inflight.text("assistant").orEmpty().let { it.substring(ChatReducer.savedEnd(it, saved)) }.trim()
            if (reply < prompt) return messages + ChatMessage("failed-turn", Role.Assistant, written, failure = failure)
            return messages.mapIndexed { i, row ->
                if (i == reply) row.copy(text = row.text.ifBlank { written }, failure = failure) else row
            }
        }

        private fun fromNotice(kind: String?): Kind? =
            kind?.let { wire -> Kind.entries.firstOrNull { it.name.equals(wire.replace("_", ""), ignoreCase = true) } }

        private fun kind(layer: String?, code: String?): Kind = when (code) {
            "rate_limit" -> Kind.Limit
            "upstream_rate_limit" -> Kind.Busy
            "billing", "billing_unverified" -> Kind.Budget
            "overloaded", "server_error", "timeout", "stream_drop", "truncated" -> Kind.Outage
            "context_overflow", "payload_too_large" -> Kind.TooLong
            "model_not_found" -> Kind.NoModel
            "auth", "auth_permanent" -> Kind.Auth
            "format_error", "provider_policy_blocked", "content_policy_blocked", "invalid_encrypted_content",
            "multimodal_tool_content_unsupported", "image_too_large", "image_corrupt" -> Kind.Rejected
            else -> when (layer) {
                "auth" -> Kind.Auth
                "billing" -> Kind.Budget
                "streaming", "endpoint" -> Kind.Outage
                else -> Kind.Generic
            }
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
